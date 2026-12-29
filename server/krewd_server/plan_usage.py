"""Plan usage: how much of an agent's subscription limits (5-hour, weekly...) is used, for Settings > Plan usage.

ACP has no plan limits (its `usage_update` is the context window and cost only), but agents on a sign-in account
answer their own usage command: Claude Code's `/usage`, Codex's `/status`. Krewd starts a separate, short-lived
process of the agent (never the one the chats use), opens a session, sends the command, keeps the text it answers
and deletes the session again (ACP `session/delete`, else `session/close`), so nothing is left in the agent's
history. The text is shown as the agent wrote it (Markdown): its format is the agent's, and may change.

Usage commands cost no tokens. Results are kept for a minute, and a refresh asked sooner than 10 s after the last
check gets the last result, so a phone and a browser together never start more than one check per agent at a time.
"""

from __future__ import annotations

import asyncio
import logging
import time
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from .acp import AcpError, AcpProcess, MethodNotFound
from .config import Engine

log = logging.getLogger("krewd.usage")

# The commands that report plan usage, best first, among those an agent advertises (engines.toml's `usage_command`
# names another one for an agent).
USAGE_COMMANDS = ("usage", "status")
FRESH_S = 60.0  # a result this new is given again without a check
MIN_GAP_S = 10.0  # Refresh sooner than this after a check gets that check's result
COMMANDS_WAIT_S = 10.0  # how long to wait for the agent's command list after session/new
CHECK_TIMEOUT_S = 90.0  # the whole check: start, session, command
TEXT_LIMIT = 20_000  # characters kept from the answer


class PlanUsage:
    def __init__(self, cwd: Path, log_dir: Path):
        self.cwd = cwd
        self.log_dir = log_dir
        self.results: dict[str, dict[str, Any]] = {}
        self.checked: dict[str, float] = {}  # engine id -> monotonic time of its last finished check
        self.locks: dict[str, asyncio.Lock] = {}
        self.generation: dict[str, int] = {}
        self.running: set[AcpProcess] = set()  # check processes alive now, stopped by close()

    async def get(self, engine: Engine, env: dict[str, str], refresh: bool) -> dict[str, Any]:
        """The engine's plan usage, checked now if its last result is too old (or `refresh`, at most every 10 s)."""
        lock = self.locks.setdefault(engine.id, asyncio.Lock())
        async with lock:  # a second caller waits for the running check and gets its result
            age = time.monotonic() - self.checked[engine.id] if engine.id in self.checked else None
            if age is not None and (age < MIN_GAP_S or (not refresh and age < FRESH_S)):
                return self.results[engine.id]
            generation = self.generation.get(engine.id, 0)
            try:
                result = await asyncio.wait_for(self._check(engine, env), CHECK_TIMEOUT_S)
            except TimeoutError:
                log.warning("plan usage of %s: no answer within %.0f s", engine.id, CHECK_TIMEOUT_S)
                result = {"state": "error", "error": f"{engine.name} did not answer within {CHECK_TIMEOUT_S:.0f} s"}
            except (AcpError, OSError) as exc:
                log.warning("plan usage of %s failed: %s", engine.id, exc)
                result = {"state": "error", "error": str(exc) or type(exc).__name__}
            if self.generation.get(engine.id, 0) != generation:
                return {"state": "error", "error": "Account changed during check"}
            result["checked_at"] = datetime.now(UTC).isoformat()
            self.results[engine.id] = result
            self.checked[engine.id] = time.monotonic()
            return result

    async def close(self) -> None:
        """Stop the checks still running (Krewd is shutting down)."""
        for proc in list(self.running):
            await proc.stop()

    def forget(self, engine_id: str) -> None:
        """Drop a kept result (the agent's account or profile changed)."""
        self.generation[engine_id] = self.generation.get(engine_id, 0) + 1
        self.results.pop(engine_id, None)
        self.checked.pop(engine_id, None)

    async def _check(self, engine: Engine, env: dict[str, str]) -> dict[str, Any]:
        session: dict[str, Any] = {"id": None, "commands": None, "text": []}
        listed = asyncio.Event()

        async def on_notification(method: str, params: dict[str, Any]) -> None:
            if method != "session/update":
                return
            if session["id"] is not None and params.get("sessionId") not in (None, session["id"]):
                return
            update = params.get("update") or {}
            kind = update.get("sessionUpdate")
            if kind == "available_commands_update":
                session["commands"] = [c.get("name") for c in update.get("availableCommands") or [] if isinstance(c, dict)]
                listed.set()
            elif kind == "agent_message_chunk":
                content = update.get("content") or {}
                if content.get("type") == "text" and isinstance(content.get("text"), str):
                    session["text"].append(content["text"])

        async def on_request(method: str, params: dict[str, Any]) -> dict[str, Any]:
            if method == "session/request_permission":  # a usage command needs none: refuse anything it asks
                return {"outcome": {"outcome": "cancelled"}}
            raise MethodNotFound(method)

        async def on_exit(_: AcpProcess) -> None:
            listed.set()  # stop waiting for commands from a process that is gone

        self.cwd.mkdir(parents=True, exist_ok=True)
        proc = AcpProcess(
            engine_id=f"{engine.id}-usage", command=engine.command, env=env, cwd=self.cwd, log_dir=self.log_dir,
            on_notification=on_notification, on_request=on_request, on_exit=on_exit,
        )
        self.running.add(proc)
        try:
            await proc.start()
            new = await proc.request("session/new", {"cwd": str(self.cwd), "mcpServers": []}, timeout=60)
            session["id"] = new.get("sessionId")
            if not session["id"]:
                raise AcpError("the agent opened no session")
            try:
                await asyncio.wait_for(listed.wait(), COMMANDS_WAIT_S)
            except TimeoutError:
                pass
            command = pick_command(engine, session["commands"] or [])
            if command is None:
                return {"state": "none", "error": f"{engine.name} offers no usage command"}
            session["text"].clear()
            await proc.request("session/prompt", {
                "sessionId": session["id"], "prompt": [{"type": "text", "text": f"/{command}"}],
            }, timeout=60)
            text = "".join(session["text"]).strip()[:TEXT_LIMIT]
            if not text:
                return {"state": "error", "command": f"/{command}", "error": f"{engine.name}'s /{command} gave no text"}
            return {"state": "ok", "command": f"/{command}", "text": text}
        finally:
            if session["id"] and proc.alive:
                await self._drop_session(proc, session["id"])
            await asyncio.shield(proc.stop())  # also when the check is cancelled: never leave the process behind
            self.running.discard(proc)

    @staticmethod
    async def _drop_session(proc: AcpProcess, session_id: str) -> None:
        """Delete the check's session, so it is not in the agent's history (close it where delete is not offered)."""
        caps = proc.capabilities.get("sessionCapabilities") or {}
        method = "session/delete" if "delete" in caps else "session/close" if "close" in caps else None
        if method is None:
            return
        try:
            await proc.request(method, {"sessionId": session_id}, timeout=15)
        except (AcpError, TimeoutError) as exc:
            log.warning("plan usage of %s: %s failed: %s", proc.engine_id, method, exc)


def pick_command(engine: Engine, advertised: list[str]) -> str | None:
    """The usage command to send: the engine's own pick from engines.toml, else the best one the agent advertises."""
    if engine.usage_command:
        return engine.usage_command.lstrip("/")
    for name in USAGE_COMMANDS:
        if name in advertised:
            return name
    return None
