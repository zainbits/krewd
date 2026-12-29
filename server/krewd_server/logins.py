"""Sign-ins: an agent's own subscription login, started and finished from the app.

Each agent with a gateway kind has its own command-line login, which Krewd runs and relays to the phone:

- Claude Code: `claude auth login --claudeai` prints a sign-in link, then waits for the code that page shows;
  the owner opens the link on the phone and pastes the code back in the app.
- Codex: `codex login --device-auth` prints a link and a short code; the owner opens the link, enters the code,
  and the command finishes by itself.

Status comes from `claude auth status` / `codex login status`, cached for a minute; who a Codex account is and its plan
limits come from `codex app-server`, asked only when somebody looks (`full`). Codex can have several accounts
(codex_accounts.py): each is the engine with that account's home in its environment, under its own id here. The CLIs are
the engine's own: Codex from CODEX_PATH (see profiles.py), Claude from CLAUDE_PATH, else the `claude` beside the engine's
command (the standalone claude-agent-acp ships one), else `claude` on PATH.
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import shutil
import time
from dataclasses import dataclass, field
from typing import Any, Awaitable, Callable

from . import codex_accounts
from .config import Engine
from .profiles import codex_path

log = logging.getLogger("krewd.logins")

STATUS_TTL = 60.0
FLOW_TIMEOUT = 15 * 60  # Codex's device codes last 15 minutes; Claude's page code is pasted well within that
ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]|\x1b\][^\x07]*\x07")
URL = re.compile(r"https://\S+")
DEVICE_CODE = re.compile(r"\b[A-Z0-9]{4}-[A-Z0-9]{4,6}\b")
GATEWAY_VARS = ("ANTHROPIC_BASE_URL", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_API_KEY", "ANTHROPIC_MODEL",
                "MODEL_PROVIDER", "CODEX_CONFIG", "OPENAI_API_KEY", "CODEX_API_KEY")


class LoginError(Exception):
    """A sign-in cannot start or finish (no CLI, no flow, wrong code)."""


@dataclass
class Flow:
    engine: str
    proc: asyncio.subprocess.Process
    started: float = field(default_factory=time.monotonic)
    url: str | None = None
    code: str | None = None  # a code the owner types on the sign-in page (Codex)
    paste: bool = False  # the owner pastes a code from the page back here (Claude Code)
    state: str = "starting"  # starting, waiting, finishing, done, failed, cancelled
    error: str | None = None
    account: str | None = None  # who signed in, once done
    output: str = ""
    ready: asyncio.Event = field(default_factory=asyncio.Event)
    task: asyncio.Task | None = None

    @property
    def active(self) -> bool:
        return self.state in ("starting", "waiting", "finishing")

    def view(self) -> dict[str, Any]:
        return {"state": self.state, "url": self.url, "code": self.code, "paste": self.paste, "error": self.error,
                "account": self.account,
                "expires_in": max(0, int(FLOW_TIMEOUT - (time.monotonic() - self.started)))}


def claude_cli(engine: Engine) -> str | None:
    path = engine.env.get("CLAUDE_PATH")
    if path:
        path = os.path.expanduser(path)
        return path if os.access(path, os.X_OK) else None
    beside = os.path.join(os.path.dirname(os.path.realpath(engine.command[0])), "claude")
    if os.access(beside, os.X_OK) and os.path.isfile(beside):
        return beside
    return shutil.which("claude", path=engine.env.get("PATH") or os.environ.get("PATH"))


def cli_env(engine: Engine, cli: str) -> dict[str, str]:
    """The engine's environment without any gateway settings, and with nothing that opens a browser on this machine."""
    env = {k: v for k, v in {**os.environ, **engine.env}.items() if k not in GATEWAY_VARS}
    env["PATH"] = os.pathsep.join([os.path.dirname(cli), env.get("PATH", "")])  # npm's codex is a Node script
    env["BROWSER"] = "true"
    env.pop("DISPLAY", None)
    env.pop("WAYLAND_DISPLAY", None)
    env["NO_COLOR"] = "1"
    return env


