"""Phone control: an agent uses the owner's phone through Krewd's accessibility service on it (`krewd phone`).

The phone holds one WebSocket to the server while its "Krewd phone control" accessibility service is on
(`/api/phone/link`, a paired phone's session only). The service is on only while a chat uses the phone: payment and
banking apps refuse to work while an accessibility service from outside the Play Store is on, so it turns itself
off when the grant ends. Nothing runs on it without a grant: the agent asks with `krewd phone start --reason ...` (a
question of kind "phone", see asks.py), and the owner taps Allow on the phone that should be used. Allowing on the
phone itself works while its service is off (`waking`): the phone turns the service on and links, and the first
command waits up to LINK_WAKE_SECONDS for it. That grant belongs to one chat and one phone; while it lasts the phone
shows a Live Update with Stop (a status bar chip), and the chat's `krewd phone` commands are sent down the link one
at a time and answered there:

- `screen`: the screen as text (the accessibility tree, numbered: `[12] Button "Send"`), or only what changed since
  the last read of this grant (`changes`).
- `shot`: a screenshot. Saved like a tool image (`tool_images.py`), so the chat shows it on the step that took it.
- `tap`, `long`, `type`, `scroll`, `swipe`, `key` (back, home, recents, notifications), `open`, `apps`, `wait`.

The phone checks the grant too: it runs a command only while it has been told of a grant (`grant` message) and
shows the pill. A grant ends with `krewd phone stop`, the pill's Stop (`stop` message), the chat being deleted,
the phone's link going away for good, or GRANT_IDLE_SECONDS without a command. Grants live in memory: a restart
ends them, like the turns that used them.

Typed text and screen contents are never logged.
"""

from __future__ import annotations

import asyncio
import base64
import binascii
import itertools
import time
import uuid
from dataclasses import dataclass, field
from typing import Any, Awaitable, Callable

GRANT_IDLE_SECONDS = 15 * 60
LINK_WAIT_SECONDS = 10  # a command waits this long for a phone that is reconnecting
LINK_WAKE_SECONDS = 90  # ... and this long for one turning its service on after Allow (the owner may flip a switch)
DEFAULT_TIMEOUT = 20.0
MAX_TIMEOUT = 90.0
MAX_TEXT = 200_000  # characters of a screen read kept or returned
MAX_IMAGE = 8 * 1024 * 1024
OPS = ("screen", "shot", "tap", "long", "type", "scroll", "swipe", "key", "open", "apps", "wait")
KEYS = ("back", "home", "recents", "notifications", "enter")


class PhoneError(Exception):
    def __init__(self, message: str, status: int = 409):
        super().__init__(message)
        self.status = status


@dataclass
class Link:
    """A phone's open link: how to send to it, and the commands it has not answered yet."""
    device_id: uuid.UUID
    name: str
    send: Callable[[dict[str, Any]], Awaitable[None]]
    connected: float = field(default_factory=time.time)
    pending: dict[str, asyncio.Future] = field(default_factory=dict)


@dataclass
class Grant:
    session_id: uuid.UUID
    device_id: uuid.UUID
    reason: str
    title: str = ""
    started: float = field(default_factory=time.time)
    used: float = field(default_factory=time.time)
    last_tree: list[str] | None = None  # the last full screen read, for `screen --changes`
    linked: bool = False  # the phone has linked since the grant (until then it may still be turning its service on)
    phone_name: str = "the phone"
    counts: dict[str, int] = field(default_factory=dict)

    def json(self, phone_name: str | None = None) -> dict[str, Any]:
        return {"session_id": str(self.session_id), "device_id": str(self.device_id), "phone": phone_name,
                "reason": self.reason, "started_at": self.started, "used_at": self.used, "counts": dict(self.counts)}


def tree_changes(before: list[str] | None, after: list[str]) -> list[str]:
    """What a new screen read adds to the last one: its new lines (by text, numbers ignored), and how many went."""
    if before is None:
        return after
    def bare(line: str) -> str:
        head, _, rest = line.lstrip().partition("] ")
        return rest if head.startswith("[") and rest else line.strip()
    old = {}
    for line in before:
        old[bare(line)] = old.get(bare(line), 0) + 1
    new_lines = []
    for line in after:
        key = bare(line)
        if old.get(key, 0) > 0:
            old[key] -= 1
        else:
            new_lines.append(line)
    gone = sum(n for n in old.values() if n > 0)
    return new_lines + ([f"({gone} line{'s' if gone != 1 else ''} gone since the last read)"] if gone else [])


