"""Codex accounts: several ChatGPT sign-ins for one Codex agent, one of them active at a time.

Codex keeps one sign-in per home folder (CODEX_HOME). The main account is the machine's own `~/.codex`, which the
owner's `codex` in a terminal uses too. Every other account has a home of its own, `<data>/codex-accounts/<agent>/<id>`,
which holds only what belongs to the account (its `auth.json`, and caches such as its model list). Everything else is
the main home's: links for the chats, settings, rules and skills (`SHARED`), and `CODEX_SQLITE_HOME` for Codex's
databases. So a chat goes on under any account, and what one account's turn added is there for the next.

`accounts.json` beside the homes lists the accounts in order, the active one, and each one's email, plan and identity as
Codex last told them (`account/read` of `codex app-server`): never a token. An account's identity is its ChatGPT account
and user id, so signing in to one that is already here renews its sign-in instead of listing it twice.

A sign-in runs in a new, empty home (`new-...`); only a finished one is moved to where it belongs (`Hub._adopt_login`).
Krewd never copies a sign-in, only moves it: two homes with one refresh token would sign each other out.
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import secrets
import shutil
import signal
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from . import __version__
from .config import Engine

log = logging.getLogger("krewd.codex")

MAIN = "main"
ACCOUNT_ID = re.compile(r"^a[0-9a-f]{8}$")
AUTH = "auth.json"
# What the accounts share with the main home. Folders in MADE are created there first, so a new one is never private.
MADE = ("sessions", "archived_sessions", "generated_images", "thread-writer-locks")
SHARED = (*MADE, "skills", "rules", "prompts", "AGENTS.md", "AGENTS.override.md", "config.toml", "session_index.jsonl")
READ_TIMEOUT = 30.0
LINE_LIMIT = 4 * 1024 * 1024


class AccountError(Exception):
    """An account cannot be used or changed as asked."""


class CodexAccounts:
    def __init__(self, folder: Path, main_home: Path | None = None):
        self.folder = folder
        self.main_dir = main_home  # Settings.codex_dir; None: Codex's own default
        self.lists: dict[str, dict[str, Any]] = {}  # agent -> accounts.json

    # the list

    def _file(self, engine_id: str) -> Path:
        return self.folder / engine_id / "accounts.json"

    def _list(self, engine_id: str) -> dict[str, Any]:
        found = self.lists.get(engine_id)
        if found is None:
            try:
                data = json.loads(self._file(engine_id).read_text())
                if not isinstance(data, dict):
                    raise ValueError("not a list of accounts")
            except FileNotFoundError:
                data = {}
            except (OSError, ValueError) as exc:
                data = self._recover(engine_id, exc)
            kept = [a for a in data.get("accounts", []) if a.get("id") == MAIN or ACCOUNT_ID.match(str(a.get("id")))]
            if not any(a["id"] == MAIN for a in kept):
                kept.insert(0, {"id": MAIN})
            active = data.get("active")
            found = {"active": active if any(a["id"] == active for a in kept) else MAIN, "accounts": kept}
            self.lists[engine_id] = found
        return found

    def _recover(self, engine_id: str, problem: Exception) -> dict[str, Any]:
        """A list that cannot be read must not stop the agents: it is kept aside, and the accounts are found again by
        their homes. Codex runs on the main one until the owner picks; the emails come back with the next check."""
        path = self._file(engine_id)
        log.error("%s cannot be read (%s): kept as %s.unreadable, the accounts are listed from their homes", path, problem, path.name)
        try:
            os.replace(path, path.with_name(f"{path.name}.unreadable"))
        except OSError as exc:
            log.error("could not keep %s aside: %s", path, exc)
        return {"accounts": [{"id": p.name} for p in sorted(path.parent.glob("a*")) if p.is_dir()]}

    def _save(self, engine_id: str, wanted: dict[str, Any]) -> None:
        path = self._file(engine_id)
        path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        _write_private(path, json.dumps(wanted, indent=2, ensure_ascii=False).encode() + b"\n")
        self.lists[engine_id] = wanted

    def all(self, engine_id: str) -> list[dict[str, Any]]:
        return [dict(a) for a in self._list(engine_id)["accounts"]]

    def get(self, engine_id: str, account_id: str) -> dict[str, Any] | None:
        return next((a for a in self.all(engine_id) if a["id"] == account_id), None)

    def active(self, engine_id: str) -> str:
        return self._list(engine_id)["active"]

    def activate(self, engine_id: str, account_id: str) -> None:
        self._save(engine_id, {**self._list(engine_id), "active": account_id})

    def by_key(self, engine_id: str, key: str | None) -> str | None:
        return next((a["id"] for a in self.all(engine_id) if key and a.get("key") == key), None)

    def remember(self, engine_id: str, account_id: str, status: dict[str, Any]) -> None:
        """Keep who the account is, as Codex told it: its pill keeps its email when it is signed out later."""
        told = {k: status[k] for k in ("email", "plan", "key") if status.get(k)}
        accounts = self.all(engine_id)
        current = next((a for a in accounts if a["id"] == account_id), None)
        if current is None:
            accounts.append({"id": account_id, **told})
        elif told and any(current.get(k) != v for k, v in told.items()):
            current.update(told)
        else:
            return
        self._save(engine_id, {**self._list(engine_id), "accounts": accounts})

    def remove(self, engine: Engine, account_id: str) -> None:
        if account_id == MAIN or account_id == self.active(engine.id):
            raise AccountError("the main account and the active one stay")
        home = self.home(engine, account_id)
        self._save(engine.id, {**self._list(engine.id),
                               "accounts": [a for a in self.all(engine.id) if a["id"] != account_id]})
        if home.is_dir():
            shutil.rmtree(home)  # its links go, never what they point at

    # homes

    def main_home(self, engine: Engine) -> Path:
        own = engine.env.get("CODEX_HOME")
        if own:
            return Path(os.path.expanduser(own))
        return self.main_dir or Path(os.environ.get("CODEX_HOME") or Path.home() / ".codex")

    def home(self, engine: Engine, account_id: str) -> Path:
        if account_id == MAIN:
            return self.main_home(engine)
        if not ACCOUNT_ID.match(account_id):
            raise AccountError("no such account")
        return self.folder / engine.id / account_id

    def env(self, engine: Engine, account_id: str) -> dict[str, str]:
        """What makes a Codex process run on the account."""
        main = self.main_home(engine)
        if account_id == MAIN:
            return {"CODEX_HOME": str(main)} if self.main_dir and "CODEX_HOME" not in engine.env else {}
        env = {"CODEX_HOME": str(self.home(engine, account_id))}
        if "CODEX_SQLITE_HOME" not in engine.env:
            env["CODEX_SQLITE_HOME"] = os.environ.get("CODEX_SQLITE_HOME") or str(main)
        return env

    def link(self, engine: Engine, account_id: str) -> None:
        """Bring the account's home in step with the main one: called before each Codex process on it starts."""
        if account_id == MAIN:
            return
        main, home = self.main_home(engine), self.home(engine, account_id)
        for name in MADE:
            (main / name).mkdir(parents=True, exist_ok=True, mode=0o700)
        home.mkdir(parents=True, exist_ok=True, mode=0o700)
        for name in SHARED:
            source, place = main / name, home / name
            if place.is_symlink():
                if source.exists() and os.readlink(place) == str(source):
                    continue
                place.unlink()
            elif place.is_dir():
                if any(p.name != ".system" for p in place.iterdir()):  # Codex puts its own skills in skills/.system
                    raise AccountError(f"{place} holds files of its own: move them to {source} first")
                shutil.rmtree(place)
            elif place.exists():
                # Codex replaced the link with a file of its own (it saves some files by renaming a new one over them).
                if source.exists() and place.read_bytes() != source.read_bytes():
                    aside = home / f"{name}.own"
                    os.replace(place, aside)
                    log.warning("codex account %s had its own %s: kept as %s, the shared one is used", account_id, name, aside)
                else:
                    place.unlink()
            if source.exists():
                place.symlink_to(source)

    # sign-ins

    def new_home(self, engine: Engine) -> Path:
        """An empty home for a sign-in in progress. It keeps the login in a file, which `place` can move."""
        home = self.folder / engine.id / f"new-{secrets.token_hex(4)}"
        home.mkdir(parents=True, mode=0o700)
        (home / "config.toml").write_text('cli_auth_credentials_store = "file"\n')
        return home

    def discard(self, home: Path) -> None:
        if home.name.startswith("new-") and home.is_relative_to(self.folder):
            shutil.rmtree(home, ignore_errors=True)

    def sweep(self, engine: Engine) -> None:
        """Sign-ins a restart cut off."""
        for home in (self.folder / engine.id).glob("new-*"):
            self.discard(home)

    def new_id(self) -> str:
        return f"a{secrets.token_hex(4)}"

    def place(self, engine: Engine, source: Path, account_id: str) -> None:
        """Move the sign-in of `source` to the account's home, over the one there."""
        self.link(engine, account_id)
        home = self.home(engine, account_id)
        home.mkdir(parents=True, exist_ok=True, mode=0o700)
        try:
            content = (source / AUTH).read_bytes()
        except FileNotFoundError:
            raise AccountError("Codex left no sign-in to keep") from None
        _write_private(Path(os.path.realpath(home / AUTH)), content)
        (source / AUTH).unlink()


