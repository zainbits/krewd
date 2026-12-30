"""HTTP API for the Krewd apps. Every route except /api/health and the pairing ones needs a phone session (or the
local token, from this machine); see security.py."""

from __future__ import annotations

import asyncio
import base64
import mimetypes
import os
import time
import hmac
import json
import secrets as tokens
import logging
import uuid
import urllib.parse
from datetime import datetime
from contextlib import asynccontextmanager, suppress
from collections.abc import Callable
from typing import Any, Literal

from fastapi import Depends, FastAPI, Header, HTTPException, Path, Query, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, Response, StreamingResponse
from pydantic import AwareDatetime, BaseModel, Field, ValidationError, field_validator, model_validator

from . import __version__, outputs, tls
from .asks import DEFAULT_SECONDS as ASK_SECONDS, MAX_SECONDS as ASK_MAX_SECONDS, Ask, Asks, location_text
from .secrets_store import SecretRequest, Secrets, origin as url_origin, parse_fields
from . import sudo_runs
from .phone_storage import PhoneStorage, StorageCommand, StorageResult
from .security import Principal, Security, SecurityError
from . import files as shared_files
from .attachments import TooLarge
from .downloads import Downloads, TooMany, clean_name
from .file_previews import PLAY_COOKIE, PLAY_SECONDS, playable
from .browser import KEEPALIVE, BrowserUnavailable, TabGone, Viewer, merge_inputs
from .browsers import MAIN, BrowserError, Fleet, valid_name
from .hub import Conflict, Hub, NotFound, TabTaken
from .alerts import LEVELS, Invalid as AlertInvalid
from .locations import LOCATION_SCRIPT, Invalid as LocationInvalid, Locations
from .profiles import ProfileError
from .routines import Invalid
from .voice import ENROLL_MAX_BYTES, LIVE_MAX_BYTES, VoiceError
from .phone import DEFAULT_TIMEOUT as PHONE_TIMEOUT, KEYS as PHONE_KEYS, MAX_TIMEOUT as PHONE_MAX_TIMEOUT, OPS as PHONE_OPS, \
    Link as PhoneLink, PhoneError, Phones

LONG_POLL_MAX_SECONDS = 30
# The live connection (/api/live): the first message must come within LIVE_HELLO_SECONDS; a client pings at least
# every 4 minutes (15 s while on screen), so one silent for LIVE_IDLE_SECONDS is gone. A send that cannot finish in
# LIVE_SEND_SECONDS means the other end is gone too.
LIVE_HELLO_SECONDS = 10
LIVE_IDLE_SECONDS = 600
LIVE_SEND_SECONDS = 20
LIVE_WAIT_SECONDS = 300
# A tab's socket (/api/browser/tabs/{id}/live): the client confirms every frame and answers the keepalive sent
# every 10 s of stillness, so one silent for TAB_LIVE_IDLE_SECONDS is gone. Input that queues up faster than
# Brave takes it is merged (browser.merge_inputs); more than TAB_INPUT_QUEUE waiting is not a person.
TAB_LIVE_IDLE_SECONDS = 45
TAB_INPUT_QUEUE = 256
# A phone's link (/api/phone/link) pings every 60 s (20 s while it is in use): one silent this long is gone.
PHONE_LINK_IDLE_SECONDS = 150
# The clients' connection logs (temporary, for debugging reconnects): one line per entry, the file kept small.
CLIENT_LOG_MAX_BYTES = 2_000_000
CLIENT_LOG_MAX_ENTRIES = 500


class ClientLog(BaseModel):
    """A client's connection log entries (POST /api/client-log)."""
    client: str = Field(max_length=40)
    entries: list[dict[str, Any]] = Field(max_length=CLIENT_LOG_MAX_ENTRIES)
log = logging.getLogger("krewd.api")


class DownloadAsk(BaseModel):
    """A file the app could GET (`/api/files?path=…`, `/api/attachments/…`, `/api/tool-images/…`), to save as `name`."""
    path: str = Field(min_length=1, max_length=4400)
    name: str | None = Field(default=None, max_length=255)


class TabRef(BaseModel):
    """A tab of the agents' browser, added to the chat with "Add to chat"."""
    id: str = Field(max_length=100)
    title: str = Field(default="", max_length=500)
    url: str = Field(default="", max_length=4000)


class ChatRef(BaseModel):
    """A Krewd chat attached to a message with @."""
    id: uuid.UUID


class Note(BaseModel):
    """A margin note: the owner's reply to one part of an earlier agent message."""
    quote: str = Field(min_length=1, max_length=4000)
    note: str = Field(default="", max_length=4000)
    ref: str | None = Field(default=None, max_length=200)  # where the quote is in the chat (the app's own key)


class WithAttachments(BaseModel):
    text: str = ""
    attachments: list[str] = Field(default_factory=list, max_length=50)  # upload ids from POST /api/uploads
    tabs: list[TabRef] = Field(default_factory=list, max_length=10)
    chats: list[ChatRef] = Field(default_factory=list, max_length=5)
    client_id: str | None = Field(default=None, max_length=64)  # makes a resend idempotent

    @model_validator(mode="after")
    def text_or_files(self):
        # Margin notes (Message only) are a message on their own too.
        if not self.text.strip() and not self.attachments and not self.tabs and not self.chats and not getattr(self, "notes", None):
            raise ValueError("send some text, an attachment, a tab, a chat or a note")
        return self


class NewSession(WithAttachments):
    engine: str | None = None
    mode: str | None = None
    auto_approve: bool = False
    config: dict[str, str] | None = None
    parent_id: uuid.UUID | None = None  # a side session of that chat
    returns: bool = False  # with a parent: a sub-agent, whose finished replies go back to it
    title: str | None = Field(default=None, max_length=200)


class NewProposal(BaseModel):
    session_id: uuid.UUID | None = None  # the proposing chat; without it, the one chat running a turn
    kind: Literal["new", "prompt"] = "new"
    text: str = Field(min_length=1, max_length=50000)
    title: str = Field(default="", max_length=200)
    engine: str | None = Field(default=None, max_length=100)
    returns: bool = False
    target_id: uuid.UUID | None = None  # kind prompt


class ProposalSend(BaseModel):
    text: str | None = Field(default=None, max_length=50000)
    title: str | None = Field(default=None, max_length=200)
    engine: str | None = Field(default=None, max_length=100)
    mode: str | None = None
    config: dict[str, str] | None = None
    returns: bool | None = None
    chats: list[ChatRef] = Field(default_factory=list, max_length=5)


class VoiceStart(BaseModel):
    voice_id: str | None = Field(default=None, pattern=r"^[0-9a-f]{32}$")  # go on with this one if the server has it


class Message(WithAttachments):
    # steer: into the running turn (where the engine supports it); queue: after it; interrupt: stop it, then send.
    delivery: Literal["steer", "queue", "interrupt"] | None = None
    notes: list[Note] = Field(default_factory=list, max_length=20)  # margin notes on parts of earlier replies
    # To a card of the board that is not in progress: "free" (first in line while a heavy card runs) or "now".
    when: Literal["free", "now"] | None = None
    voice: bool = False  # sent from voice mode (heard lines in the composer): the agent gets Krewd's voice rules once


class MessageEdit(WithAttachments):
    """A queued message as edited, whole. `attachments`: new upload ids, and the paths of its own files that stay."""
    notes: list[Note] = Field(default_factory=list, max_length=20)
    delivery: Literal["steer", "queue"] | None = None  # steer: into the running turn (its own turn has gone)


class MessageRelease(BaseModel):
    delivery: Literal["steer", "queue"] | None = None


class CardNew(BaseModel):
    text: str = Field(default="", max_length=100_000)
    title: str | None = Field(default=None, max_length=200)
    project: str | None = Field(default=None, max_length=60)
    urgent: bool = False
    assign: bool = False  # into Assigned; else Backlog
    attachments: list[str] = Field(default_factory=list, max_length=20)
    client_id: str | None = Field(default=None, max_length=100)


class CardEdit(BaseModel):
    title: str | None = Field(default=None, max_length=200)
    project: str | None = Field(default=None, max_length=60)
    urgent: bool | None = None
    idea: str | None = Field(default=None, max_length=100_000)
    attachments: list[str] | None = Field(default=None, max_length=20)  # new upload ids, and paths of files that stay
    prompt: str | None = Field(default=None, max_length=100_000)


class ProjectName(BaseModel):
    name: str = Field(min_length=1, max_length=60)


class CardMove(BaseModel):
    stage: Literal["backlog", "assigned", "paused", "review", "done"]
    placed: bool = False  # the owner picked its place: in front of `before`, or at the end
    before: uuid.UUID | None = None


class CardStart(BaseModel):
    how: Literal["wait", "now"] | None = None


class CardText(BaseModel):
    text: str = Field(min_length=1, max_length=20_000)


class StopFor(BaseModel):
    session_id: uuid.UUID


class BoardSettings(BaseModel):
    wakes: bool | None = None
    context_limit: int | None = None  # null: the default
    config: dict[str, str] | None = None
    mode: str | None = None
    auto_approve: bool | None = None


class BoardEngine(BaseModel):
    engine: str = Field(max_length=100)
    running: Literal["switch", "finish"] = "switch"  # what cards in progress do


class NewWait(BaseModel):
    """`krewd wait`: what ends the wait, any of them."""
    session_id: uuid.UUID | None = None
    agent_session: str | None = Field(default=None, max_length=200)
    what: str = Field(min_length=1, max_length=1000)
    pids: list[int] = Field(default_factory=list, max_length=50)
    tmux: str | None = Field(default=None, max_length=200)
    file: str | None = Field(default=None, max_length=4096)
    at: AwareDatetime | None = None
    expect_at: AwareDatetime | None = None
    until: AwareDatetime | None = None


class BoardSays(BaseModel):
    """One `krewd board` or `krewd card` command."""
    session_id: uuid.UUID | None = None
    agent_session: str | None = Field(default=None, max_length=200)
    card: str | None = Field(default=None, max_length=40)
    cards: list[str] = Field(default_factory=list, max_length=200)
    target: str | None = Field(default=None, max_length=40)
    text: str | None = Field(default=None, max_length=100_000)
    title: str | None = Field(default=None, max_length=200)
    project: str | None = Field(default=None, max_length=60)
    why: str | None = Field(default=None, max_length=1000)
    ask: str | None = Field(default=None, max_length=4000)
    ram: float | None = Field(default=None, ge=0, le=4096)
    gpu: float | None = Field(default=None, ge=0, le=4096)
    minutes: int | None = Field(default=None, ge=1, le=10000)
    heavy: bool | None = None
    full: bool = False
    prompt: str | None = Field(default=None, max_length=100_000)
    guessed: str | None = Field(default=None, max_length=2000)
    keep: bool = False
    n: float | None = Field(default=None, ge=0)
    of: float | None = Field(default=None, gt=0)


class DeleteOutputs(BaseModel):
    days: int = Field(ge=1, le=3650)
    keys: list[str] = Field(min_length=1, max_length=outputs.LIMIT)


class DeleteOldChats(BaseModel):
    days: int = Field(ge=1, le=3650)
    scope: Literal["recent", "older"]
    ids: list[uuid.UUID] = Field(max_length=10000)


class DeleteChats(BaseModel):
    ids: list[uuid.UUID] = Field(max_length=10000)


class SessionChanges(BaseModel):
    title: str | None = Field(default=None, min_length=1, max_length=200)
    auto_approve: bool | None = None
    pinned: bool | None = None
    archived: bool | None = None
    mode: str | None = None
    config: dict[str, str] | None = None
    returns: bool | None = None  # a side session: send its finished replies back to the parent (sub-agent) or not
    project: str | None = Field(default=None, min_length=1, max_length=60)  # its project by name, made when it is new
    project_id: uuid.UUID | None = None  # ... or a known one by id; null takes the chat out

    @field_validator("title")
    @classmethod
    def _title(cls, value: str | None) -> str | None:
        # A title the owner typed: one line, trimmed, never blank. It stays; the agent no longer renames the chat.
        if value is None:
            return None
        value = " ".join(value.split())
        if not value:
            raise ValueError("title is blank")
        return value


class ReadMark(BaseModel):
    seq: int | None = Field(default=None, ge=0)  # the newest event of the chat the app has shown; none: all of it
    unread: bool = False  # true: mark the newest reply unread again


class TriggerFields(BaseModel):
    name: str = Field(default="main", min_length=1, max_length=40)
    schedule: str = Field(min_length=9, max_length=200)  # 5-field cron
    max_attempts: int = Field(default=1, ge=1, le=10)
    enabled: bool = True


class RoutineFields(BaseModel):
    title: str | None = Field(default=None, min_length=1, max_length=200)
    triggers: list[TriggerFields] | None = Field(default=None, max_length=10)  # replaces all triggers, by name
    notes: str | None = Field(default=None, max_length=8000)
    instructions: str | None = Field(default=None, min_length=1, max_length=20000)
    schedule: str | None = Field(default=None, min_length=9, max_length=200)  # 5-field cron
    timezone: str | None = Field(default=None, max_length=64)
    engine: str | None = None
    mode: str | None = None
    config: dict[str, str] | None = None
    auto_approve: bool | None = None
    enabled: bool | None = None
    alarm_on_fail: bool | None = None  # the owner's rule: a failed run rings as a Critical alarm (phone only)
    note: str | None = Field(default=None, max_length=500)  # why it changed, kept with the version
    by: Literal["owner", "agent"] = "owner"


class NewRoutine(RoutineFields):
    title: str = Field(min_length=1, max_length=200)
    instructions: str = Field(min_length=1, max_length=20000)


class ReminderFields(BaseModel):
    text: str | None = Field(default=None, min_length=1, max_length=2000)
    due_at: datetime | None = None  # with its timezone
    agent: bool | None = None  # run an agent when it fires (default on)
    instructions: str | None = Field(default=None, max_length=8000)  # for that agent; not given: Krewd's default
    chats: list[str] | None = Field(default=None, max_length=10)  # chat ids attached to it
    engine: str | None = None
    timezone: str | None = Field(default=None, max_length=64)


class NewReminder(ReminderFields):
    text: str = Field(min_length=1, max_length=2000)
    due_at: datetime
    session_id: uuid.UUID | None = None  # the chat it is set from (an agent's `krewd remind`)
    agent_session: str | None = Field(default=None, max_length=200)
    by: Literal["owner", "agent"] = "owner"


class PushToken(BaseModel):
    token: str = Field(min_length=1, max_length=4096)
    app_version: str | None = Field(default=None, max_length=40)


class NewNeed(BaseModel):
    """A Needs you card from an agent (`krewd needs add`). The same key again updates the card."""
    key: str = Field(min_length=1, max_length=200)
    title: str = Field(min_length=1, max_length=300)
    source: str = Field(default="", max_length=200)
    link: str | None = Field(default=None, max_length=2000)
    due_at: datetime | None = None
    level: Literal["info", "action", "urgent", "critical"] | None = None  # a suggestion: Krewd's rules decide
    session_id: uuid.UUID | None = None  # the agent's chat (from its first prompt)
    again: bool = False  # raise it again even though the owner closed it

    @field_validator("link")
    @classmethod
    def link_kind(cls, value: str | None) -> str | None:
        if value and not value.startswith(("https://", "http://", "krewd://chat/")):
            raise ValueError("a link is an http(s) address or krewd://chat/<id>")
        return value


class NeedAction(BaseModel):
    action: Literal["done", "dismissed", "snooze", "open", "calendar"]
    # snooze: until when; open: snoozed again until then (an undone Done); calendar: the event's start (null: not
    # in the calendar any more)
    until: datetime | None = None


class TestAlert(BaseModel):
    level: Literal["action", "urgent", "critical"] = "critical"


class RunRequest(BaseModel):
    trigger: str | None = Field(default=None, max_length=40)


class FollowUp(BaseModel):
    minutes: float | None = Field(default=None, gt=0, le=720)
    at: datetime | None = None
    reason: str = Field(default="", max_length=300)


class SkipRuns(BaseModel):
    trigger: str | None = Field(default=None, max_length=40)
    runs: int | None = Field(default=None, ge=0, le=100)
    today: bool = False