class Phones:
    def __init__(self, save_image: Callable[[uuid.UUID, bytes], str], on_change: Callable[[], Awaitable[None]] | None = None):
        self.links: dict[uuid.UUID, Link] = {}
        self.grants: dict[uuid.UUID, Grant] = {}  # by chat
        self._save_image = save_image
        self._on_change = on_change
        self._ids = itertools.count(1)
        self._locks: dict[uuid.UUID, asyncio.Lock] = {}

    # phones

    def available(self) -> list[dict[str, Any]]:
        """Phones with the service on right now (their link is open), each with the chat holding it, if any."""
        out = []
        for link in self.links.values():
            holder = self.holder(link.device_id)
            out.append({"id": str(link.device_id), "name": link.name,
                        "busy": str(holder.session_id) if holder else None})
        return out

    def holder(self, device_id: uuid.UUID) -> Grant | None:
        return next((g for g in self.grants.values() if g.device_id == device_id), None)

    async def connect(self, link: Link) -> None:
        old = self.links.get(link.device_id)
        self.links[link.device_id] = link
        if old is not None:
            self._fail_pending(old, "the phone reconnected while the command ran; run it again")
        grant = self.holder(link.device_id)
        if grant is not None:  # a link that comes back keeps its grant: tell the phone again
            grant.linked = True
            await self._tell(link, {"type": "grant", **grant.json(link.name), "title": grant.title})
        await self._changed()

    async def disconnect(self, link: Link) -> None:
        if self.links.get(link.device_id) is link:
            del self.links[link.device_id]
            self._fail_pending(link, "the phone's link dropped (screen off, network, or the service was turned off)")
            await self._changed()

    def _fail_pending(self, link: Link, why: str) -> None:
        for future in link.pending.values():
            if not future.done():
                future.set_exception(PhoneError(why, 503))
        link.pending.clear()

    # grants

    async def grant(self, session_id: uuid.UUID, device_id: uuid.UUID, reason: str, title: str = "",
                    waking: bool = False, name: str | None = None) -> Grant:
        """Gives the chat the phone. `waking`: the owner allowed on that phone itself, which turns its service on
        now, so it need not be linked yet."""
        link = self.links.get(device_id)
        if link is None and not waking:
            raise PhoneError("that phone is not connected: allow it in the Krewd app on that phone")
        holder = self.holder(device_id)
        if holder is not None and holder.session_id != session_id:
            raise PhoneError("another chat is using that phone now; it has to stop first")
        old = self.grants.get(session_id)
        if old is not None and old.device_id != device_id:
            await self.release(session_id, "moved to another phone")
        grant = self.grants[session_id] = Grant(session_id=session_id, device_id=device_id, reason=reason, title=title,
                                                linked=link is not None,
                                                phone_name=(link.name if link else None) or name or "the phone")
        if link is not None:
            await self._tell(link, {"type": "grant", **grant.json(link.name), "title": title})
        await self._changed()
        return grant

    async def release(self, session_id: uuid.UUID, why: str) -> Grant | None:
        grant = self.grants.pop(session_id, None)
        if grant is None:
            return None
        link = self.links.get(grant.device_id)
        if link is not None:
            await self._tell(link, {"type": "release", "session_id": str(session_id), "why": why})
        await self._changed()
        return grant

    async def stopped_on_phone(self, device_id: uuid.UUID) -> Grant | None:
        """The owner tapped Stop on the phone's pill."""
        grant = self.holder(device_id)
        if grant is None:
            return None
        return await self.release(grant.session_id, "stopped on the phone")

    async def expire(self) -> list[Grant]:
        now, ended = time.time(), []
        for grant in list(self.grants.values()):
            if now - grant.used > GRANT_IDLE_SECONDS:
                if await self.release(grant.session_id, "unused for 15 minutes"):
                    ended.append(grant)
        return ended

    def grant_of(self, session_id: uuid.UUID) -> Grant | None:
        return self.grants.get(session_id)

    # commands

    async def command(self, session_id: uuid.UUID, op: str, args: dict[str, Any], timeout: float = DEFAULT_TIMEOUT) -> dict[str, Any]:
        """Runs one command on the chat's granted phone and returns its answer: {ok, text, image?}."""
        if op not in OPS:
            raise PhoneError(f"unknown phone command {op!r}", 422)
        grant = self.grants.get(session_id)
        if grant is None:
            raise PhoneError("this chat may not use a phone now: ask with `krewd phone start --reason ...` first", 403)
        timeout = max(1.0, min(float(timeout), MAX_TIMEOUT))
        lock = self._locks.setdefault(grant.device_id, asyncio.Lock())
        async with lock:  # one command at a time per phone
            link = self.links.get(grant.device_id)
            waited = 0.0
            while link is None and waited < (LINK_WAIT_SECONDS if grant.linked else LINK_WAKE_SECONDS):
                await asyncio.sleep(0.25)
                waited += 0.25
                link = self.links.get(grant.device_id)
                if self.grants.get(session_id) is not grant:
                    raise PhoneError("phone control ended while waiting for the phone", 403)
            if link is None:
                if not grant.linked:
                    raise PhoneError("the phone has not turned phone control on yet: the owner may still have to "
                                     "switch on Krewd phone control in its Accessibility settings; try again shortly", 503)
                raise PhoneError("the phone is not connected (screen off, no network, or the service is off); "
                                 "ask the owner to unlock it, then try again", 503)
            grant.used = time.time()
            command_id = str(next(self._ids))
            future: asyncio.Future = asyncio.get_running_loop().create_future()
            link.pending[command_id] = future
            wire_args = dict(args)
            if op == "screen":
                wire_args.pop("changes", None)
            try:
                await self._tell(link, {"type": "cmd", "id": command_id, "op": op, "args": wire_args,
                                        "session_id": str(session_id)})
                answer = await asyncio.wait_for(future, timeout + 2)
            except asyncio.TimeoutError:
                raise PhoneError(f"the phone did not answer within {timeout:g} s", 504) from None
            finally:
                link.pending.pop(command_id, None)
            if self.grants.get(session_id) is not grant:
                raise PhoneError("phone control ended (the owner stopped it)", 403)
            grant.used = time.time()
            return self._finish(grant, op, args, answer)

    def _finish(self, grant: Grant, op: str, args: dict[str, Any], answer: dict[str, Any]) -> dict[str, Any]:
        ok = bool(answer.get("ok"))
        text = str(answer.get("text") or "")[:MAX_TEXT]
        out: dict[str, Any] = {"ok": ok, "text": text}
        if not ok:
            out["text"] = text or "the phone could not do it"
            return out
        kind = "read" if op == "screen" else "shot" if op == "shot" else "action"
        grant.counts[kind] = grant.counts.get(kind, 0) + 1
        if op == "screen":
            lines = text.splitlines()
            head, tree = (lines[:1], lines[1:]) if lines and lines[0].startswith("Screen:") else ([], lines)
            if args.get("changes"):
                changed = tree_changes(grant.last_tree, tree)
                out["text"] = "\n".join(head + (["(changes since the last read)"] if grant.last_tree is not None else [])
                                        + (changed or ["(nothing changed)"]))
            grant.last_tree = tree
        if op == "shot":
            data = answer.get("image")
            if not isinstance(data, str):
                return {"ok": False, "text": "the phone sent no picture"}
            try:
                raw = base64.b64decode(data, validate=True)
            except (binascii.Error, ValueError):
                return {"ok": False, "text": "the phone's picture was not readable"}
            if not raw or len(raw) > MAX_IMAGE:
                return {"ok": False, "text": "the phone's picture was empty or too large"}
            out["image"] = self._save_image(grant.session_id, raw)
        return out

    def answer(self, device_id: uuid.UUID, message: dict[str, Any]) -> None:
        """A command's answer from the phone's link."""
        link = self.links.get(device_id)
        future = link.pending.get(str(message.get("id"))) if link else None
        if future is not None and not future.done():
            future.set_result(message)

    # status

    def state(self) -> dict[str, Any]:
        names = {link.device_id: link.name for link in self.links.values()}
        return {"phones": self.available(),
                "grants": [g.json(names.get(g.device_id)) for g in self.grants.values()]}

    async def _tell(self, link: Link, message: dict[str, Any]) -> None:
        try:
            await link.send(message)
        except Exception as exc:  # a dead link: the socket's own loop ends it
            raise PhoneError(f"could not reach the phone ({type(exc).__name__})", 503) from None

    async def _changed(self) -> None:
        if self._on_change is not None:
            await self._on_change()