def _write_private(path: Path, content: bytes) -> None:
    """Replace a file atomically, readable only by the owner from the start."""
    temp = path.with_name(f".{path.name}.{secrets.token_hex(4)}")
    fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        with os.fdopen(fd, "wb") as out:
            out.write(content)
            out.flush()
            os.fsync(out.fileno())
        os.replace(temp, path)
    except BaseException:
        temp.unlink(missing_ok=True)
        raise


# what Codex says about an account


async def read_account(cli: list[str], env: dict[str, str]) -> dict[str, Any]:
    """Who is signed in and how much of the plan's limits is used, from `codex app-server` (no tokens spent).

    `{email, plan, key, usage, expired, error}`. `expired`: OpenAI no longer takes the sign-in. Raises OSError,
    ValueError or TimeoutError when Codex does not answer (an older one, say)."""
    proc = await asyncio.create_subprocess_exec(
        *cli, "app-server", stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.DEVNULL, env=env, start_new_session=True, limit=LINE_LIMIT,
    )
    assert proc.stdin is not None and proc.stdout is not None
    count = 0

    async def call(method: str, params: dict[str, Any]) -> dict[str, Any]:
        nonlocal count
        count += 1
        proc.stdin.write(json.dumps({"id": count, "method": method, "params": params}).encode() + b"\n")
        await proc.stdin.drain()
        while line := await proc.stdout.readline():
            message = json.loads(line)
            if message.get("id") == count and "method" not in message:
                return message
        raise ValueError("codex app-server ended without an answer")

    result: dict[str, Any] = {"email": None, "plan": None, "key": None, "usage": None, "expired": False, "error": None}
    try:
        async with asyncio.timeout(READ_TIMEOUT):
            started = await call("initialize", {"clientInfo": {"name": "krewd", "version": __version__}})
            if "error" in started:
                raise ValueError(_problem(started))
            proc.stdin.write(b'{"method":"initialized"}\n')
            read = await call("account/read", {})
            if "error" in read:
                result["error"], result["expired"] = _problem(read), _expired(read)
                return result
            told = read.get("result") or {}
            account = told.get("account") or {}
            routing = told.get("workspaceRouting") or {}
            result["email"], result["plan"] = account.get("email"), account.get("planType")
            ids = [routing.get("chatgptAccountId"), told.get("userId")]
            result["key"] = "/".join(str(i) for i in ids if i) or account.get("email")
            if account.get("type") == "chatgpt":
                limits = await call("account/rateLimits/read", {})
                if "error" in limits:
                    result["error"], result["expired"] = _problem(limits), _expired(limits)
                else:
                    result["usage"] = usage_of(limits.get("result") or {})
        return result
    except (BrokenPipeError, ConnectionResetError) as exc:
        raise ValueError("codex app-server ended without an answer") from exc
    finally:
        await asyncio.shield(_end(proc))