class RunResult(BaseModel):
    result: Literal["failed", "waiting"]
    reason: str = Field(min_length=1, max_length=300)


class PlayAsk(BaseModel):
    path: str = Field(min_length=1, max_length=4096)


class NotesChange(BaseModel):
    notes: str = Field(max_length=8000)
    append: bool = False
    replace: str | None = Field(default=None, max_length=8000)  # swap this exact passage for `notes`
    by: Literal["owner", "agent"] = "owner"


class NotesRestore(BaseModel):
    id: int
    by: Literal["owner", "agent"] = "owner"


class SchedulePreview(BaseModel):
    schedule: str = Field(min_length=1, max_length=200)
    timezone: str | None = Field(default=None, max_length=64)


class ProfileFields(BaseModel):
    name: str | None = Field(default=None, max_length=60)
    openai: str | None = Field(default=None, max_length=300)  # "" removes it
    anthropic: str | None = Field(default=None, max_length=300)
    key: str | None = Field(default=None, max_length=1000)  # write-only; never sent back
    preset: str | None = Field(default=None, max_length=40)  # on create: start from a preset (only the key needed)


# Keys may only arrive over an encrypted, verified connection: Krewd's own HTTPS (the app pins its certificate),
# or from this machine, where an HTTPS proxy in front of Krewd (Tailscale Serve, Caddy...) and local tools connect.
LOOPBACK = {"127.0.0.1", "::1", "localhost"}


def verified_channel(request: Request) -> bool:
    if request.scope.get("krewd_tls"):
        return True
    # The socket's own peer, not the X-Forwarded-For caller: Tailscale Serve connects from loopback for a phone.
    peer = request.scope.get("krewd_peer", request.client.host if request.client else None)
    return peer in LOOPBACK


class LoginCode(BaseModel):
    code: str = Field(min_length=4, max_length=2000)


class AgentProfile(BaseModel):
    profile: str | None = Field(default=None, max_length=40)


class AgentAccount(BaseModel):
    account: str = Field(max_length=40)


class ContextLimit(BaseModel):
    limit: int | None = Field(default=None, ge=1)


class EngineSwitch(BaseModel):
    engine: str = Field(min_length=1, max_length=100)
    config: dict[str, str] | None = None
    mode: str | None = None


class Decision(BaseModel):
    option_id: str


class BrowserInput(BaseModel):
    # tap/scroll: x, y as 0..1 of the frame; scroll: dx, dy as 0..1 of the frame; text; key; navigate.
    type: str
    x: float | None = None
    y: float | None = None
    dx: float | None = None
    dy: float | None = None
    text: str | None = Field(default=None, max_length=10000)
    key: str | None = None
    modifiers: list[Literal["ctrl", "alt", "shift", "meta"]] | None = Field(default=None, max_length=4)  # with key
    action: str | None = None
    url: str | None = None
    button: str | None = None
    clicks: int | None = None
    held: bool | None = None

    def __repr__(self) -> str:  # never show typed text in logs or tracebacks
        return f"BrowserInput(type={self.type!r})"

    __str__ = __repr__


class TabClaim(BaseModel):
    """An agent's browser-harness claims a tab for its chat (deploy/browser-harness/agent_helpers.py)."""
    agent_session: str = Field(min_length=1, max_length=200)
    tab_id: str = Field(min_length=1, max_length=200)


class NewTab(BaseModel):
    url: str | None = Field(default=None, max_length=4000)
    browser: str | None = Field(default=None, max_length=32)  # a person's browser (none: main)


class CloseUnusedTabs(BaseModel):
    keep: list[str] = Field(default_factory=list, max_length=50)  # tabs the owner is looking at


class BrowserUse(BaseModel):
    """`krewd browser use NAME`: the chat (by its agent session, or its id) uses that browser from now on."""
    agent_session: str | None = Field(default=None, max_length=200)
    session_id: uuid.UUID | None = None
    browser: str = Field(min_length=1, max_length=32)


class BrowserAdd(BaseModel):
    name: str = Field(min_length=1, max_length=32)


class TabView(BaseModel):
    mode: Literal["vertical", "horizontal"]
    width: int = 0  # CSS pixels of the phone's view, for vertical (none: the phone's last size)
    height: int = 0
    scale: float = 0
    by_agent: bool = False  # an agent switching the tab it works in (`krewd browser view`)


PREF_KEY = r"^[a-z0-9][a-z0-9_.-]{0,79}$"
PROMPTS_KEY = "saved_prompts"  # the saved prompts' pref (an array of strings, newest first)
MAX_SAVED_PROMPTS = 12  # as many as the phone's new-task sheet has room for


class LocationApply(BaseModel):
    lat: float = Field(ge=-90, le=90)
    lon: float = Field(ge=-180, le=180)
    accuracy: float = Field(default=50, ge=1, le=100_000)  # metres
    name: str | None = Field(default=None, max_length=80)  # the favorite it comes from, shown in recents
    source: Literal["phone", "manual", "favorite", "recent"] = "manual"


class LocationFavorite(BaseModel):
    name: str = Field(min_length=1, max_length=80)
    lat: float = Field(ge=-90, le=90)
    lon: float = Field(ge=-180, le=180)
    accuracy: float = Field(default=50, ge=1, le=100_000)


class LocationName(BaseModel):
    name: str = Field(min_length=1, max_length=80)


class SecretAsk(BaseModel):
    tab_id: str | None = Field(default=None, max_length=200)
    fields: list[dict[str, Any]] | None = Field(default=None, max_length=6)
    submit: str = Field(default="enter", max_length=300)
    reason: str = Field(default="", max_length=300)
    # `krewd secret run`: the command the values go to (no tab), and the asking chat
    command: str | None = Field(default=None, max_length=300)
    session_id: uuid.UUID | None = None
    agent_session: str | None = Field(default=None, max_length=200)
    # `krewd sudo`: the exact arguments the server itself runs with sudo once the owner approves, and the folder
    sudo: bool = False
    argv: list[str] | None = Field(default=None, max_length=sudo_runs.MAX_ARGS)
    cwd: str | None = Field(default=None, max_length=4000)


class SecretTake(BaseModel):
    claim: str = Field(max_length=100)


class SudoOutput(BaseModel):
    claim: str = Field(max_length=100)
    after: int = Field(default=0, ge=0)
    wait: float = Field(default=20, ge=0, le=30)


class AskNew(BaseModel):
    question: str = Field(min_length=1, max_length=2000)
    kind: Literal["text", "location", "phone"] = "text"
    placeholder: str = Field(default="", max_length=200)
    multiline: bool = False
    timeout: int = Field(default=ASK_SECONDS, ge=30, le=ASK_MAX_SECONDS)
    session_id: uuid.UUID | None = None
    agent_session: str | None = Field(default=None, max_length=200)


class SharedLocation(BaseModel):
    """A device's current position, for a location question (`krewd location`)."""
    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)
    accuracy: float | None = Field(default=None, ge=0, le=1_000_000)  # metres
    time: float | None = Field(default=None, ge=0)  # when the device took it, Unix seconds
    address: str | None = Field(default=None, max_length=500)  # the device's own reverse geocoding, when it had one
    source: Literal["phone", "browser"] | None = None
    auto: bool | None = None  # sent by the phone itself (its Share location without asking setting), not by a tap


class AskAnswer(BaseModel):
    text: str | None = Field(default=None, min_length=1, max_length=20_000)
    location: SharedLocation | None = None
    phone: uuid.UUID | None = None  # a phone question: the phone the owner allows (one of the ask's `phones`)


class PhoneCommand(BaseModel):
    """One `krewd phone` command for the chat's granted phone (see phone.py)."""
    op: Literal[PHONE_OPS]  # type: ignore[valid-type]
    args: dict[str, Any] = Field(default_factory=dict)
    timeout: float = Field(default=PHONE_TIMEOUT, ge=1, le=PHONE_MAX_TIMEOUT)
    session_id: uuid.UUID | None = None
    agent_session: str | None = Field(default=None, max_length=200)

    @model_validator(mode="after")
    def check_args(self) -> "PhoneCommand":
        a = self.args
        if len(json.dumps(a)) > 20_000:
            raise ValueError("arguments too long")
        def num(name: str, lo: float, hi: float, required: bool = False) -> None:
            v = a.get(name)
            if v is None:
                if required:
                    raise ValueError(f"{self.op} needs {name}")
                return
            if isinstance(v, bool) or not isinstance(v, (int, float)) or not lo <= v <= hi:
                raise ValueError(f"{name} must be a number from {lo:g} to {hi:g}")
        num("ref", 1, 100_000)
        num("x", 0, 100_000)
        num("y", 0, 100_000)
        num("x2", 0, 100_000)
        num("y2", 0, 100_000)
        num("ms", 1, 10_000)
        num("seconds", 0, 60)
        if self.op in ("tap", "long") and a.get("ref") is None and (a.get("x") is None or a.get("y") is None):
            raise ValueError(f"{self.op} needs an element number or x and y")
        if self.op == "type" and not isinstance(a.get("text"), str):
            raise ValueError("type needs text")
        if self.op == "scroll" and a.get("direction") not in ("up", "down", "left", "right"):
            raise ValueError("scroll needs a direction: up, down, left or right")
        if self.op == "swipe":
            for name in ("x", "y", "x2", "y2"):
                num(name, 0, 100_000, required=True)
        if self.op == "key" and a.get("key") not in PHONE_KEYS:
            raise ValueError(f"key must be one of {', '.join(PHONE_KEYS)}")
        if self.op == "open" and not (isinstance(a.get("app"), str) and a["app"].strip()):
            raise ValueError("open needs an app name or package")
        return self


class PhoneRelease(BaseModel):
    session_id: uuid.UUID | None = None
    agent_session: str | None = Field(default=None, max_length=200)


class PromptText(BaseModel):
    text: str = Field(min_length=1, max_length=20_000)


