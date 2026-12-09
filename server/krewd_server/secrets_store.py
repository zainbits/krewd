"""Sign-in requests: an agent asks for a password, an OTP or another secret; the owner types it on the phone.

The agent never sees the value. `krewd secret request` asks, the phone shows a secure sheet (password manager
autofill, no screenshots), and after the owner's fingerprint the server types the values straight into the
page's fields and submits the form. Values exist only in memory for that moment: never in the database, the
logs, the events or the agent's messages. Each request works once, only on the site it was made for, and
expires.

A request for a command (`krewd secret run`) has no page: after the fingerprint the server holds the values in
memory until the `krewd` process that asked takes them, once, with the claim only it was given
(`TAKE_SECONDS`), and runs its command with them. They are never kept for a retry: each run asks again.

An admin command (`krewd sudo`, see `sudo_runs.py`) is a command request whose values never leave the server:
the server runs the exact command it showed with sudo itself, and the asking process only reads the output.
"""

from __future__ import annotations

import asyncio
import time
import uuid
from dataclasses import dataclass, field
from typing import Any
from urllib.parse import urlsplit

KINDS = {"username": "Username or email", "email": "Email", "password": "Password", "otp": "One-time code", "text": "Value"}
REQUEST_SECONDS = 600
TAKE_SECONDS = 120  # a filled command request's values wait this long for the asking `krewd` process
TERMINAL = ("filled", "cancelled", "expired", "failed")


def origin(url: str) -> str:
    parts = urlsplit(url or "")
    return f"{parts.scheme}://{parts.netloc}" if parts.scheme in ("http", "https") and parts.netloc else ""


@dataclass
class SecretRequest:
    id: uuid.UUID
    session_id: uuid.UUID
    tab_id: str
    url: str
    title: str
    reason: str
    fields: list[dict[str, Any]]  # {name, label, kind, selector}
    submit: str  # "enter", "none" or a CSS selector to click
    created: float = field(default_factory=time.time)
    status: str = "pending"
    result_url: str | None = None
    error: str | None = None
    done: asyncio.Event = field(default_factory=asyncio.Event)
    command: str | None = None  # `krewd secret run`: the command the values go to (shown to the owner); no tab
    claim: str = ""  # only the asking `krewd` process knows it; never in json()
    values: dict[str, str] | None = field(default=None, repr=False)  # a filled command request's, until taken
    filled_at: float | None = None
    sudo: Any = None  # `krewd sudo`: the SudoRun (argv, folder, output); the password goes only to sudo
    warnings: list[str] = field(default_factory=list)  # what the owner should read twice (never a block)

    def take(self) -> dict[str, str] | None:
        """The values, once; then they are gone."""
        values, self.values = self.values, None
        return values

    @property
    def origin(self) -> str:
        return origin(self.url)

    @property
    def expires(self) -> float:
        return self.created + REQUEST_SECONDS

    def json(self) -> dict[str, Any]:
        return {
            "id": str(self.id), "session_id": str(self.session_id), "tab_id": self.tab_id,
            "site": urlsplit(self.url).netloc, "origin": self.origin, "title": self.title, "reason": self.reason,
            "fields": [{"name": f["name"], "label": f["label"], "kind": f["kind"]} for f in self.fields],
            "status": self.status, "expires_at": self.expires, "url": self.result_url, "error": self.error,
            "command": self.command, "sudo": self.sudo is not None, "warnings": self.warnings,
            "cwd": self.sudo.cwd if self.sudo is not None else None,
        }


def parse_fields(raw: list[dict[str, Any]] | None) -> list[dict[str, Any]]:
    """Fields the agent asks for; default: username and password."""
    raw = raw or [{"kind": "username"}, {"kind": "password"}]
    out, names = [], set()
    for item in raw[:6]:
        kind = str(item.get("kind") or item.get("name") or "text").lower()
        if kind not in KINDS:
            kind = "text"
        name = str(item.get("name") or kind)[:40]
        if name in names:
            name = f"{name}{len(names) + 1}"
        names.add(name)
        out.append({"name": name, "kind": kind, "label": str(item.get("label") or KINDS[kind])[:60],
                    "selector": (str(item["selector"])[:300] if item.get("selector") else None)})
    return out


class Secrets:
    def __init__(self) -> None:
        self.requests: dict[uuid.UUID, SecretRequest] = {}

    def add(self, request: SecretRequest) -> SecretRequest:
        self.expire()
        self.requests[request.id] = request
        return request

    def expire(self) -> list[SecretRequest]:
        now, expired = time.time(), []
        for req in list(self.requests.values()):
            if req.status == "pending" and req.expires < now:
                req.status = "expired"
                req.done.set()
                expired.append(req)
            if req.values is not None and req.filled_at is not None and req.filled_at + TAKE_SECONDS < now:
                req.values = None  # the asking process never came for them
            if req.status in TERMINAL and req.created + REQUEST_SECONDS + 600 < now:
                run = req.sudo
                if run is None or run.task is None or (run.done.is_set() and (run.ended or 0) + 600 < now):
                    del self.requests[req.id]  # an admin command is kept while it runs and 10 min after
        return expired

    def pending(self) -> list[SecretRequest]:
        self.expire()
        return [r for r in self.requests.values() if r.status == "pending"]

    def get(self, request_id: uuid.UUID) -> SecretRequest | None:
        self.expire()
        return self.requests.get(request_id)
