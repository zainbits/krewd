"""One-time download tickets, so a browser's own download manager can fetch a file.

The web app authenticates with a bearer token in a header, which a plain browser download cannot send. So the app
first asks for a ticket (an authenticated call), then submits it in a form post (never in a URL, so it is not in any
log or history); the browser streams the file straight to its downloads. A ticket names one file, works once, and
only for a minute; tickets live in memory only.
"""
from __future__ import annotations

import secrets
import time
from dataclasses import dataclass
from pathlib import Path

TTL_SECONDS = 60
MAX_OPEN = 200


class TooMany(Exception):
    pass


@dataclass(frozen=True)
class Ticket:
    path: Path
    name: str
    mime: str
    expires: float


def clean_name(name: str | None) -> str | None:
    """A file name for the browser to save as: no folders, no control characters."""
    if not name:
        return None
    name = name.replace("\\", "/").rsplit("/", 1)[-1]
    name = "".join(c for c in name if c.isprintable()).strip().strip(".")
    return name[:200] or None


class Downloads:
    def __init__(self, ttl: float = TTL_SECONDS, clock=time.monotonic):
        self._open: dict[str, Ticket] = {}
        self._ttl = ttl
        self._clock = clock

    def issue(self, path: Path, name: str, mime: str) -> str:
        now = self._clock()
        for key in [k for k, t in self._open.items() if t.expires <= now]:
            del self._open[key]
        if len(self._open) >= MAX_OPEN:
            raise TooMany("too many downloads are waiting to start")
        ticket = secrets.token_urlsafe(32)
        self._open[ticket] = Ticket(path, name, mime, now + self._ttl)
        return ticket

    def redeem(self, ticket: str) -> Ticket | None:
        """The ticket's file, once: a used, unknown or expired ticket gives None."""
        found = self._open.pop(ticket, None) if ticket else None
        if found is None or found.expires <= self._clock() or not found.path.is_file():
            return None
        return found