def create_app(hub: Hub, token: str, lifespan_hub: bool = True) -> FastAPI:
    @asynccontextmanager
    async def lifespan(_: FastAPI):
        if lifespan_hub:
            await hub.start()
        for name in fleet.names():
            watch_browser(name)
        idle_task = asyncio.create_task(stop_idle_loop())
        phone_task = asyncio.create_task(phone_expiry_loop())
        try:
            yield
        finally:
            for task in [*watchers.values(), idle_task, phone_task]:
                task.cancel()
            for task in [*watchers.values(), idle_task, phone_task]:
                with suppress(asyncio.CancelledError):
                    await task
            await fleet.close()
            if lifespan_hub:
                await hub.close()

    app = FastAPI(title="Krewd", version=__version__, lifespan=lifespan)
    config_dir = hub.settings.token_file.parent  # the config folder (KREWD_CONFIG_DIR)
    fleet = Fleet(hub.settings.cdp_port, config_dir, hub.settings.browser_profile, hub.settings.browser_idle_minutes)
    browser = fleet.main
    locations = Locations(hub.pool, browser, hub.settings.browser_location, script=LOCATION_SCRIPT,
                          others=lambda: [(fleet.get(n), config_dir / f"location-extension-{n}" / "current.js")
                                          for n in fleet.names() if n != MAIN])
    watchers: dict[str, asyncio.Task] = {}

    def watch_browser(name: str) -> None:
        """Follow one browser's tabs (which tab an agent opens or navigates), and fix up after it (re)starts."""
        if name in watchers and not watchers[name].done():
            return
        target = fleet.get(name)

        async def on_connect() -> None:
            with suppress(Exception):
                await hub.forget_tabs({t["id"] for t in await fleet.tabs()})
            if name == MAIN:
                await locations.sync()
            else:
                await locations.push_to(target, config_dir / f"location-extension-{name}" / "current.js")

        async def on_activity(info: dict[str, Any]) -> Any:
            fleet.where[info["id"]] = name
            return await hub.browser_activity(info)

        watchers[name] = asyncio.create_task(target.watch(on_activity, on_connect,
                                                          lambda tab_id: hub.forget_tabs(closed=tab_id)))

    async def stop_idle_loop() -> None:
        """Stop people's browsers nobody has used for KREWD_BROWSER_IDLE_MINUTES (their logins stay on disk)."""
        while True:
            await asyncio.sleep(60)
            try:
                for name in await fleet.idle(hub.tab_busy):
                    await fleet.stop(name)
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                log.warning("idle browser check: %s", exc)
    cert = hub.settings.tls_cert
    security = Security(hub.settings, hub.pool, token, tls.pin(cert) if hub.settings.tls != "off" and cert.is_file() else None)
    secrets_ = Secrets()
    asks_ = Asks()

    async def phones_changed() -> None:
        """A phone's link came or went, or a grant changed: open phone questions list the phones again."""
        for ask in asks_.pending():
            if ask.kind == "phone":
                await emit_ask(ask)
        seq = await hub.emit(None, "phone", phones_.state())
        # Only the newest phone state matters to a client: older ones are dead weight.
        await hub.pool.execute("delete from events where session_id is null and kind = 'phone' and seq < $1", seq)

    def save_phone_image(session_id: uuid.UUID, raw: bytes) -> str:
        names = hub.tool_images.save(session_id, [(base64.b64encode(raw).decode(), "image/jpeg")])
        if not names:
            raise PhoneError("the phone's picture could not be saved", 500)
        return names[0]

    phones_ = Phones(save_phone_image, phones_changed)
    # A chat waiting for the owner's answer does not fold its browser view (hub._fold_views).
    def owner_actions(sid):
        # Expose only the reference and owner-facing prompt. Never include answers, commands or credentials.
        return [{"id": str(r.id), "kind": "secret", "text": r.reason}
                for r in secrets_.pending() if r.session_id == sid] + [
                    {"id": str(a.id), "kind": "question" if a.kind == "text" else a.kind, "text": a.question}
                    for a in asks_.pending() if a.session_id == sid]

    hub.owner_actions = owner_actions
    hub.owner_waits = lambda sid: bool(owner_actions(sid))
    app.state.security = security

    def principal_of(request: Request, authorization: str) -> Principal:
        scheme, _, value = authorization.partition(" ")
        if scheme.lower() != "bearer":
            raise SecurityError("missing or wrong token", 401)
        host = request.client.host if request.client else None
        return security.authenticate(value, host, bool(request.scope.get("krewd_tls")))

    def require_token(request: Request, authorization: str = Header(default="")) -> Principal:
        principal = principal_of(request, authorization)
        request.state.principal = principal
        return principal

    async def require_presence(request: Request, principal: Principal = Depends(require_token)) -> Principal:
        """A sensitive request: once a phone is paired, it needs the owner's fingerprint for this exact request."""
        if security.paired:
            await security.check_presence(principal, request.headers.get("x-krewd-presence", ""), request.method,
                                          request.url.path, await request.body())
        return principal

    @app.exception_handler(SecurityError)
    async def security_error(_, exc: SecurityError):
        return JSONResponse(status_code=exc.status, content={"detail": str(exc)})

    @app.exception_handler(NotFound)
    async def not_found(_, exc: NotFound):
        return JSONResponse(status_code=404, content={"detail": str(exc)})

    @app.exception_handler(BrowserUnavailable)
    async def browser_down(_, exc: BrowserUnavailable):
        return JSONResponse(status_code=503, content={"detail": str(exc)})

    @app.exception_handler(BrowserError)
    async def browser_error(_, exc: BrowserError):
        return JSONResponse(status_code=422, content={"detail": str(exc)})

    @app.exception_handler(TabGone)
    async def tab_gone(_, exc: TabGone):
        return JSONResponse(status_code=404, content={"detail": "that tab is closed"})

    @app.exception_handler(TooLarge)
    async def too_large(_, exc: TooLarge):
        return JSONResponse(status_code=413, content={"detail": str(exc)})

    @app.exception_handler(Invalid)
    async def invalid(_, exc: Invalid):
        return JSONResponse(status_code=422, content={"detail": str(exc)})

    @app.exception_handler(VoiceError)
    async def voice_error(_, exc: VoiceError):
        return JSONResponse(status_code=exc.status, content={"detail": str(exc)})

    @app.exception_handler(AlertInvalid)
    async def alert_invalid(_: Request, exc: AlertInvalid) -> JSONResponse:
        return JSONResponse({"detail": str(exc)}, status_code=422)

    @app.exception_handler(PhoneError)
    async def phone_error(_, exc: PhoneError):
        return JSONResponse(status_code=exc.status, content={"detail": str(exc)})

    @app.exception_handler(Conflict)
    async def conflict(_, exc: Conflict):
        return JSONResponse(status_code=409, content={"detail": str(exc)})

    @app.get("/api/health")
    async def health() -> dict[str, Any]:
        return {"ok": True, "version": __version__}

    @app.get("/api/codex-catalog/{secret}/{engine_id}")
    async def codex_catalog(secret: str, engine_id: str) -> Any:
        """Codex's model catalog for a profile engine, fetched by that engine's Codex (see profiles.py).

        No token: the per-start secret in the path, which only Krewd's own agent processes are given, stands in.
        """
        engine = hub.settings.engines.get(engine_id)
        profile = hub._profile_of(engine) if engine else None
        if not hmac.compare_digest(secret, hub.gateways.secret) or not profile or engine.gateway != "codex":
            raise HTTPException(404, "not found")
        try:
            return await hub.gateways.codex_catalog(engine, profile)
        except ProfileError as exc:
            return JSONResponse(status_code=502, content={"detail": str(exc)})

    auth = [Depends(require_token)]

    @app.get("/api/tls", dependencies=auth)
    async def tls_info() -> dict[str, Any]:
        """The pin of Krewd's own certificate, for an app that reached the server another trusted way."""
        cert = hub.settings.tls_cert
        return {"enabled": hub.settings.tls != "off", "pin": tls.pin(cert) if cert.is_file() else None}

    @app.get("/api/state", dependencies=auth)
    async def state() -> dict[str, Any]:
        return {
            "last_seq": hub.last_seq,
            "engines": hub.engines(),
            "workdir": str(hub.settings.workdir),
        }

    async def key_route(request: Request, body: ProfileFields) -> None:
        if body.key and not verified_channel(request):
            raise HTTPException(403, "Keys are only accepted over HTTPS, never plain HTTP")
        if body.key and security.paired:
            await require_presence(request, request.state.principal)

    # security: the owner's passkeys, phones and browsers, and sessions

    def krewd_tls(request: Request) -> bool:
        return bool(request.scope.get("krewd_tls"))

    async def json_body(request: Request) -> dict[str, Any]:
        try:
            body = await request.json()
        except ValueError:
            raise HTTPException(422, "expected JSON") from None
        if not isinstance(body, dict):
            raise HTTPException(422, "expected a JSON object")
        return body

    @app.post("/api/security/nonce")
    async def security_nonce(request: Request) -> dict[str, Any]:
        """A one-time value to sign (no login: it is useless without the device's or an owner passkey's key)."""
        return security.nonce(str((await json_body(request)).get("purpose", "")))

    @app.post("/api/security/pair", status_code=201)
    async def security_pair(request: Request, authorization: str = Header(default="")) -> dict[str, Any]:
        """Add a phone. The first comes with the setup token; later ones with an owner passkey."""
        principal = None
        if authorization:
            try:
                principal = principal_of(request, authorization)
            except SecurityError:
                principal = None
        if not verified_channel(request):
            raise HTTPException(403, "Phones are only added over HTTPS")
        return await security.pair(await json_body(request), principal, krewd_tls(request))

    @app.post("/api/security/session")
    async def security_session(request: Request) -> dict[str, Any]:
        if not verified_channel(request):
            raise HTTPException(403, "Sessions are only given over HTTPS")
        return await security.session(await json_body(request), krewd_tls(request))

    @app.get("/api/security", dependencies=auth)
    async def security_state(request: Request) -> dict[str, Any]:
        principal: Principal = request.state.principal
        return {"paired": security.paired, "you": principal.kind,
                "devices": await security.devices(principal.device_id) if security.paired else [],
                "keys": security.public_keys(), "passkey_rp_id": security.settings.passkey_rp_id if security.passkeys_on else None}

    @app.post("/api/security/keys", status_code=201, dependencies=auth)
    async def security_add_key(request: Request) -> dict[str, Any]:
        """A new owner passkey (on a security key or the phone), signed for by an owner key already registered."""
        if not verified_channel(request):
            raise HTTPException(403, "Owner keys are only added over HTTPS")
        return await security.add_key(await json_body(request), request.state.principal)

    @app.post("/api/security/keys/{key_id}/remove", dependencies=auth)
    async def security_remove_key(key_id: str, request: Request) -> dict[str, Any]:
        body = await json_body(request) if (await request.body()) else {}
        return await security.remove_key(key_id, body, request.state.principal)

    @app.get("/.well-known/assetlinks.json")
    async def assetlinks() -> Any:
        """What the passkey domain (KREWD_PASSKEY_RP_ID) must serve, so Android lets the app use passkeys for it."""
        if not security.settings.passkey_certs:
            raise HTTPException(404, "passkeys are not set up")
        return security.assetlinks()

    @app.post("/api/security/devices/{device_id}/revoke", dependencies=auth)
    async def security_revoke(device_id: uuid.UUID, request: Request) -> dict[str, Any]:
        body = await json_body(request) if (await request.body()) else {}
        await security.revoke(device_id, body, request.state.principal)
        return {"ok": True}

    @app.post("/api/security/reset", dependencies=auth)
    async def security_reset(request: Request) -> dict[str, Any]:
        """Back to setup, for a lost phone and key: only from this machine (`krewd security reset`)."""
        if request.state.principal.kind not in ("local", "setup") or krewd_tls(request):
            raise HTTPException(403, "Only from the Krewd machine: krewd security reset")
        await security.reset()
        return {"ok": True}

    # the app's own settings, kept here so a new phone starts where the old one was

    @app.get("/api/prefs", dependencies=auth)
    async def prefs() -> dict[str, Any]:
        rows = await hub.pool.fetch("select key, value from app_prefs")
        return {r["key"]: r["value"] for r in rows}

    @app.put("/api/prefs/{key}", dependencies=auth)
    async def set_pref(request: Request, key: str = Path(pattern=PREF_KEY)) -> dict[str, Any]:
        raw = await request.body()
        if len(raw) > 64_000:
            raise HTTPException(413, "too large")
        body = await json_body(request)
        if "value" not in body:
            raise HTTPException(422, "expected {value}")
        if body["value"] is None:
            await hub.pool.execute("delete from app_prefs where key = $1", key)
        else:
            await hub.pool.execute(
                """insert into app_prefs (key, value) values ($1, $2)
                   on conflict (key) do update set value = $2, updated_at = now()""", key, body["value"])
        if key == PROMPTS_KEY:  # an app from before 0.52.0 sends the whole list
            value = body["value"]
            await hub.emit(None, "prompts", {"prompts": [p for p in value if isinstance(p, str)] if isinstance(value, list) else []})
        return {"ok": True}

    # saved prompts for a new task: one list on the server (the `saved_prompts` pref), shared by the phone and
    # the web. Adding and removing change it here in one transaction, so two clients never overwrite each other.

    async def change_prompts(change: Callable[[list[str]], list[str]]) -> list[str]:
        async with hub.pool.acquire() as conn, conn.transaction():
            await conn.execute("insert into app_prefs (key, value) values ($1, '[]'::jsonb) on conflict (key) do nothing",
                               PROMPTS_KEY)
            current = await conn.fetchval("select value from app_prefs where key = $1 for update", PROMPTS_KEY)
            before = [p for p in current if isinstance(p, str)] if isinstance(current, list) else []
            after = change(before)
            if after != before:
                await conn.execute("update app_prefs set value = $2, updated_at = now() where key = $1", PROMPTS_KEY, after)
        if after != before:
            await hub.emit(None, "prompts", {"prompts": after})
        return after

    @app.get("/api/prompts", dependencies=auth)
    async def saved_prompts() -> dict[str, Any]:
        value = await hub.pool.fetchval("select value from app_prefs where key = $1", PROMPTS_KEY)
        return {"prompts": [p for p in value if isinstance(p, str)] if isinstance(value, list) else []}

    @app.post("/api/prompts", dependencies=auth)
    async def save_prompt(body: PromptText) -> dict[str, Any]:
        """Adds a prompt at the top (moves it there when it is saved already); the oldest drop past the limit."""
        text = body.text.strip()
        if not text:
            raise HTTPException(422, "the prompt is empty")
        prompts = await change_prompts(lambda ps: ([text] + [p for p in ps if p != text])[:MAX_SAVED_PROMPTS])
        return {"prompts": prompts}

    @app.post("/api/prompts/remove", dependencies=auth)
    async def remove_prompt(body: PromptText) -> dict[str, Any]:
        prompts = await change_prompts(lambda ps: [p for p in ps if p != body.text and p != body.text.strip()])
        return {"prompts": prompts}

    # sign-in requests: an agent asks, the owner fills it on the phone, the server types it into the page

    async def emit_secret(req: SecretRequest) -> None:
        await hub.emit(req.session_id, "secret", req.json())
        await hub.owner_question(req.session_id)

    async def asking_chat(session_id: uuid.UUID | None, agent_session: str | None) -> uuid.UUID:
        """The chat a `krewd` command runs for: the one named, the agent session's, else the one chat running a turn."""
        if session_id is not None:
            await hub.get_session(session_id)
            return session_id
        found = await hub.session_of_agent(agent_session) if agent_session else None
        if found is not None:
            return found
        running = [rt.id for rt in hub.runtimes.values() if rt.running]
        if len(running) == 1:
            return running[0]
        raise HTTPException(422, "give the chat id (--chat-id): it is at the end of your first prompt, \"This is Krewd chat ...\"")

    @app.post("/api/secrets", dependencies=auth, status_code=201)
    async def ask_secret(body: SecretAsk) -> dict[str, Any]:
        if body.sudo:
            try:
                argv, shown, folder = sudo_runs.check(body.argv or [], body.cwd)
            except ValueError as exc:
                raise HTTPException(422, str(exc)) from None
            session_id = await asking_chat(body.session_id, body.agent_session)
            claim = tokens.token_urlsafe(32)
            user = os.environ.get("USER") or "this machine"
            req = secrets_.add(SecretRequest(
                id=uuid.uuid4(), session_id=session_id, tab_id="", url="", title="", reason=body.reason.strip(),
                fields=[{"name": "password", "kind": "password", "label": f"Password for {user}", "selector": None}],
                submit="none", command=shown, claim=claim, sudo=sudo_runs.SudoRun(argv=argv, cwd=folder),
                warnings=sudo_runs.warnings(argv),
            ))
            await emit_secret(req)
            await hub._alert_chat(session_id, "secret", "action", "Admin (sudo) command in {title}",
                                  (req.reason + "\n" if req.reason else "") + shown
                                  + ("\n" + " ".join(req.warnings) if req.warnings else ""), ref_id=str(req.id))
            return {**req.json(), "claim": claim}
        if body.command is not None:
            command = body.command.strip()
            if not command:
                raise HTTPException(422, "name the command the secret goes to")
            session_id = await asking_chat(body.session_id, body.agent_session)
            fields = parse_fields(body.fields or [{"kind": "password", "label": "Secret"}])
            claim = tokens.token_urlsafe(32)
            req = secrets_.add(SecretRequest(
                id=uuid.uuid4(), session_id=session_id, tab_id="", url="", title="", reason=body.reason.strip(),
                fields=[{**f, "selector": None} for f in fields], submit="none", command=command, claim=claim,
            ))
            await emit_secret(req)
            await hub._alert_chat(session_id, "secret", "action", "Secret for a command in {title}",
                                  (req.reason + "\n" if req.reason else "") + command, ref_id=str(req.id))
            return {**req.json(), "claim": claim}
        tabs = await fleet.tabs()
        tab = next((t for t in tabs if t["id"] == body.tab_id), None) if body.tab_id else None
        if tab is None and body.tab_id is None:
            # The tab of the one task whose agent is running a turn and last drove a tab.
            busy = [t for t in tabs if hub.tab_busy(t["id"])]
            tab = busy[0] if len(busy) == 1 else None
            if tab is None:
                raise HTTPException(422, "name the tab (--tab): no single task is using one right now")
        if tab is None:
            raise HTTPException(404, "that tab is closed")
        session_id = hub.tab_owner.get(tab["id"])
        if session_id is None:
            raise HTTPException(422, "that tab is not used by a Krewd task")
        if not url_origin(tab.get("url", "")):
            raise HTTPException(422, "the tab is not on a website")
        submit = body.submit.strip() or "enter"
        req = secrets_.add(SecretRequest(
            id=uuid.uuid4(), session_id=session_id, tab_id=tab["id"], url=tab.get("url", ""),
            title=tab.get("title") or "", reason=body.reason.strip(), fields=parse_fields(body.fields), submit=submit,
        ))
        await emit_secret(req)
        await hub._alert_chat(session_id, "secret", "action", "Sign in for {title}",
                              f"Sign in on {url_origin(req.url) or 'a website'}" + (f": {req.reason}" if req.reason else ""),
                              ref_id=str(req.id))
        return req.json()

    @app.get("/api/secrets", dependencies=auth)
    async def pending_secrets() -> list[dict[str, Any]]:
        for req in secrets_.expire():
            await emit_secret(req)
        return [r.json() for r in secrets_.pending()]

    @app.get("/api/secrets/{request_id}/wait", dependencies=auth)
    async def wait_secret(request_id: uuid.UUID, timeout: float = Query(default=30, ge=0, le=60)) -> dict[str, Any]:
        req = secrets_.get(request_id)
        if req is None:
            raise HTTPException(404, "no such request")
        if req.status == "pending":
            with suppress(asyncio.TimeoutError):
                await asyncio.wait_for(req.done.wait(), min(timeout, max(0.0, req.expires - time.time())))
            if req.status == "pending" and req.expires <= time.time():
                secrets_.expire()
                await emit_secret(req)
        return req.json()

    @app.post("/api/secrets/{request_id}/cancel", dependencies=auth)
    async def cancel_secret(request_id: uuid.UUID) -> dict[str, Any]:
        req = secrets_.get(request_id)
        if req is None:
            raise HTTPException(404, "no such request")
        if req.status == "pending":
            req.status = "cancelled"
            req.done.set()
            await emit_secret(req)
        return req.json()

    @app.post("/api/secrets/{request_id}/fill")
    async def fill_secret(request_id: uuid.UUID, request: Request, principal: Principal = Depends(require_token)) -> dict[str, Any]:
        """The owner's values, typed into the page. Needs a paired phone, its fingerprint for this exact body, and
        HTTPS. The body is read by hand, so a bad one is never echoed back in a validation error."""
        if not verified_channel(request):
            raise HTTPException(403, "Secrets only go over HTTPS")
        if principal.kind != "device":
            raise HTTPException(403, "Secrets need a paired phone or browser (Settings > Security)")
        await security.check_presence(principal, request.headers.get("x-krewd-presence", ""), request.method,
                                      request.url.path, await request.body())
        req = secrets_.get(request_id)
        if req is None or req.status != "pending":
            raise HTTPException(409, f"that request is {req.status if req else 'gone'}")
        body = await json_body(request)
        values = body.get("values")
        if not isinstance(values, dict) or not all(isinstance(values.get(f["name"]), str) and values.get(f["name"]) for f in req.fields):
            raise HTTPException(422, "every field needs a value")
        if req.sudo is not None:
            # An admin command: the server runs the command it showed; the password goes only to sudo's input.
            req.status, req.filled_at = "filled", time.time()
            sudo_runs.start(req.sudo, values["password"])
            values = body = None  # noqa: F841 - drop the other references to the password
            req.done.set()
            await emit_secret(req)
            return req.json()
        if req.command is not None:
            # No page: the values wait in memory for the asking `krewd` process, which takes them once.
            req.values = {f["name"]: values[f["name"]] for f in req.fields}
            req.status, req.filled_at = "filled", time.time()
            values = body = None  # noqa: F841 - drop the other references to the values
            req.done.set()
            await emit_secret(req)
            return req.json()
        try:
            browser_ = await fleet.browser_of(req.tab_id)
            current = await browser_.page_url(req.tab_id)
            if url_origin(current) != req.origin:
                raise LookupError(f"the tab moved to {url_origin(current) or 'another page'}; nothing was typed")
            await browser_.fill_secret(req.tab_id, [(f["kind"], f["selector"], values[f["name"]]) for f in req.fields], req.submit)
            await asyncio.sleep(2.5)  # let the form submit and the next page load before telling the agent
            req.result_url = await browser_.page_url(req.tab_id)
            req.status = "filled"
        except (LookupError, TabGone, BrowserUnavailable, RuntimeError, asyncio.TimeoutError) as exc:
            req.status, req.error = "failed", str(exc) or type(exc).__name__
        finally:
            values = None  # noqa: F841 - drop the only reference to the values
            body = None  # noqa: F841
        req.done.set()
        await emit_secret(req)
        return req.json()

    @app.post("/api/secrets/{request_id}/take")
    async def take_secret(request_id: uuid.UUID, body: SecretTake, request: Request,
                          principal: Principal = Depends(require_token)) -> dict[str, Any]:
        """The filled values of a command request, once, for the `krewd` process that asked (it holds the claim).
        Only on this machine: never to a phone or browser, never over the network."""
        if principal.kind not in ("local", "setup") or krewd_tls(request):
            raise HTTPException(403, "only the krewd command on this machine takes a secret")
        req = secrets_.get(request_id)
        if req is None or req.command is None or req.sudo is not None or not req.claim \
                or not hmac.compare_digest(body.claim, req.claim):
            raise HTTPException(404, "no such request")
        values = req.take() if req.status == "filled" else None
        if values is None:
            raise HTTPException(409, f"nothing to take: the request is {req.status}" + (" and was taken already" if req.status == "filled" else ""))
        return {"values": values}

    @app.post("/api/secrets/{request_id}/output")
    async def sudo_output(request_id: uuid.UUID, body: SudoOutput, request: Request,
                          principal: Principal = Depends(require_token)) -> dict[str, Any]:
        """An approved admin command's output after byte `after`, waiting up to `wait` s for more or for its end.
        Only for the `krewd sudo` process on this machine that asked (it holds the claim)."""
        if principal.kind not in ("local", "setup") or krewd_tls(request):
            raise HTTPException(403, "only the krewd command on this machine reads an admin command's output")
        req = secrets_.get(request_id)
        if req is None or req.sudo is None or not hmac.compare_digest(body.claim, req.claim):
            raise HTTPException(404, "no such request")
        run = req.sudo
        if run.task is None:
            raise HTTPException(409, f"the command has not run: the request is {req.status}")
        if run.total <= body.after and not run.done.is_set() and body.wait:
            deadline = time.time() + body.wait
            while run.total <= body.after and not run.done.is_set() and time.time() < deadline:
                await asyncio.sleep(0.2)
        return run.read(body.after)

    # questions to the owner (`krewd ask`): the answer is normal text, back to the agent and kept in the chat

    async def emit_ask(ask: Ask) -> None:
        if ask.kind == "phone" and ask.status == "pending":
            ask.phones = phones_.available()
        await hub.emit(ask.session_id, "ask", ask.json())
        await hub.owner_question(ask.session_id)

    @app.post("/api/asks", dependencies=auth, status_code=201)
    async def new_ask(body: AskNew) -> dict[str, Any]:
        session_id = await asking_chat(body.session_id, body.agent_session)
        ask = asks_.add(Ask(id=uuid.uuid4(), session_id=session_id, question=body.question.strip(), kind=body.kind,
                            placeholder=body.placeholder.strip(), multiline=body.multiline, seconds=body.timeout))
        await emit_ask(ask)
        title = {"location": "{title} asks for your location", "phone": "{title} wants to use your phone"}.get(ask.kind, "{title} asks you")
        await hub._alert_chat(session_id, "ask", "action", title, ask.question, ref_id=str(ask.id))
        return ask.json()

    @app.get("/api/asks", dependencies=auth)
    async def pending_asks() -> list[dict[str, Any]]:
        for ask in asks_.expire():
            await emit_ask(ask)
        return [a.json() for a in asks_.pending()]

    @app.get("/api/asks/{ask_id}/wait", dependencies=auth)
    async def wait_ask(ask_id: uuid.UUID, timeout: float = Query(default=30, ge=0, le=60)) -> dict[str, Any]:
        ask = asks_.get(ask_id)
        if ask is None:
            raise HTTPException(404, "no such question")
        if ask.status == "pending":
            with suppress(asyncio.TimeoutError):
                await asyncio.wait_for(ask.done.wait(), min(timeout, max(0.0, ask.expires - time.time())))
            if ask.status == "pending" and ask.expires <= time.time():
                asks_.expire()
                await emit_ask(ask)
        return ask.json()

    @app.post("/api/asks/{ask_id}/answer")
    async def answer_ask(ask_id: uuid.UUID, body: AskAnswer, principal: Principal = Depends(require_token)) -> dict[str, Any]:
        """The owner's answer, from a paired phone or browser only: the token the agents use cannot answer."""
        if principal.kind != "device":
            raise HTTPException(403, "Answers come from a paired phone or browser")
        ask = asks_.get(ask_id)
        if ask is None or ask.status != "pending":
            raise HTTPException(409, f"that question is {ask.status if ask else 'gone'}")
        if ask.kind == "location":
            if body.location is None:
                raise HTTPException(422, "this question is answered with a location")
            ask.location = body.location.model_dump(exclude_none=True)
            ask.answer = location_text(ask.location)
        elif ask.kind == "phone":
            if body.phone is None:
                raise HTTPException(422, "this question is answered with the phone to use")
            title = (await hub.get_session(ask.session_id)).get("title") or ""
            # Allow on the answering phone itself works while its service is off: the phone turns it on now.
            waking = body.phone == principal.device_id
            device_name = None
            if waking and security.paired:
                device = next((d for d in await security.devices(None) if d["id"] == str(body.phone)), None)
                device_name = (device or {}).get("name")
            grant = await phones_.grant(ask.session_id, body.phone, ask.question, title, waking=waking, name=device_name)
            name = grant.phone_name
            ask.phone = str(body.phone)
            ask.answer = (f"Allowed: you may use the owner's phone ({name}) with `krewd phone` until you run "
                          f"`krewd phone stop`, the owner taps Stop, or 15 minutes pass without a command.")
        elif body.text is None or not body.text.strip():
            raise HTTPException(422, "expected {text}")
        else:
            ask.answer = body.text
        ask.status, ask.answered_at = "answered", time.time()
        ask.done.set()
        await emit_ask(ask)
        return ask.json()

    @app.post("/api/asks/{ask_id}/cancel", dependencies=auth)
    async def cancel_ask(ask_id: uuid.UUID) -> dict[str, Any]:
        ask = asks_.get(ask_id)
        if ask is None:
            raise HTTPException(404, "no such question")
        if ask.status == "pending":
            ask.status = "cancelled"
            ask.done.set()
            await emit_ask(ask)
        return ask.json()

    # phone control (`krewd phone`, phone.py): the agent uses the owner's phone through its accessibility service

    def this_machine(request: Request, principal: Principal) -> None:
        if principal.kind not in ("local", "setup") or krewd_tls(request):
            raise HTTPException(403, "only the krewd command on this machine drives a phone")

    phone_files = PhoneStorage(hub)

    async def storage_phone(principal: Principal = Depends(require_token)) -> uuid.UUID:
        if principal.kind == "device" and principal.device_id is not None:
            for device in await security.devices(None):
                if device["id"] == str(principal.device_id) and device.get("kind", "phone") == "phone":
                    return principal.device_id
        raise HTTPException(403, "only a paired Android phone can receive file commands")

    @app.post("/api/phone/storage/register")
    async def register_storage(enabled: bool, device: uuid.UUID = Depends(storage_phone)):
        phone_files.register(device, enabled)
        return {"ok": True}

    @app.post("/api/phone/storage/command")
    async def storage_command(body: StorageCommand, request: Request, principal: Principal = Depends(require_token)):
        this_machine(request, principal)
        return await phone_files.run(body, await asking_chat(body.session_id, body.agent_session))

    @app.post("/api/phone/storage/{job_id}/claim")
    async def claim_storage(job_id: uuid.UUID, device: uuid.UUID = Depends(storage_phone)):
        return phone_files.claim(device, job_id)

    @app.post("/api/phone/storage/{job_id}/result")
    async def finish_storage(job_id: uuid.UUID, body: StorageResult, device: uuid.UUID = Depends(storage_phone)):
        phone_files.complete(device, job_id, body.model_dump())
        return {"ok": True}

    @app.get("/api/phone", dependencies=auth)
    async def phone_state() -> dict[str, Any]:
        return phones_.state()

    @app.post("/api/phone/command")
    async def phone_command(body: PhoneCommand, request: Request, principal: Principal = Depends(require_token)) -> dict[str, Any]:
        """One command on the chat's granted phone, answered when the phone has done it (or failed)."""
        this_machine(request, principal)
        session_id = await asking_chat(body.session_id, body.agent_session)
        result = await phones_.command(session_id, body.op, body.args, body.timeout)
        if result.get("image"):
            result["path"] = str(hub.tool_images.root / result["image"])
        return result

    @app.post("/api/phone/release")
    async def phone_release(body: PhoneRelease, request: Request, principal: Principal = Depends(require_token)) -> dict[str, Any]:
        """Ends a chat's phone control: the agent (`krewd phone stop`) or the owner from the app."""
        if principal.kind == "device":
            if body.session_id is None:
                raise HTTPException(422, "name the chat")
            session_id = body.session_id
            why = "stopped by the owner"
        else:
            this_machine(request, principal)
            session_id = await asking_chat(body.session_id, body.agent_session)
            why = "the agent is done"
        grant = await phones_.release(session_id, why)
        return {"released": grant is not None, **phones_.state()}

    async def phone_expiry_loop() -> None:
        """Ends grants unused for 15 minutes, and those of chats that were deleted."""
        while True:
            await asyncio.sleep(30)
            try:
                await phones_.expire()
                for grant in list(phones_.grants.values()):
                    try:
                        await hub.get_session(grant.session_id)
                    except NotFound:
                        await phones_.release(grant.session_id, "the chat was deleted")
            except asyncio.CancelledError:
                raise
            except Exception:
                log.exception("phone grant check failed")

    @app.websocket("/api/phone/link")
    async def phone_link(ws: WebSocket) -> None:
        """A phone's link while its Krewd phone control service is on (see phone.py and docs/api.md, Phone control).

        First message `{"type": "hello", "token": <phone session>, "name": <model>}`; only a paired phone's session.
        The server sends `ready`, `grant`, `release` and `cmd` messages; the phone sends `result` (a command's
        answer), `stop` (the owner tapped Stop on the pill) and `ping` (answered with `pong`, the token checked again).
        """
        await ws.accept()
        host = ws.client.host if ws.client else None
        tls_ = bool(ws.scope.get("krewd_tls"))
        send_lock = asyncio.Lock()
        link: PhoneLink | None = None

        async def send(message: dict[str, Any]) -> None:
            async with send_lock:
                await asyncio.wait_for(ws.send_json(message), LIVE_SEND_SECONDS)

        try:
            hello = await asyncio.wait_for(ws.receive_json(), LIVE_HELLO_SECONDS)
            if not isinstance(hello, dict) or hello.get("type") != "hello":
                await ws.close(4400)
                return
            token = str(hello.get("token") or "")
            try:
                principal = security.authenticate(token, host, tls_)
            except SecurityError as exc:
                with suppress(Exception):
                    await send({"type": "error", "status": exc.status, "detail": str(exc)})
                    await ws.close(4401)
                return
            if principal.kind != "device" or principal.device_id is None:
                with suppress(Exception):
                    await send({"type": "error", "status": 403, "detail": "only a paired phone links for phone control"})
                    await ws.close(4403)
                return
            devices = {d["id"]: d for d in await security.devices(None)} if security.paired else {}
            device = devices.get(str(principal.device_id)) or {}
            if device.get("kind") not in (None, "phone"):
                await ws.close(4403)
                return
            name = str(device.get("name") or hello.get("name") or "Phone")[:80]
            link = PhoneLink(principal.device_id, name, send)
            held = phones_.holder(principal.device_id)
            await send({"type": "ready", "version": __version__, "name": name,
                        "grant": {**held.json(name), "title": held.title} if held else None})
            await phones_.connect(link)
            while True:
                message = await asyncio.wait_for(ws.receive_json(), PHONE_LINK_IDLE_SECONDS)
                if not isinstance(message, dict):
                    continue
                kind = message.get("type")
                if kind == "result":
                    phones_.answer(principal.device_id, message)
                elif kind == "stop":
                    grant = await phones_.stopped_on_phone(principal.device_id)
                    if grant is not None:
                        await hub.emit(grant.session_id, "phone_stop", {"by": "owner", "phone": name})
                elif kind == "ping":
                    try:
                        security.authenticate(token, host, tls_)
                    except SecurityError as exc:
                        with suppress(Exception):
                            await send({"type": "error", "status": exc.status, "detail": str(exc)})
                            await ws.close(4401)
                        return
                    await send({"type": "pong", "id": message.get("id")})
        except (WebSocketDisconnect, TimeoutError, ConnectionError):
            pass
        except ValueError:  # not JSON
            with suppress(Exception):
                await ws.close(4400)
        finally:
            if link is not None:
                await phones_.disconnect(link)
            with suppress(Exception):
                await ws.close()

    @app.get("/api/profiles", dependencies=auth)
    async def profiles() -> dict[str, Any]:
        return hub.profiles()

    @app.post("/api/profiles", dependencies=auth, status_code=201)
    async def new_profile(body: ProfileFields, request: Request) -> dict[str, Any]:
        await key_route(request, body)
        return await hub.save_profile(None, body.model_dump(exclude={"key"}), body.key)

    @app.patch("/api/profiles/{profile_id}", dependencies=auth)
    async def change_profile(profile_id: str, body: ProfileFields, request: Request) -> dict[str, Any]:
        await key_route(request, body)
        return await hub.save_profile(profile_id, body.model_dump(exclude={"key", "preset"}), body.key)

    @app.delete("/api/profiles/{profile_id}", dependencies=auth)
    async def remove_profile(profile_id: str) -> dict[str, Any]:
        await hub.delete_profile(profile_id)
        return {"ok": True}

    @app.get("/api/usage", dependencies=auth)
    async def usage(refresh: bool = False) -> dict[str, Any]:
        return await hub.usage(refresh)

    @app.get("/api/usage/{engine_id}/meter", dependencies=auth)
    async def plan_meter(engine_id: str) -> dict[str, Any]:
        return await hub.plan_meter(engine_id)

    @app.get("/api/agents", dependencies=auth)
    async def agents() -> dict[str, Any]:
        return hub.agents()

    @app.put("/api/agents/{engine_id}/profile", dependencies=auth)
    async def set_profile(engine_id: str, body: AgentProfile) -> dict[str, Any]:
        return await hub.set_profile(engine_id, body.profile)

    @app.put("/api/agents/{engine_id}/context-limit", dependencies=auth)
    async def set_context_limit(engine_id: str, body: ContextLimit) -> dict[str, Any]:
        return await hub.set_context_limit(engine_id, body.limit)

    @app.post("/api/agents/{engine_id}/login", dependencies=auth)
    async def start_login(engine_id: str) -> dict[str, Any]:
        return await hub.start_login(engine_id)

    @app.post("/api/agents/{engine_id}/login/code", dependencies=auth)
    async def login_code(engine_id: str, body: LoginCode) -> dict[str, Any]:
        return await hub.submit_login(engine_id, body.code)

    @app.delete("/api/agents/{engine_id}/login", dependencies=auth)
    async def cancel_login(engine_id: str) -> dict[str, Any]:
        await hub.cancel_login(engine_id)
        return {"ok": True}

    @app.post("/api/agents/{engine_id}/logout", dependencies=auth)
    async def logout(engine_id: str, account: str | None = Query(default=None, max_length=40)) -> dict[str, Any]:
        return await hub.logout(engine_id, account)

    @app.put("/api/agents/{engine_id}/account", dependencies=auth)
    async def set_account(engine_id: str, body: AgentAccount) -> dict[str, Any]:
        return await hub.set_account(engine_id, body.account)

    @app.delete("/api/agents/{engine_id}/accounts/{account_id}", dependencies=auth)
    async def remove_account(engine_id: str, account_id: str) -> dict[str, Any]:
        return await hub.remove_account(engine_id, account_id)

    @app.get("/api/sessions", dependencies=auth)
    async def sessions(archived: bool = False) -> list[dict[str, Any]]:
        return await hub.list_sessions(archived)

    @app.post("/api/sessions", dependencies=auth, status_code=201)
    async def new_session(body: NewSession) -> dict[str, Any]:
        return await hub.create_session(
            body.text, body.engine, body.mode, body.auto_approve, body.config, body.attachments,
            tabs=[t.model_dump() for t in body.tabs], client_id=body.client_id,
            chats=[{"id": str(c.id)} for c in body.chats], parent_id=body.parent_id, returns=body.returns,
            title=body.title,
        )

    # Before /api/sessions/{session_id}, which would take "old" for an id.
    @app.get("/api/sessions/old", dependencies=auth)
    async def old_chats(days: int = Query(ge=1, le=3650),
                        scope: Literal["recent", "older"] = "older") -> dict[str, Any]:
        """Preview: the unpinned, idle chats last active in the past `days` days (recent) or before (older)."""
        return await hub.old_chats(days, scope)

    @app.post("/api/sessions/old/delete", dependencies=auth)
    async def delete_old_chats(body: DeleteOldChats) -> dict[str, Any]:
        """Deletes the previewed chats (`ids`) that still match; pinned or working ones stay."""
        return await hub.delete_old_chats(body.days, body.scope, body.ids)

    @app.post("/api/sessions/archived/delete", dependencies=auth)
    async def delete_archived(body: DeleteChats) -> dict[str, Any]:
        """Deletes the listed chats that are still archived; working ones stay."""
        return await hub.delete_archived(body.ids)

    @app.get("/api/sessions/{session_id}", dependencies=auth)
    async def session(session_id: uuid.UUID) -> dict[str, Any]:
        return await hub.get_session(session_id)

    @app.patch("/api/sessions/{session_id}", dependencies=auth)
    async def change_session(session_id: uuid.UUID, body: SessionChanges) -> dict[str, Any]:
        changes = body.model_dump(exclude_unset=True)
        return await hub.update_session(session_id, {k: v for k, v in changes.items() if v is not None or k == "project_id"})

    @app.post("/api/sessions/{session_id}/read", dependencies=auth)
    async def read_session(session_id: uuid.UUID, body: ReadMark) -> dict[str, Any]:
        if body.unread:
            return await hub.mark_unread(session_id)
        return await hub.mark_read(session_id, body.seq)

    @app.delete("/api/sessions/{session_id}", dependencies=auth)
    async def delete_session(session_id: uuid.UUID) -> dict[str, Any]:
        await hub.delete_session(session_id)
        return {"ok": True}

    @app.post("/api/sessions/{session_id}/trim", dependencies=auth)
    async def trim_session(session_id: uuid.UUID) -> dict[str, Any]:
        return await hub.trim_session(session_id)

    @app.get("/api/storage/outputs", dependencies=auth)
    async def generated_outputs(days: int = Query(ge=1, le=3650)) -> dict[str, Any]:
        return await outputs.report(hub, days)

    @app.post("/api/storage/outputs/delete", dependencies=auth)
    async def delete_outputs(body: DeleteOutputs) -> dict[str, Any]:
        if any(len(k) != 64 for k in body.keys):
            raise HTTPException(422, "Invalid file selection")
        return await outputs.report(hub, body.days, set(body.keys))

    @app.get("/api/storage", dependencies=auth)
    async def storage() -> dict[str, Any]:
        return await hub.storage_report()

    @app.post("/api/storage/clean", dependencies=auth)
    async def storage_clean() -> dict[str, Any]:
        return await hub.clean_storage()

    @app.post("/api/sessions/{session_id}/messages", dependencies=auth, status_code=202)
    async def message(session_id: uuid.UUID, body: Message) -> dict[str, Any]:
        await hub.get_session(session_id)
        message = await hub.send(
            session_id, body.text, body.attachments, tabs=[t.model_dump() for t in body.tabs],
            delivery=body.delivery, client_id=body.client_id, chats=[{"id": str(c.id)} for c in body.chats],
            notes=[n.model_dump() for n in body.notes], meta={"voice": True} if body.voice else None, when=body.when,
        )
        return {"ok": True, "message": message}

    @app.post("/api/sessions/{session_id}/messages/{message_id}/withdraw", dependencies=auth)
    async def withdraw_message(session_id: uuid.UUID, message_id: uuid.UUID) -> dict[str, Any]:
        """Take back a queued message of the owner's before it runs (409 once it has been sent or stopped)."""
        return await hub.withdraw(session_id, message_id)

    @app.post("/api/sessions/{session_id}/messages/{message_id}/hold", dependencies=auth)
    async def hold_message(session_id: uuid.UUID, message_id: uuid.UUID) -> dict[str, Any]:
        """The owner edits a queued message: it is kept from the agent until saved or released (409 once sent)."""
        return await hub.hold(session_id, message_id)

    @app.put("/api/sessions/{session_id}/messages/{message_id}", dependencies=auth)
    async def edit_message(session_id: uuid.UUID, message_id: uuid.UUID, body: MessageEdit) -> dict[str, Any]:
        """Save an edited message; it waits again in its place."""
        return await hub.edit_message(
            session_id, message_id, body.text, body.attachments, tabs=[t.model_dump() for t in body.tabs],
            chats=[{"id": str(c.id)} for c in body.chats], notes=[n.model_dump() for n in body.notes],
            delivery=body.delivery, client_id=body.client_id,
        )

    @app.post("/api/sessions/{session_id}/messages/{message_id}/release", dependencies=auth)
    async def release_message(session_id: uuid.UUID, message_id: uuid.UUID, body: MessageRelease | None = None) -> dict[str, Any]:
        """Cancel an edit: the message goes on waiting as it was."""
        return await hub.release(session_id, message_id, body.delivery if body else None)

    @app.post("/api/sessions/{session_id}/messages/{message_id}/restore", dependencies=auth)
    async def restore_message(session_id: uuid.UUID, message_id: uuid.UUID) -> dict[str, Any]:
        """Undo a withdraw: the message waits again in its place."""
        return await hub.restore(session_id, message_id)

    # voice input (voice.py): the phone sends 16 kHz mono 16-bit PCM about every 250 ms, numbered per voice session

    async def _pcm(request: Request, limit: int) -> bytes:
        size = int(request.headers.get("content-length") or 0)
        if size > limit:
            raise VoiceError("audio too long", 413)
        out = bytearray()
        async for chunk in request.stream():
            out += chunk
            if len(out) > limit:
                raise VoiceError("audio too long", 413)
        if len(out) % 2:
            raise VoiceError("audio must be 16-bit PCM", 422)
        return bytes(out)

    @app.get("/api/voice", dependencies=auth)
    async def voice_status() -> dict[str, Any]:
        return hub.voice.status()

    @app.post("/api/voice/voiceprint", dependencies=auth)
    async def voice_enroll(request: Request) -> dict[str, Any]:
        return await hub.voice.enroll(await _pcm(request, ENROLL_MAX_BYTES))

    @app.delete("/api/voice/voiceprint", dependencies=auth)
    async def voice_forget() -> dict[str, Any]:
        hub.voice.forget_voiceprint()
        return {"enrolled": False}

    @app.post("/api/sessions/{session_id}/voice", dependencies=auth)
    async def voice_start(session_id: uuid.UUID, body: VoiceStart) -> dict[str, Any]:
        return await hub.voice.start_session(session_id, body.voice_id)

    @app.post("/api/sessions/{session_id}/voice/{voice_id}/live", dependencies=auth)
    async def voice_live(session_id: uuid.UUID, voice_id: str, request: Request, seq: int = Query(ge=0),
                         after: int = Query(default=0, ge=0), flush: bool = False, end: bool = False) -> dict[str, Any]:
        """The next audio (about 250 ms, may be empty) in, the words heard so far out, by segment."""
        return await hub.voice.live(session_id, voice_id, seq, await _pcm(request, LIVE_MAX_BYTES), after, flush, end)

    @app.delete("/api/sessions/{session_id}/voice/{voice_id}", dependencies=auth)
    async def voice_stop(session_id: uuid.UUID, voice_id: str) -> dict[str, Any]:
        hub.voice.stop(session_id, voice_id)
        return {"active": False}

    @app.get("/api/sessions/{session_id}/files", dependencies=auth)
    async def session_files(session_id: uuid.UUID) -> dict[str, Any]:
        """Every file the chat handed back or made in the shared folders (chat_files.py)."""
        return await hub.session_files(session_id)

    @app.get("/api/sessions/{session_id}/links", dependencies=auth)
    async def links(session_id: uuid.UUID) -> dict[str, Any]:
        """The chat's parent, its side sessions and sub-agents, and the chats it waits on for a reply."""
        return await hub.links(session_id)

    # Proposals: a side session, sub-agent or message to another chat an agent drafted; only the owner sends one.

    @app.get("/api/proposals", dependencies=auth)
    async def proposals(status: str | None = "pending", session_id: uuid.UUID | None = None) -> list[dict[str, Any]]:
        return await hub.list_proposals(status or None, session_id)

    @app.post("/api/proposals", dependencies=auth, status_code=201)
    async def new_proposal(body: NewProposal) -> dict[str, Any]:
        return await hub.propose(body.session_id, body.kind, body.text, body.title, body.engine, body.returns,
                                 body.target_id)

    @app.post("/api/proposals/{proposal_id}/send", dependencies=auth)
    async def send_proposal(request: Request, proposal_id: uuid.UUID, body: ProposalSend) -> dict[str, Any]:
        # The agents use the machine's own token; a proposal only starts when the owner sends it from the phone.
        if request.state.principal.kind == "local":
            raise HTTPException(403, "only the owner sends a proposal, from the Krewd app")
        return await hub.send_proposal(
            proposal_id, body.text, body.title, body.engine, body.mode, body.config, body.returns,
            [{"id": str(c.id)} for c in body.chats],
        )

    @app.post("/api/proposals/{proposal_id}/dismiss", dependencies=auth)
    async def dismiss_proposal(proposal_id: uuid.UUID) -> dict[str, Any]:
        return await hub.dismiss_proposal(proposal_id)

    @app.post("/api/sessions/{session_id}/cancel", dependencies=auth)
    async def cancel(session_id: uuid.UUID) -> dict[str, Any]:
        await hub.cancel(session_id)
        return {"ok": True}

    @app.post("/api/sessions/{session_id}/engine", dependencies=auth, status_code=202)
    async def switch_engine(session_id: uuid.UUID, body: EngineSwitch) -> dict[str, Any]:
        """Move the chat to another agent after the running turn; the current one writes a handover first."""
        return {"ok": True, "message": await hub.switch_engine(session_id, body.engine, body.config, body.mode)}

    @app.get("/api/sessions/{session_id}/transcript", dependencies=auth)
    async def transcript(session_id: uuid.UUID, after: int = 0, last: int | None = Query(default=None, ge=1, le=2000)) -> list[dict[str, Any]]:
        """The chat as messages (owner, agents, switches), without tool calls: for agents catching up."""
        return await hub.transcript(session_id, after, last)

    @app.post("/api/sessions/{session_id}/compact", dependencies=auth, status_code=202)
    async def compact(session_id: uuid.UUID) -> dict[str, Any]:
        """Compact the agent's context after the running turn (the agent's own /compact, or a handover)."""
        return {"ok": True, "message": await hub.compact(session_id)}

    # Routines: instructions that run on a schedule, every run in the routine's own chat.

    @app.get("/api/routines", dependencies=auth)
    async def routines() -> list[dict[str, Any]]:
        return await hub.list_routines()

    @app.post("/api/routines", dependencies=auth, status_code=201)
    async def new_routine(body: NewRoutine) -> dict[str, Any]:
        return await hub.create_routine(
            body.title, body.instructions, body.schedule, body.timezone, body.engine, body.mode, body.config,
            bool(body.auto_approve), body.enabled is not False, created_by=body.by, note=body.note,
            triggers=[t.model_dump() for t in body.triggers] if body.triggers else None, notes=body.notes or "",
        )

    @app.post("/api/routines/preview", dependencies=auth)
    async def preview_schedule(body: SchedulePreview) -> dict[str, Any]:
        return hub.preview_schedule(body.schedule, body.timezone)

    @app.get("/api/routines/{routine_id}", dependencies=auth)
    async def routine(routine_id: uuid.UUID) -> dict[str, Any]:
        return await hub.get_routine(routine_id)

    @app.patch("/api/routines/{routine_id}", dependencies=auth)
    async def change_routine(routine_id: uuid.UUID, body: RoutineFields, request: Request) -> dict[str, Any]:
        changes = body.model_dump(exclude_none=True, exclude={"note", "by"})
        if "alarm_on_fail" in changes and request.state.principal.kind == "local" and security.paired:
            # Alarms stay rare: only the owner, from a paired phone, decides which routine may ring one.
            raise HTTPException(403, "only the owner can turn the alarm on or off, from the app")
        return await hub.update_routine(routine_id, changes, changed_by=body.by, note=body.note)

    @app.put("/api/routines/{routine_id}/notes", dependencies=auth)
    async def routine_notes(routine_id: uuid.UUID, body: NotesChange) -> dict[str, Any]:
        if body.append and body.replace is not None:
            raise HTTPException(422, "append or replace, not both")
        return await hub.set_routine_notes(routine_id, body.notes, body.append, body.replace, changed_by=body.by)

    @app.get("/api/routines/{routine_id}/notes/history", dependencies=auth)
    async def routine_notes_history(routine_id: uuid.UUID) -> list[dict[str, Any]]:
        return await hub.routine_notes_history(routine_id)

    @app.post("/api/routines/{routine_id}/notes/restore", dependencies=auth)
    async def routine_notes_restore(routine_id: uuid.UUID, body: NotesRestore) -> dict[str, Any]:
        return await hub.restore_routine_notes(routine_id, body.id, changed_by=body.by)

    @app.post("/api/routines/{routine_id}/later", dependencies=auth, status_code=201)
    async def routine_later(routine_id: uuid.UUID, body: FollowUp) -> dict[str, Any]:
        """During a run: try this trigger again later, as its next attempt (refused past the trigger's limit)."""
        return await hub.follow_up(routine_id, body.minutes, body.at, body.reason)

    @app.post("/api/routines/{routine_id}/result", dependencies=auth)
    async def routine_result(routine_id: uuid.UUID, body: RunResult) -> dict[str, Any]:
        """During a run: it did not do the job (failed) or needs the owner's answer (waiting). Its chat is kept."""
        return await hub.run_result(routine_id, body.result, body.reason)

    @app.post("/api/routines/{routine_id}/skip", dependencies=auth)
    async def routine_skip(routine_id: uuid.UUID, body: SkipRuns) -> dict[str, Any]:
        """Skip the next `runs` firings of a trigger (every trigger when none is named; 0 clears), or with `today`
        every firing left today. Skipped firings are recorded as skipped runs."""
        return await hub.skip_runs(routine_id, body.trigger, body.runs, body.today)

    @app.delete("/api/routines/{routine_id}/later/{trigger_id}", dependencies=auth)
    async def routine_cancel_later(routine_id: uuid.UUID, trigger_id: uuid.UUID) -> dict[str, Any]:
        await hub.cancel_follow_up(routine_id, trigger_id)
        return {"ok": True}

    @app.delete("/api/routines/{routine_id}", dependencies=auth)
    async def delete_routine(routine_id: uuid.UUID) -> dict[str, Any]:
        await hub.delete_routine(routine_id)
        return {"ok": True}

    @app.post("/api/routines/{routine_id}/run", dependencies=auth, status_code=202)
    async def run_routine(routine_id: uuid.UUID, body: RunRequest | None = None) -> dict[str, Any]:
        return await hub.run_routine(routine_id, body.trigger if body else None)

    @app.get("/api/routines/{routine_id}/runs", dependencies=auth)
    async def routine_runs(routine_id: uuid.UUID, limit: int = Query(default=50, le=500)) -> list[dict[str, Any]]:
        return await hub.routine_runs(routine_id, limit)

    # Reminders: a text and a time, fired once; Krewd notifies at once and an agent makes it useful (reminders.py).

    @app.get("/api/reminders", dependencies=auth)
    async def reminders() -> list[dict[str, Any]]:
        return await hub.list_reminders()

    @app.get("/api/reminders/template", dependencies=auth)
    async def reminder_template() -> dict[str, Any]:
        return hub.reminder_template()

    @app.post("/api/reminders", dependencies=auth, status_code=201)
    async def new_reminder(body: NewReminder) -> dict[str, Any]:
        source = body.session_id
        if source is not None:
            await hub.get_session(source)
        elif body.agent_session:
            source = await hub.session_of_agent(body.agent_session)
        if source is None and body.by == "agent":
            running = [rt.id for rt in hub.runtimes.values() if rt.running]
            source = running[0] if len(running) == 1 else None
        return await hub.create_reminder(
            body.text, body.due_at, True if body.agent is None else body.agent, body.instructions, body.chats,
            body.engine, body.timezone, source, body.by,
        )

    @app.post("/api/reminders/clear", dependencies=auth)
    async def clear_reminders() -> dict[str, Any]:
        return {"deleted": await hub.clear_fired_reminders()}

    @app.get("/api/reminders/{reminder_id}", dependencies=auth)
    async def reminder(reminder_id: uuid.UUID) -> dict[str, Any]:
        return await hub.get_reminder(reminder_id)

    @app.patch("/api/reminders/{reminder_id}", dependencies=auth)
    async def change_reminder(reminder_id: uuid.UUID, body: ReminderFields) -> dict[str, Any]:
        return await hub.update_reminder(reminder_id, body.model_dump(exclude_unset=True))

    @app.delete("/api/reminders/{reminder_id}", dependencies=auth)
    async def delete_reminder(reminder_id: uuid.UUID) -> dict[str, Any]:
        await hub.delete_reminder(reminder_id)
        return {"ok": True}

    @app.post("/api/reminders/{reminder_id}/run", dependencies=auth, status_code=202)
    async def run_reminder(reminder_id: uuid.UUID) -> dict[str, Any]:
        return await hub.run_reminder_agent(reminder_id)

    @app.get("/api/routines/{routine_id}/versions", dependencies=auth)
    async def routine_versions(routine_id: uuid.UUID) -> list[dict[str, Any]]:
        return await hub.routine_versions(routine_id)

    @app.get("/api/sessions/{session_id}/events", dependencies=auth)
    async def session_events(
        session_id: uuid.UUID, after: int = 0, limit: int = Query(default=5000, le=20000)
    ) -> dict[str, Any]:
        await hub.get_session(session_id)
        events = await hub.events(after, session_id, limit)
        return {"events": events, "last_seq": events[-1]["seq"] if events else after}

    @app.get("/api/events", dependencies=auth)
    async def events(after: int = 0, wait: float = Query(default=25, ge=0, le=LONG_POLL_MAX_SECONDS)) -> dict[str, Any]:
        found = await hub.wait_events(after, wait)
        return {"events": found, "last_seq": found[-1]["seq"] if found else max(after, 0)}

    @app.get("/api/snapshot", dependencies=auth)
    async def snapshot() -> dict[str, Any]:
        """Everything a client loads when it connects, in one call. `last_seq` is read first, so the events after it
        (on /api/live or /api/events) cover anything that changed while the lists were read."""
        last = hub.last_seq
        (sessions_, approvals_, proposals_, routines_, reminders_, needs_, prefs_, board_, projects_, waits_) = await asyncio.gather(
            hub.list_sessions(False), hub.approvals("pending"), hub.list_proposals("pending", None), hub.list_routines(),
            hub.list_reminders(), hub.alerts.needs(False, 100), hub.pool.fetch("select key, value from app_prefs"),
            hub.board_view(), hub.list_projects(), hub.list_waits(),
        )
        for req in secrets_.expire():
            await emit_secret(req)
        for ask in asks_.expire():
            await emit_ask(ask)
        return {
            "version": __version__, "last_seq": last, "engines": hub.engines(), "workdir": str(hub.settings.workdir),
            "sessions": sessions_, "approvals": approvals_, "proposals": proposals_, "routines": routines_,
            "reminders": reminders_, "needs": needs_, "prefs": {r["key"]: r["value"] for r in prefs_},
            "secrets": [r.json() for r in secrets_.pending()], "asks": [a.json() for a in asks_.pending()],
            "board": board_, "projects": projects_, "waits": waits_,
        }

    # projects (projects.py): of the chats on Home and of the board's cards

    @app.get("/api/projects", dependencies=auth)
    async def projects() -> list[dict[str, str]]:
        return await hub.list_projects()

    @app.patch("/api/projects/{project_id}", dependencies=auth)
    async def project_rename(project_id: uuid.UUID, body: ProjectName) -> dict[str, str]:
        return await hub.rename_project(project_id, body.name)

    @app.delete("/api/projects/{project_id}", dependencies=auth)
    async def project_delete(project_id: uuid.UUID, unused: bool = False) -> dict[str, bool]:
        """`unused`: only when no chat or card is in it."""
        return {"deleted": await hub.delete_project(project_id, unused)}

    @app.post("/api/projects/{project_id}/restore", dependencies=auth)
    async def project_restore(project_id: uuid.UUID) -> dict[str, str]:
        return await hub.restore_project(project_id)

    # the task board (board.py)

    @app.get("/api/board", dependencies=auth)
    async def board() -> dict[str, Any]:
        return await hub.board_view()

    @app.get("/api/board/resources", dependencies=auth)
    async def board_resources() -> dict[str, Any]:
        """RAM and GPU memory in use now; the apps ask every 15 s while the board is on screen."""
        return await hub.board_resources()

    @app.post("/api/board/cards", dependencies=auth, status_code=201)
    async def board_add(body: CardNew) -> dict[str, Any]:
        return await hub.board_add(body.text, title=body.title, project=body.project, urgent=body.urgent, assign=body.assign,
                                   attachments=body.attachments, client_id=body.client_id)

    @app.get("/api/board/cards/{card_id}", dependencies=auth)
    async def board_card(card_id: uuid.UUID) -> dict[str, Any]:
        return await hub.board_get(card_id)

    @app.patch("/api/board/cards/{card_id}", dependencies=auth)
    async def board_edit(card_id: uuid.UUID, body: CardEdit) -> dict[str, Any]:
        changes = body.model_dump(exclude_unset=True)
        return await hub.board_edit(card_id, {k: v for k, v in changes.items() if v is not None or k == "project"})

    @app.delete("/api/board/cards/{card_id}", dependencies=auth, status_code=204)
    async def board_delete(card_id: uuid.UUID) -> None:
        await hub.board_delete(card_id)

    @app.post("/api/board/cards/{card_id}/move", dependencies=auth)
    async def board_move(card_id: uuid.UUID, body: CardMove) -> dict[str, Any]:
        return await hub.board_move(card_id, body.stage, body.before, body.placed)

    @app.post("/api/board/cards/{card_id}/start", dependencies=auth)
    async def board_start(card_id: uuid.UUID, body: CardStart) -> dict[str, Any]:
        """Start a card; when it does not fit, `started` is false and `check` says why (docs/api.md)."""
        return await hub.board_start(card_id, body.how)

    @app.post("/api/board/cards/{card_id}/pause", dependencies=auth)
    async def board_pause(card_id: uuid.UUID) -> dict[str, Any]:
        return await hub.board_pause(card_id)

    @app.post("/api/board/cards/{card_id}/approve", dependencies=auth)
    async def board_approve(card_id: uuid.UUID) -> dict[str, Any]:
        return await hub.board_approve(card_id)

    @app.post("/api/board/cards/{card_id}/reply", dependencies=auth)
    async def board_reply(card_id: uuid.UUID, body: CardText) -> dict[str, Any]:
        return await hub.board_reply(card_id, body.text)

    @app.get("/api/board/cards/{card_id}/stops", dependencies=auth)
    async def board_stops(card_id: uuid.UUID, ask: bool = False) -> dict[str, Any]:
        """What could stop so that this card fits; `ask=true` when the owner opens the list (it wakes the manager)."""
        return await hub.board_stops(card_id, ask)

    @app.post("/api/board/cards/{card_id}/stop-for", dependencies=auth)
    async def board_stop_for(card_id: uuid.UUID, body: StopFor) -> dict[str, Any]:
        """Stop a task the owner picked, clean up after it, and start this card if it fits (takes up to half a minute)."""
        return await hub.board_stop_for(card_id, body.session_id)

    @app.post("/api/board/sweep", dependencies=auth, status_code=202)
    async def board_sweep() -> dict[str, Any]:
        return await hub.board_sweep()

    @app.patch("/api/board/settings", dependencies=auth)
    async def board_settings(body: BoardSettings) -> dict[str, Any]:
        changes = body.model_dump(exclude_unset=True)
        return await hub.board_settings({k: v for k, v in changes.items() if v is not None or k == "context_limit"})

    @app.put("/api/board/engine", dependencies=auth)
    async def board_engine(body: BoardEngine) -> dict[str, Any]:
        return await hub.board_engine(body.engine, body.running)

    @app.post("/api/board/manager/compact", dependencies=auth, status_code=202)
    async def board_compact() -> dict[str, Any]:
        await hub.board_compact()
        return {"ok": True}

    @app.post("/api/board/manager/fresh", dependencies=auth)
    async def board_fresh() -> dict[str, Any]:
        await hub.board_fresh()
        return {"ok": True}

    @app.post("/api/board/says/{action}", dependencies=auth)
    async def board_says(
        action: Literal["show", "add", "plan", "order", "next", "say", "suggest-stop", "answer", "done", "needs", "wait",
                        "progress"], body: BoardSays,
    ) -> dict[str, Any]:
        """What an agent tells the board (`krewd board`, `krewd card`); which chat it is decides what it may."""
        session_id = body.session_id or (await hub.session_of_agent(body.agent_session) if body.agent_session else None)
        return await hub.board_agent(session_id, action, body.model_dump())

    @app.get("/api/waits", dependencies=auth)
    async def waits() -> list[dict[str, Any]]:
        return await hub.list_waits()

    @app.post("/api/waits", dependencies=auth, status_code=201)
    async def new_wait(body: NewWait) -> dict[str, Any]:
        chat = body.session_id or (await hub.session_of_agent(body.agent_session) if body.agent_session else None)
        if chat is None:
            raise HTTPException(422, "name the chat (--chat-id)")
        return await hub.add_wait(chat, body.what, pids=body.pids, tmux=body.tmux, file=body.file, at=body.at,
                                  expect_at=body.expect_at, until=body.until)

    @app.delete("/api/waits/{wait_id}", dependencies=auth)
    async def cancel_wait(wait_id: uuid.UUID) -> dict[str, Any]:
        return await hub.cancel_wait(wait_id)

    @app.post("/api/waits/{wait_id}/wake", dependencies=auth)
    async def wake_wait(wait_id: uuid.UUID) -> dict[str, Any]:
        return await hub.wake_now(wait_id)

    @app.post("/api/waits/{wait_id}/reset", dependencies=auth)
    async def wake_at_reset(wait_id: uuid.UUID) -> dict[str, Any]:
        return await hub.schedule_recovery(wait_id)

    @app.websocket("/api/live")
    async def live(ws: WebSocket) -> None:
        """The live connection: one WebSocket that carries every new event, instead of a long poll per event.

        The client's first message is `{"type": "hello", "token": <bearer>, "after": <seq>}` (a browser cannot set
        headers on a WebSocket). Then the server sends `{"type": "events", "events": [...], "last_seq": n}` whenever
        there are new events, and answers each `{"type": "ping", "id": x}` with `{"type": "pong", "id": x}`. Each ping
        checks the token again, so a session that ran out or a removed device ends with an `error` message and close
        code 4401. `{"type": "restarting"}` comes just before the server stops. No protocol-level pings: the client
        decides how often to check (rarely in the background).
        """
        await ws.accept()
        host = ws.client.host if ws.client else None
        tls_ = bool(ws.scope.get("krewd_tls"))
        send_lock = asyncio.Lock()

        async def send(message: dict[str, Any]) -> None:
            async with send_lock:
                await asyncio.wait_for(ws.send_json(message), LIVE_SEND_SECONDS)

        async def refuse(exc: SecurityError) -> None:
            with suppress(Exception):
                await send({"type": "error", "status": exc.status, "detail": str(exc)})
                await ws.close(4000 + exc.status if exc.status < 1000 else 4401)

        try:
            hello = await asyncio.wait_for(ws.receive_json(), LIVE_HELLO_SECONDS)
            if not isinstance(hello, dict) or hello.get("type") != "hello":
                await ws.close(4400)
                return
            token = str(hello.get("token") or "")
            try:
                security.authenticate(token, host, tls_)
            except SecurityError as exc:
                await refuse(exc)
                return
            try:
                after = max(int(hello.get("after") or 0), 0)
            except (TypeError, ValueError):
                after = 0
            await send({"type": "ready", "last_seq": hub.last_seq, "version": __version__})
            hub.live_apps.add(send)
            if hub.restarting:  # it came in the seconds before the end
                await send({"type": "restarting"})

            async def pump() -> None:
                nonlocal after
                while True:
                    found = await hub.wait_events(after, LIVE_WAIT_SECONDS)
                    if found:
                        after = found[-1]["seq"]
                        await send({"type": "events", "events": found, "last_seq": after})

            async def listen() -> None:
                while True:
                    message = await asyncio.wait_for(ws.receive_json(), LIVE_IDLE_SECONDS)
                    if isinstance(message, dict) and message.get("type") == "ping":
                        try:
                            security.authenticate(token, host, tls_)
                        except SecurityError as exc:
                            await refuse(exc)
                            return
                        await send({"type": "pong", "id": message.get("id"), "last_seq": hub.last_seq})

            tasks = [asyncio.create_task(pump()), asyncio.create_task(listen())]
            try:
                done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            finally:
                for task in tasks:
                    task.cancel()
                await asyncio.gather(*tasks, return_exceptions=True)
            for task in done:
                exc = task.exception()
                if exc and not isinstance(exc, (WebSocketDisconnect, TimeoutError, ConnectionError)):
                    log.warning("live connection from %s ended: %r", host, exc)
        except (WebSocketDisconnect, TimeoutError, ConnectionError):
            pass
        except ValueError:  # not JSON
            with suppress(Exception):
                await ws.close(4400)
        finally:
            hub.live_apps.discard(send)
            with suppress(Exception):
                await ws.close()

    @app.post("/api/client-log", dependencies=auth)
    async def client_log(body: ClientLog, request: Request) -> dict[str, Any]:
        """A client's connection log (temporary, for debugging reconnects): appended to client-connection.log in the
        state folder, which is cut in half when it grows past CLIENT_LOG_MAX_BYTES."""
        path = hub.settings.state_dir / "client-connection.log"
        principal = getattr(request.state, "principal", None)
        who = f"{body.client}/{getattr(principal, 'device_id', None) or getattr(principal, 'kind', '?')}"
        lines = "".join(json.dumps({"from": who, **e}, default=str)[:2000] + "\n" for e in body.entries)

        def write() -> None:
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("a", encoding="utf-8") as f:
                f.write(lines)
            if path.stat().st_size > CLIENT_LOG_MAX_BYTES:
                data = path.read_bytes()
                cut = data.find(b"\n", len(data) // 2) + 1
                path.write_bytes(data[cut:])

        await asyncio.to_thread(write)
        return {"ok": True, "written": len(body.entries)}

    @app.post("/api/uploads", dependencies=auth, status_code=201)
    async def upload(request: Request, name: str = Query(min_length=1, max_length=255)) -> dict[str, Any]:
        """Raw file body (any type), streamed to disk. Send the returned id with a message to attach it."""
        mime = (request.headers.get("content-type") or "").split(";")[0].strip() or None
        return await hub.attachments.receive(name, mime, request.stream())

    @app.get("/api/files", dependencies=auth)
    async def shared_file(path: str = Query(min_length=1, max_length=4096)) -> FileResponse:
        """A file an agent handed back: only regular files inside the shared folders (KREWD_SHARE_DIRS)."""
        real = shared_files.resolve(path, hub.settings.shared)
        if real is None:
            raise HTTPException(404, "no such shared file")
        info = shared_files.describe(real)
        return FileResponse(real, media_type=info["mime"], filename=info["name"])

    @app.get("/api/files/thumb", dependencies=auth)
    async def shared_thumb(path: str = Query(min_length=1, max_length=4096), w: int = Query(default=480, ge=1, le=4096)) -> Response:
        """A small WebP picture of a file in the shared folders (file_previews.py). The apps add the file's `version`, so it is kept for good."""
        real = shared_files.resolve(path, hub.settings.shared)
        small = await hub.thumbs.get(real, w) if real is not None else None
        if small is None:
            raise HTTPException(404, "no such picture")
        return Response(small, media_type="image/webp",
                        headers={"Cache-Control": "private, max-age=31536000, immutable", "X-Content-Type-Options": "nosniff"})

    @app.get("/api/files/about", dependencies=auth)
    async def shared_about(path: str = Query(min_length=1, max_length=4096)) -> dict[str, Any]:
        """What a file's preview says: its version, and by kind its shape, length, pages, first words, an app's name."""
        real = shared_files.resolve(path, hub.settings.shared)
        if real is None:
            raise HTTPException(404, "no such shared file")
        return await hub.file_about(real)

    @app.post("/api/files/play", dependencies=auth)
    async def play_file(body: PlayAsk, request: Request, response: Response) -> dict[str, str]:
        """An address a browser's own player can use for a video or a sound (file_previews.py, Plays)."""
        real = shared_files.resolve(body.path, hub.settings.shared)
        if real is None or not playable(shared_files.describe(real)["mime"]):
            raise HTTPException(404, "no such video or sound")
        name, key = hub.plays.start(real)
        response.set_cookie(PLAY_COOKIE, key, max_age=PLAY_SECONDS, path=f"/api/files/play/{name}", httponly=True, samesite="strict",
                            secure=request.url.scheme == "https")
        return {"url": f"/api/files/play/{name}"}

    @app.get("/api/files/play/{name}")
    async def played_file(name: str, request: Request) -> FileResponse:
        """The file, in the pieces the player asks for. Its cookie is the key, not the token."""
        path = hub.plays.get(name, request.cookies.get(PLAY_COOKIE, ""))
        real = shared_files.resolve(str(path), hub.settings.shared) if path is not None else None
        if real is None:
            raise HTTPException(404, "no such video or sound")
        return FileResponse(real, media_type=shared_files.describe(real)["mime"], headers={
            "Cache-Control": "private, no-cache", "X-Content-Type-Options": "nosniff", "Cross-Origin-Resource-Policy": "same-origin"})

    downloads = Downloads()

    def download_target(api_path: str) -> tuple[Any, str, str]:
        """The file behind one of the app's file URLs: (path, name, mime); 404 when it is not one or not there."""
        url = urllib.parse.urlsplit(api_path)
        if url.scheme or url.netloc:
            raise HTTPException(404, "no such file")
        if url.path == "/api/files":
            wanted = urllib.parse.parse_qs(url.query).get("path", [""])[0]
            real = shared_files.resolve(wanted, hub.settings.shared) if wanted else None
            if real is not None:
                info = shared_files.describe(real)
                return real, info["name"], info["mime"]
        elif url.path.startswith("/api/attachments/"):
            found = hub.attachments.path(urllib.parse.unquote(url.path.removeprefix("/api/attachments/")))
            if found is not None:
                return found, found.name, mimetypes.guess_type(found.name)[0] or "application/octet-stream"
        elif url.path.startswith("/api/tool-images/"):
            name = urllib.parse.unquote(url.path.removeprefix("/api/tool-images/"))
            found = hub.tool_images.path(name)
            if found is not None:
                return found, found.name, hub.tool_images.mime(name)
        raise HTTPException(404, "no such file")

    @app.post("/api/downloads", dependencies=auth)
    async def download_ticket(body: DownloadAsk) -> dict[str, Any]:
        """A one-time ticket for the browser's download manager (downloads.py): post it to /api/downloads/fetch."""
        real, name, mime = download_target(body.path)
        try:
            return {"ticket": downloads.issue(real, clean_name(body.name) or name, mime)}
        except TooMany as e:
            raise HTTPException(429, str(e)) from None

    @app.post("/api/downloads/fetch")
    async def download_fetch(request: Request) -> Response:
        """The file for a ticket, as a download (a form post from the web app; the ticket is the only credential).
        A used, unknown or expired ticket answers 204, so the page the form was posted from stays as it is."""
        if int(request.headers.get("content-length") or 0) > 1024:
            return Response(status_code=204)
        form = urllib.parse.parse_qs((await request.body())[:1024].decode("ascii", "ignore"))
        ticket = downloads.redeem(form.get("ticket", [""])[0])
        if ticket is None:
            return Response(status_code=204)
        return FileResponse(ticket.path, media_type=ticket.mime, filename=ticket.name, content_disposition_type="attachment",
                            headers={"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"})

    @app.get("/api/attachments/{name}", dependencies=auth)
    async def attachment(name: str) -> FileResponse:
        """A file the owner sent with a message (the file name of its `path`), so the app can show it again."""
        path = hub.attachments.path(name)
        if path is None:
            raise HTTPException(404, "no such attachment")
        mime = mimetypes.guess_type(path.name)[0] or "application/octet-stream"
        return FileResponse(path, media_type=mime, headers={"Cache-Control": "private, max-age=31536000, immutable"})

    @app.get("/api/tool-images/{name}", dependencies=auth)
    async def tool_image(name: str) -> FileResponse:
        """An image from a tool result (a screenshot the agent read), saved by Krewd when it arrived."""
        path = hub.tool_images.path(name)
        if path is None:
            raise HTTPException(404, "no such image")
        return FileResponse(path, media_type=hub.tool_images.mime(name), headers={"Cache-Control": "private, max-age=31536000, immutable"})

    # push, alerts and Needs you (alerts.py, push.py)

    @app.post("/api/push/register", dependencies=auth)
    async def push_register(body: PushToken, request: Request) -> dict[str, Any]:
        """The phone's FCM token; the phone sends it after each start and whenever FCM gives it a new one."""
        await hub.alerts.register(body.token, request.state.principal.device_id, body.app_version)
        return await hub.alerts.status()

    @app.post("/api/push/unregister", dependencies=auth)
    async def push_unregister(body: PushToken) -> dict[str, Any]:
        await hub.alerts.unregister(body.token)
        return {"ok": True}

    @app.get("/api/push", dependencies=auth)
    async def push_status() -> dict[str, Any]:
        return await hub.alerts.status()

    @app.get("/api/alerts", dependencies=auth)
    async def recent_alerts(limit: int = Query(default=50, ge=1, le=200)) -> list[dict[str, Any]]:
        return await hub.alerts.recent(limit)

    @app.get("/api/alerts/{alert_id}", dependencies=auth)
    async def alert(alert_id: uuid.UUID) -> dict[str, Any]:
        """What a push was about: the phone fetches it when the push wakes it."""
        found = await hub.alerts.get(alert_id)
        if found is None:
            raise HTTPException(404, "no such alert")
        return found

    @app.post("/api/alerts/{alert_id}/ack", dependencies=auth)
    async def ack_alert(alert_id: uuid.UUID) -> dict[str, Any]:
        await hub.alerts.ack(alert_id)
        return {"ok": True}

    @app.post("/api/alerts/test", dependencies=auth, status_code=201)
    async def test_alert(body: TestAlert, request: Request) -> dict[str, Any]:
        """The owner's test of a level, end to end through FCM. A Critical test only from a paired phone, so no agent
        can ring an alarm."""
        if body.level == "critical" and request.state.principal.kind == "local" and security.paired:
            raise HTTPException(403, "a Critical test alarm only from the app (Settings > Alerts)")
        names = {"action": "Action", "urgent": "Urgent", "critical": "Critical"}
        return await hub.alerts.notify("test", body.level, f"Test: {names[body.level]} alert",
                                       "Krewd test alert. Tap to open." if body.level != "critical"
                                       else "Krewd test alarm. Tap Got it to stop it.")

    @app.get("/api/needs", dependencies=auth)
    async def needs(closed: bool = False, limit: int = Query(default=100, ge=1, le=500)) -> list[dict[str, Any]]:
        return await hub.alerts.needs(closed, limit)

    @app.post("/api/needs", dependencies=auth)
    async def add_need(body: NewNeed) -> dict[str, Any]:
        session_id = body.session_id
        if session_id is None:
            running = [rt.id for rt in hub.runtimes.values() if rt.running]
            session_id = running[0] if len(running) == 1 else None
        elif await hub.pool.fetchval("select 1 from sessions where id = $1", session_id) is None:
            raise HTTPException(404, "no such chat")
        routine_id = await hub.pool.fetchval(
            "select routine_id from routine_runs where session_id = $1 order by created_at desc limit 1",
            session_id) if session_id else None
        return await hub.alerts.add_need(
            key=body.key, title=body.title, source=body.source, link=body.link, due_at=body.due_at,
            level=body.level, session_id=session_id, routine_id=routine_id, again=body.again,
        )

    @app.get("/api/needs/{need_id}", dependencies=auth)
    async def need(need_id: uuid.UUID) -> dict[str, Any]:
        found = await hub.alerts.need(need_id)
        if found is None:
            raise HTTPException(404, "no such item")
        return found

    @app.post("/api/needs/{need_id}", dependencies=auth)
    async def change_need(need_id: uuid.UUID, body: NeedAction) -> dict[str, Any]:
        found = await hub.alerts.set_need(need_id, body.action, body.until)
        if found is None:
            raise HTTPException(404, "no such open item")
        return found

    @app.post("/api/needs/key/{key}", dependencies=auth)
    async def change_need_by_key(key: str, body: NeedAction) -> dict[str, Any]:
        found = await hub.alerts.set_need(None, body.action, body.until, key=key)
        if found is None:
            raise HTTPException(404, "no item with that key")
        return found

    @app.get("/api/approvals", dependencies=auth)
    async def approvals(status: str | None = "pending") -> list[dict[str, Any]]:
        return await hub.approvals(status or None)

    @app.post("/api/approvals/{approval_id}", dependencies=auth)
    async def decide(approval_id: uuid.UUID, body: Decision) -> dict[str, Any]:
        return await hub.decide(approval_id, body.option_id)

    # The agents' browser: watch a tab live and take over (logins, codes) without the chat seeing it.

    @app.post("/api/admin/restart", dependencies=auth, status_code=202)
    async def restart() -> dict[str, Any]:
        """Emergency: stop the agents and exit; systemd brings the server back in about 10 to 15 seconds."""
        hub.restart()
        return {"ok": True}

    @app.get("/api/browser/tabs", dependencies=auth)
    async def browser_tabs() -> dict[str, Any]:
        try:
            tabs = await fleet.tabs()
        except BrowserUnavailable as exc:
            return {"available": False, "reason": str(exc), "tabs": []}
        for tab in tabs:
            owner = hub.tab_owner.get(tab["id"])
            tab["session_id"] = str(owner) if owner else None
            tab["agent_active"] = hub.tab_busy(tab["id"]) is not None
        return {"available": True, "tabs": tabs}

    @app.post("/api/browser/claim", dependencies=auth)
    async def browser_claim(body: TabClaim) -> dict[str, Any]:
        """Lock a tab for the chat of the agent session that is about to use it; 409 if another chat's turn holds it."""
        try:
            tab = next((t for t in await fleet.tabs() if t["id"] == body.tab_id), None)
        except BrowserUnavailable:
            tab = None
        try:
            claimed = await hub.claim_tab(body.agent_session, body.tab_id, tab)
        except TabTaken as exc:
            raise HTTPException(409, str(exc)) from None
        # The tab keeps its view; the agent switches it with `krewd browser view` when it needs the other one.
        return claimed

    def not_while_agent(tab_id: str) -> None:
        """The owner watches, and does not steer, a tab an agent is using (view only); Stop ends the turn."""
        if hub.tab_busy(tab_id):
            raise HTTPException(409, "An agent is using this tab: view only until its turn ends")

    @app.post("/api/browser/tabs", dependencies=auth, status_code=201)
    async def browser_new_tab(body: NewTab) -> dict[str, Any]:
        if body.browser and body.browser != MAIN:
            watch_browser(valid_name(body.browser))
        return await fleet.new_tab(body.url, body.browser)

    @app.delete("/api/browser/tabs/{tab_id}", dependencies=auth)
    async def browser_close_tab(tab_id: str) -> dict[str, Any]:
        not_while_agent(tab_id)
        await (await fleet.browser_of(tab_id)).close_tab(tab_id)
        return {"ok": True}

    @app.post("/api/browser/tabs/close-unused", dependencies=auth)
    async def browser_close_unused(body: CloseUnusedTabs) -> dict[str, Any]:
        """Closes every tab of every running browser that no agent's turn holds right now, except `keep`.
        A browser that would be left without a tab gets a blank one first, so its window stays open."""
        try:
            tabs = await fleet.tabs()
        except BrowserUnavailable as exc:
            raise HTTPException(503, str(exc)) from None
        keep = set(body.keep)
        groups: dict[str, list[dict[str, Any]]] = {}
        for tab in tabs:
            groups.setdefault(tab.get("browser") or MAIN, []).append(tab)
        closed: list[str] = []
        held = 0
        for name, group in groups.items():
            unused = [t for t in group if t["id"] not in keep and not hub.tab_busy(t["id"])]
            held += sum(1 for t in group if hub.tab_busy(t["id"]))
            if not unused:
                continue
            if len(unused) == len(group):
                await fleet.new_tab(None, name)
            browser = fleet.get(name)
            for tab in unused:
                if hub.tab_busy(tab["id"]):  # an agent claimed it meanwhile
                    held += 1
                    continue
                try:
                    await browser.close_tab(tab["id"])
                except TabGone:
                    continue
                closed.append(tab["id"])
        return {"closed": closed, "count": len(closed), "held": held}

    @app.post("/api/browser/tabs/{tab_id}/view", dependencies=auth)
    async def browser_view(tab_id: str, body: TabView) -> dict[str, Any]:
        if body.mode == "vertical" and not body.by_agent:
            not_while_agent(tab_id)
        try:
            await (await fleet.browser_of(tab_id)).set_view(tab_id, body.mode, body.width, body.height, body.scale)
        except ValueError as exc:
            raise HTTPException(status_code=422, detail=str(exc)) from None
        return {"ok": True}

    @app.get("/api/browser/tabs/{tab_id}/stream", dependencies=auth)
    async def browser_stream(tab_id: str, quality: Literal["standard", "high"] = "standard",
                             width: int = Query(0, ge=0, le=16384), height: int = Query(0, ge=0, le=16384),
                             ) -> StreamingResponse:
        """The tab as a multipart JPEG stream. The tab's socket (below) is the better way: it adapts to the link."""
        if tab_id not in {t["id"] for t in await fleet.tabs()}:
            raise TabGone(tab_id)
        frames = (await fleet.browser_of(tab_id)).stream(tab_id, Viewer(quality, width, height))

        async def body():
            try:
                async for frame in frames:
                    head = (
                        f"--frame\r\nContent-Type: image/jpeg\r\nContent-Length: {len(frame.jpeg)}\r\n"
                        f"X-Viewport: {frame.width:.0f}x{frame.height:.0f}\r\n"
                        f"X-View: {'vertical' if frame.emulated else 'horizontal'}\r\n"
                        f"X-Scroll: {frame.scroll_y:.0f}/{frame.content_height:.0f}\r\n\r\n"
                    )
                    yield head.encode() + frame.jpeg + b"\r\n"
            finally:
                await frames.aclose()

        return StreamingResponse(
            body(), media_type="multipart/x-mixed-replace; boundary=frame", headers={"Cache-Control": "no-store"}
        )

    @app.websocket("/api/browser/tabs/{tab_id}/live")
    async def browser_live(ws: WebSocket, tab_id: str) -> None:
        """A tab on one socket: its picture down, input up (docs/api.md, "A tab's socket").

        The client's first message is `{"type": "hello", "token", "quality", "width", "height", "sharp"}`. Frames
        are binary messages (a 2-byte header length, the header as JSON, the JPEG); the client confirms each with
        `{"type": "ack", "n"}`, which is what lets the server send no more than the link carries. Input is
        `{"type": "input", "event": {...}, "id"?}`, the event as for POST .../input, done in order without a
        request each; one with an `id` is answered by `{"type": "result", "id", ...}`.
        """
        await ws.accept()
        host = ws.client.host if ws.client else None
        tls_ = bool(ws.scope.get("krewd_tls"))
        send_lock = asyncio.Lock()

        async def send(message: dict[str, Any]) -> None:
            async with send_lock:
                await asyncio.wait_for(ws.send_json(message), LIVE_SEND_SECONDS)

        async def refuse(status: int, detail: str) -> None:
            with suppress(Exception):
                await send({"type": "error", "status": status, "detail": detail})
                await ws.close(4000 + status)

        try:
            hello = await asyncio.wait_for(ws.receive_json(), LIVE_HELLO_SECONDS)
            if not isinstance(hello, dict) or hello.get("type") != "hello":
                await ws.close(4400)
                return
            token = str(hello.get("token") or "")
            try:
                security.authenticate(token, host, tls_)
                if tab_id not in {t["id"] for t in await fleet.tabs()}:
                    raise TabGone(tab_id)
                browser = await fleet.browser_of(tab_id)
            except SecurityError as exc:
                await refuse(exc.status, str(exc))
                return
            except TabGone:
                await refuse(404, "that tab is closed")
                return
            except BrowserUnavailable as exc:
                await refuse(503, str(exc))
                return

            def size(message: dict[str, Any]) -> tuple[int, int]:
                try:
                    return int(message.get("width") or 0), int(message.get("height") or 0)
                except (TypeError, ValueError):
                    return 0, 0

            viewer = Viewer(str(hello.get("quality") or "standard"), *size(hello), sharp=bool(hello.get("sharp")),
                            acks=True)
            inputs: asyncio.Queue[tuple[Any, dict[str, Any]]] = asyncio.Queue()
            await send({"type": "ready", "version": __version__})

            async def pump() -> None:
                frames = browser.stream(tab_id, viewer)
                try:
                    async for frame in frames:
                        if frame is KEEPALIVE:
                            security.authenticate(token, host, tls_)  # a session that ran out ends the stream
                            await send({"type": "keepalive"})
                            continue
                        head = json.dumps({
                            "n": frame.number, "w": round(frame.width), "h": round(frame.height),
                            "view": "vertical" if frame.emulated else "horizontal", "sy": round(frame.scroll_y),
                            "ch": round(frame.content_height), "sharp": frame.sharp, "mime": frame.mime,
                        }, separators=(",", ":")).encode()
                        async with send_lock:
                            await asyncio.wait_for(
                                ws.send_bytes(len(head).to_bytes(2, "big") + head + frame.jpeg), LIVE_SEND_SECONDS)
                finally:
                    await frames.aclose()

            async def listen() -> None:
                while True:
                    message = await asyncio.wait_for(ws.receive_json(), TAB_LIVE_IDLE_SECONDS)
                    kind = message.get("type") if isinstance(message, dict) else None
                    if kind == "ack":
                        with suppress(TypeError, ValueError):
                            viewer.acked(int(message.get("n")), time.monotonic())
                    elif kind == "input":
                        security.authenticate(token, host, tls_)
                        reply = message.get("id")
                        try:
                            event = BrowserInput.model_validate(message.get("event")).model_dump(exclude_none=True)
                        except ValidationError:
                            if reply is not None:
                                await send({"type": "result", "id": reply, "ok": False, "status": 422,
                                            "detail": "not an input event"})
                            continue
                        if inputs.qsize() >= TAB_INPUT_QUEUE:
                            await refuse(429, "too much input waiting")
                            return
                        inputs.put_nowait((reply, event))
                    elif kind == "size":
                        quality = message.get("quality")
                        changed = viewer.resize(*size(message))
                        if quality in ("standard", "high") and quality != viewer.quality:
                            viewer.quality, changed = quality, True
                        if isinstance(message.get("sharp"), bool) and message["sharp"] != viewer.sharp:
                            viewer.sharp, changed = message["sharp"], True
                        if changed:
                            await browser.retune(tab_id)
                    # "alive" (the answer to a keepalive) and anything unknown only show the client is there.

            async def act() -> None:
                while True:
                    batch = [await inputs.get()]
                    while not inputs.empty():
                        batch.append(inputs.get_nowait())
                    for reply, event in merge_inputs(batch):
                        answer: dict[str, Any]
                        try:
                            not_while_agent(tab_id)
                            answer = {"ok": True, **await browser.input(tab_id, event)}
                        except HTTPException as exc:
                            answer = {"ok": False, "status": exc.status_code, "detail": str(exc.detail)}
                        except ValueError as exc:
                            answer = {"ok": False, "status": 422, "detail": str(exc)}
                        except (RuntimeError, TimeoutError):  # Brave refused the event or did not answer
                            answer = {"ok": False, "status": 502, "detail": "the browser did not take that"}
                        if reply is not None:
                            await send({"type": "result", "id": reply, **answer})

            tasks = [asyncio.create_task(pump()), asyncio.create_task(listen()), asyncio.create_task(act())]
            try:
                done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            finally:
                for task in tasks:
                    task.cancel()
                await asyncio.gather(*tasks, return_exceptions=True)
            for task in done:
                exc = task.exception()
                if isinstance(exc, SecurityError):
                    await refuse(exc.status, str(exc))
                elif isinstance(exc, TabGone) or (exc is None and task is tasks[0]):  # the stream ended with its tab
                    await refuse(404, "that tab is closed")
                elif isinstance(exc, BrowserUnavailable):
                    await refuse(503, str(exc))
                elif isinstance(exc, (ValueError, KeyError)):  # not JSON, or not a text message
                    with suppress(Exception):
                        await ws.close(4400)
                elif exc and not isinstance(exc, (WebSocketDisconnect, TimeoutError, ConnectionError)):
                    log.warning("tab socket from %s ended: %r", host, exc)
        except (WebSocketDisconnect, TimeoutError, ConnectionError):
            pass
        except ValueError:  # not JSON
            with suppress(Exception):
                await ws.close(4400)
        finally:
            with suppress(Exception):
                await ws.close()

    @app.get("/api/browser/tabs/{tab_id}/snapshot", dependencies=auth)
    async def browser_snapshot(tab_id: str, width: int = Query(360, ge=80, le=1280)) -> Response:
        """A small still of a tab (JPEG) for the phone's working-task cards."""
        try:
            jpeg = await (await fleet.browser_of(tab_id)).snapshot(tab_id, width)
        except (RuntimeError, TimeoutError) as exc:
            raise HTTPException(503, f"no snapshot: {exc}") from exc
        return Response(content=jpeg, media_type="image/jpeg", headers={"Cache-Control": "no-store"})

    @app.post("/api/browser/tabs/{tab_id}/input", dependencies=auth)
    async def browser_input(tab_id: str, body: BrowserInput) -> dict[str, Any]:
        not_while_agent(tab_id)
        try:
            result = await (await fleet.browser_of(tab_id)).input(tab_id, body.model_dump(exclude_none=True))
        except ValueError as exc:
            raise HTTPException(status_code=422, detail=str(exc)) from None
        return {"ok": True, **result}

    # people's own browsers (browsers.py): a chat picks one with `krewd browser use NAME`

    async def chat_of(agent_session: str | None, session_id: uuid.UUID | None) -> uuid.UUID:
        if session_id is not None:
            return session_id
        found = await hub.session_of_agent(agent_session) if agent_session else None
        if found is None:
            raise HTTPException(404, "not an agent session of a Krewd chat (give --chat-id)")
        return found

    @app.get("/api/browsers", dependencies=auth)
    async def browsers_list() -> dict[str, Any]:
        fleet.load()
        return {"browsers": await fleet.describe(), "idle_minutes": fleet.idle_seconds / 60}

    @app.post("/api/browsers", dependencies=auth, status_code=201)
    async def browsers_add(body: BrowserAdd) -> dict[str, Any]:
        info = await asyncio.to_thread(fleet.add, body.name)
        watch_browser(info["name"])
        return info

    @app.post("/api/browsers/{name}/start", dependencies=auth)
    async def browsers_start(name: str) -> dict[str, Any]:
        name = valid_name(name)
        try:
            info = await fleet.ensure(name)
        except BrowserError as exc:
            raise HTTPException(503, str(exc)) from None
        watch_browser(info["name"])
        return {**info, "running": True}

    @app.post("/api/browsers/{name}/stop", dependencies=auth)
    async def browsers_stop(name: str) -> dict[str, Any]:
        name = valid_name(name)
        busy = [t for t, n in fleet.where.items() if n == name and hub.tab_busy(t)]
        if busy:
            raise HTTPException(409, f"a chat's turn is using a tab of {name}; stop it after that turn")
        await fleet.stop(name)
        return {**fleet.info(name), "running": False}

    @app.post("/api/browser/use", dependencies=auth)
    async def browser_use(body: BrowserUse) -> dict[str, Any]:
        name = valid_name(body.browser)
        fleet.load()
        if not fleet.known(name):
            raise HTTPException(404, f"no browser named {name!r}: add it first (krewd browser add {name})")
        session_id = await chat_of(body.agent_session, body.session_id)
        await hub.set_chat_browser(session_id, None if name == MAIN else name)
        return {"session_id": str(session_id), **fleet.info(name)}

    @app.get("/api/browser/session", dependencies=auth)
    async def browser_session(agent_session: str = Query(min_length=1, max_length=200)) -> dict[str, Any]:
        """For the browser-harness hook, before each call: the browser this agent's chat uses, started if needed."""
        session_id = await hub.session_of_agent(agent_session)
        name = (await hub.chat_browser(session_id) if session_id else None) or MAIN
        if not fleet.known(name):
            fleet.load()
        try:
            info = await fleet.ensure(name)
        except BrowserError as exc:
            raise HTTPException(503, str(exc)) from None
        watch_browser(info["name"])
        return {"session_id": str(session_id) if session_id else None, **info}

    # where the agents' Brave says it is: changed only when the owner applies a location (see locations.py)

    def location_errors(exc: Exception) -> HTTPException:
        if isinstance(exc, LookupError):
            return HTTPException(404, str(exc))
        return HTTPException(422, str(exc))

    @app.get("/api/browser/location", dependencies=auth)
    async def browser_location() -> dict[str, Any]:
        return await locations.state()

    @app.post("/api/browser/location", dependencies=auth)
    async def browser_location_apply(body: LocationApply) -> dict[str, Any]:
        try:
            return await locations.apply(body.lat, body.lon, body.accuracy, body.name, body.source)
        except LocationInvalid as exc:
            raise location_errors(exc) from None

    @app.post("/api/browser/location/reapply", dependencies=auth)
    async def browser_location_reapply() -> dict[str, Any]:
        await locations.push()
        return await locations.state()

    @app.post("/api/browser/location/favorites", dependencies=auth, status_code=201)
    async def browser_location_favorite(body: LocationFavorite) -> dict[str, Any]:
        try:
            return await locations.add_favorite(body.name, body.lat, body.lon, body.accuracy)
        except LocationInvalid as exc:
            raise location_errors(exc) from None

    @app.patch("/api/browser/location/favorites/{location_id}", dependencies=auth)
    async def browser_location_rename(location_id: uuid.UUID, body: LocationName) -> dict[str, Any]:
        try:
            return await locations.rename_favorite(location_id, body.name)
        except (LocationInvalid, LookupError) as exc:
            raise location_errors(exc) from None

    @app.delete("/api/browser/location/{location_id}", dependencies=auth)
    async def browser_location_delete(location_id: uuid.UUID) -> dict[str, Any]:
        try:
            return await locations.delete(location_id)
        except (LocationInvalid, LookupError) as exc:
            raise location_errors(exc) from None

    # The web app (web/, built to web/dist): public files with no secrets in them; everything it shows comes from the
    # API above with a browser session. Registered last, so every API route and /.well-known win.
    web_root = hub.settings.web_dir.resolve()

    @app.get("/preview-frame", include_in_schema=False)
    async def preview_frame() -> HTMLResponse:
        """Where the web app runs a previewed page's scripts (PREVIEW_HEADERS): one fixed page, the same for everyone."""
        return HTMLResponse(PREVIEW_FRAME, headers=PREVIEW_HEADERS)

    @app.get("/{path:path}", include_in_schema=False)
    async def web_app(path: str, request: Request) -> FileResponse:
        if path == "api" or path.startswith(("api/", ".well-known/")):
            raise HTTPException(404, "Not Found")
        index = web_root / "index.html"
        if not index.is_file():
            raise HTTPException(404, "The web app is not built here: ./master.sh web")
        if path:
            target = (web_root / path).resolve()
            if target.is_file() and target.is_relative_to(web_root) and target != index:
                cache = "public, max-age=31536000, immutable" if path.startswith("assets/") else "no-cache"
                headers = {**WEB_HEADERS, "Cache-Control": cache}
                # The build leaves a .gz beside each large text file (web/vite.config.ts): a phone's first load is a third.
                packed = target.with_name(target.name + ".gz")
                if packed.is_file():
                    headers["Vary"] = "Accept-Encoding"
                    if "gzip" in request.headers.get("accept-encoding", ""):
                        return FileResponse(packed, media_type=mimetypes.guess_type(target.name)[0] or "application/octet-stream",
                                            headers={**headers, "Content-Encoding": "gzip"})
                return FileResponse(target, headers=headers)
            if "." in path.rsplit("/", 1)[-1]:
                raise HTTPException(404, "Not Found")  # a missing file, not one of the app's own pages
        return FileResponse(index, media_type="text/html", headers={**WEB_HEADERS, "Cache-Control": "no-cache"})

    return app


# The web app's pages: only its own scripts run (no inline or third-party script, no eval), nothing can frame it, and
# it talks only to this server. Inline styles stay allowed for the code colours and the diagrams' own SVG styles.
WEB_HEADERS = {
    "Content-Security-Policy": (
        "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' blob: data:; "
        "font-src 'self'; connect-src 'self'; media-src 'self' blob:; worker-src 'self' blob:; frame-src 'self' blob:; "
        "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"
    ),
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "no-referrer",
    "X-Frame-Options": "DENY",
    "Cross-Origin-Opener-Policy": "same-origin",
    "Permissions-Policy": "camera=(self), geolocation=(self), microphone=(self), payment=(), usb=()",  # geolocation: `krewd location`
}

# The empty page a previewed HTML file's scripts run in, once the owner pressed Run scripts (web/src/ui/Preview.tsx). An
# agent wrote that file, maybe from what it read on the web, so its scripts are never trusted: `sandbox` without
# allow-same-origin gives the page an origin of its own (no Krewd page, storage, token or key in reach), no window or
# tab to open and no way to move the page around it; the policy lets it load nothing from anywhere, and the web app's
# own `frame-src` keeps it from going to another site. allow-forms only lets a page's submit handlers run: form-action
# stops the sending. The app hands the file over with postMessage, so its content is never at an address of its own.
PREVIEW_HEADERS = {
    "Content-Security-Policy": (
        "sandbox allow-scripts allow-forms; default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval' blob: data:; "
        "style-src 'unsafe-inline' blob: data:; img-src blob: data:; font-src blob: data:; media-src blob: data:; "
        "worker-src blob: data:; connect-src blob: data:; form-action 'none'; base-uri 'none'; frame-ancestors 'self'"
    ),
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "no-referrer",
    "X-DNS-Prefetch-Control": "off",
    "Permissions-Policy": "camera=(), geolocation=(), microphone=(), payment=(), usb=()",
    "Cache-Control": "no-cache",
}
# WebRTC goes past a Content-Security-Policy, so it is taken away before the page's own scripts start. A frame the page
# makes itself still has it, and Safari opens an empty connection for a preconnect link (browsers have no rule against
# either): such a page could send out what is in its own file, never anything of Krewd's.
PREVIEW_FRAME = """<!doctype html><meta charset="utf-8"><title>Preview</title><script>
addEventListener('message', function take(e) {
  if (parent === window || e.source !== parent || typeof e.data !== 'string') return
  removeEventListener('message', take)
  for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection']) delete window[name]
  document.open()
  document.write(e.data)
  document.close()
})
</script>
"""