async def _end(proc: asyncio.subprocess.Process) -> None:
    """Closing its input ends app-server; its process group is killed when it does not (codex is a Node wrapper)."""
    if proc.stdin:
        proc.stdin.close()
    try:
        await asyncio.wait_for(proc.wait(), 3)
    except TimeoutError:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        await proc.wait()


def _problem(answer: dict[str, Any]) -> str:
    text = str((answer.get("error") or {}).get("message") or "unknown error")
    return text.split("; content-type=")[0][:200]


def _expired(answer: dict[str, Any]) -> bool:
    text = _problem(answer).lower()
    return "401" in text or "sign in again" in text or "log in again" in text


def usage_of(limits: dict[str, Any]) -> dict[str, Any] | None:
    """The plan's windows (5 hours, a week), shortest first: `{windows: [{minutes, used_percent, resets_at}]}`."""
    found = limits.get("rateLimits") or {}
    windows = []
    for window in (found.get("primary"), found.get("secondary")):
        if not window or window.get("usedPercent") is None or not window.get("windowDurationMins"):
            continue
        resets = window.get("resetsAt")
        windows.append({
            "minutes": int(window["windowDurationMins"]),
            "used_percent": max(0, min(100, round(float(window["usedPercent"])))),
            "resets_at": datetime.fromtimestamp(resets, UTC).isoformat() if resets else None,
        })
    return {"windows": sorted(windows, key=lambda w: w["minutes"])} if windows else None