class Logins:
    def __init__(self) -> None:
        self.status: dict[str, dict[str, Any]] = {}  # engine id -> {logged_in, account, checked}
        self.flows: dict[str, Flow] = {}
        self.locks: dict[str, asyncio.Lock] = {}

    def lock(self, engine_id: str) -> asyncio.Lock:
        """Held while a sign-in is read or changed, so a slow check never reports the one before."""
        return self.locks.setdefault(engine_id, asyncio.Lock())

    def cli(self, engine: Engine) -> list[str] | None:
        if engine.gateway == "claude":
            path = claude_cli(engine)
            return [path] if path else None
        if engine.gateway == "codex":
            path = codex_path(engine)
            return [path] if path else None
        return None

    def known(self, engine_id: str) -> bool | None:
        """Cached: is the agent signed in? None when not checked yet."""
        found = self.status.get(engine_id)
        return found["logged_in"] if found else None

    def stale(self, engine_id: str) -> bool:
        found = self.status.get(engine_id)
        return not found or time.monotonic() - found["checked"] >= STATUS_TTL

    def stale_full(self, engine_id: str) -> bool:
        asked = (self.status.get(engine_id) or {}).get("asked")
        return asked is None or time.monotonic() - asked >= STATUS_TTL

    async def check(self, engine: Engine, full: bool = False) -> dict[str, Any]:
        """Ask the agent's CLI whether it is signed in (to its subscription), and as whom. `full`: Codex also tells
        the account's email, plan and used limits, which takes a few seconds; without it the last answer stays."""
        async with self.lock(engine.id):
            return await self._check(engine, full)

    async def _check(self, engine: Engine, full: bool) -> dict[str, Any]:
        cli = self.cli(engine)
        result: dict[str, Any] = {"logged_in": False, "account": None, "error": None}
        if not cli:
            result["error"] = "its command-line login was not found"
        else:
            args = ["auth", "status"] if engine.gateway == "claude" else ["login", "status"]
            try:
                proc = await asyncio.create_subprocess_exec(
                    *cli, *args, stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.STDOUT, env=cli_env(engine, cli[0]),
                )
                out, _ = await asyncio.wait_for(proc.communicate(), timeout=30)
                text = ANSI.sub("", out.decode(errors="replace")).strip()
                if engine.gateway == "claude":
                    data = json.loads(text[text.find("{"):]) if "{" in text else {}
                    result["logged_in"] = bool(data.get("loggedIn"))
                    result["account"] = data.get("email") or data.get("account") or data.get("orgName")
                    plan = data.get("subscriptionType")
                    result["subscription"] = bool(plan) and data.get("authMethod") != "api_key"
                    if result["account"] and plan:
                        result["account"] = f"{result['account']} ({plan})"
                else:
                    result["logged_in"] = proc.returncode == 0 and "not logged in" not in text.lower()
                    if result["logged_in"]:
                        result["account"] = text.splitlines()[-1][:120] if text else None
                    await self._who(engine, cli, result, full)
            except (OSError, ValueError, TimeoutError) as exc:
                result["error"] = f"status check failed: {exc}"
        result["checked"] = time.monotonic()
        self.status[engine.id] = result
        return result

    async def _who(self, engine: Engine, cli: list[str], result: dict[str, Any], full: bool) -> None:
        """A Codex account's email, plan and used limits: asked now (`full`), else as last told."""
        fields = ("email", "plan", "key", "usage", "expired", "asked")
        last = self.status.get(engine.id) or {}
        told = {k: last.get(k) for k in fields} if last.get("logged_in") else dict.fromkeys(fields)
        if full:
            told["usage"] = None  # a failed refresh must never present old percentages as fresh
            told["asked"] = time.monotonic()  # also when it fails: not again before a minute is over
            if result["logged_in"]:
                try:
                    new = await codex_accounts.read_account(cli, cli_env(engine, cli[0]))
                    result["error"] = new.pop("error")
                    # No answer about who it is (offline, an expired sign-in): it is still who it was.
                    told.update({k: v for k, v in new.items() if v is not None})
                except (OSError, ValueError, TimeoutError) as exc:
                    log.warning("%s: could not read the account: %s", engine.id, exc or type(exc).__name__)
        if not result["logged_in"]:
            told = {**dict.fromkeys(fields), "asked": told["asked"]}
        result.update(told, expired=bool(told["expired"]))
        if told["email"]:
            result["account"] = f"{told['email']} ({told['plan']})" if told["plan"] else told["email"]

    async def start(self, engine: Engine, on_done, adopt: Callable[[], Awaitable[dict[str, Any]]] | None = None,
                    discard: Callable[[], None] | None = None) -> dict[str, Any]:
        """Start the agent's sign-in and return what the owner needs: the link, and a code to type if any.

        `adopt` runs once the CLI is done, puts the sign-in where it belongs and returns its status (default: check
        the engine). `discard` runs at the end, however it ended."""
        cli = self.cli(engine)
        if not cli:
            raise LoginError(f"{engine.name}: its command-line login was not found")
        old = self.flows.get(engine.id)
        if old and old.active:
            if discard:
                discard()
            return old.view()
        args = ["auth", "login", "--claudeai"] if engine.gateway == "claude" else ["login", "--device-auth"]
        proc = await asyncio.create_subprocess_exec(
            *cli, *args, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.STDOUT, env=cli_env(engine, cli[0]), start_new_session=True,
        )
        flow = Flow(engine=engine.id, proc=proc, paste=engine.gateway == "claude")
        self.flows[engine.id] = flow
        flow.task = asyncio.create_task(self._follow(engine, flow, on_done, adopt, discard))
        try:
            await asyncio.wait_for(flow.ready.wait(), timeout=30)
        except TimeoutError:
            await self.cancel(engine.id)
            raise LoginError(f"{engine.name}: the sign-in did not show a link") from None
        if flow.state == "failed":
            raise LoginError(f"{engine.name}: {flow.error}")
        return flow.view()

    async def _follow(self, engine: Engine, flow: Flow, on_done, adopt, discard) -> None:
        try:
            await self._run(engine, flow, on_done, adopt)
        finally:
            if discard:
                discard()

    async def _run(self, engine: Engine, flow: Flow, on_done, adopt) -> None:
        """Read the CLI's output until it shows the link (and code), then wait for it to finish."""
        assert flow.proc.stdout is not None
        try:
            async with asyncio.timeout(FLOW_TIMEOUT):
                while True:
                    chunk = await flow.proc.stdout.read(4096)
                    if not chunk:
                        break
                    flow.output = (flow.output + ANSI.sub("", chunk.decode(errors="replace")))[-8000:]
                    if flow.url is None:
                        urls = [u.rstrip(".,)") for u in URL.findall(flow.output)]
                        flow.url = next((u for u in urls if "oauth" in u or "device" in u or "auth" in u), None)
                    if flow.code is None and not flow.paste:
                        found = DEVICE_CODE.search(flow.output.split(flow.url or "\x00")[-1] if flow.url else "")
                        flow.code = found.group(0) if found else None
                    if flow.url and (flow.paste or flow.code) and flow.state == "starting":
                        flow.state = "waiting"
                        flow.ready.set()
                code = await flow.proc.wait()
        except TimeoutError:
            flow.proc.kill()
            code = -1
            flow.error = "the sign-in timed out; start it again"
        if flow.state == "cancelled":
            flow.ready.set()
            return
        if code == 0:
            flow.state = "finishing"
            try:
                status = await (adopt() if adopt else self.check(engine, full=True))
            except (LoginError, codex_accounts.AccountError, OSError) as exc:
                log.warning("%s: the sign-in could not be kept: %s", engine.id, exc)
                status, flow.error = {"logged_in": False}, str(exc)
            flow.state = "done" if status["logged_in"] else "failed"
            flow.account = status.get("account")
            if not status["logged_in"]:
                flow.error = flow.error or "the sign-in finished but the agent still reports no login"
        else:
            flow.state = "failed"
            last = [line.strip() for line in flow.output.splitlines() if line.strip()]
            flow.error = flow.error or (last[-1][:200] if last else f"exited with {code}")
        flow.ready.set()
        if flow.state == "done":
            await on_done(engine.id)

    async def submit(self, engine_id: str, code: str) -> dict[str, Any]:
        """Claude Code: pass the code from the sign-in page to the waiting CLI and wait for it to finish."""
        flow = self.flows.get(engine_id)
        if not flow or flow.state != "waiting" or not flow.paste:
            raise LoginError("no sign-in is waiting for a code; start it again")
        assert flow.proc.stdin is not None
        flow.state = "finishing"
        flow.proc.stdin.write(code.strip().encode() + b"\n")
        await flow.proc.stdin.drain()
        if flow.task:
            try:
                await asyncio.wait_for(asyncio.shield(flow.task), timeout=90)
            except TimeoutError:
                pass
        return flow.view()

    async def cancel(self, engine_id: str) -> None:
        flow = self.flows.get(engine_id)
        if flow and flow.active:
            flow.state = "cancelled"
            if flow.proc.returncode is None:
                flow.proc.kill()

    async def logout(self, engine: Engine) -> dict[str, Any]:
        cli = self.cli(engine)
        if not cli:
            raise LoginError(f"{engine.name}: its command-line login was not found")
        args = ["auth", "logout"] if engine.gateway == "claude" else ["logout"]
        async with self.lock(engine.id):
            proc = await asyncio.create_subprocess_exec(
                *cli, *args, stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.DEVNULL,
                stderr=asyncio.subprocess.DEVNULL, env=cli_env(engine, cli[0]),
            )
            await asyncio.wait_for(proc.wait(), timeout=30)
            return await self._check(engine, full=True)

    def flow(self, engine_id: str) -> dict[str, Any] | None:
        flow = self.flows.get(engine_id)
        return flow.view() if flow else None

    async def close(self) -> None:
        for engine_id in list(self.flows):
            await self.cancel(engine_id)
