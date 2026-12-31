"""The core: sessions, durable events, turns and approvals, on top of any ACP agent.

Each session belongs to one engine (an ACP agent command). One agent process per engine serves
all of its sessions. Turns run in a per-session worker, independent of any connected client;
everything a client needs is written to the events table first and then announced to waiters.
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import signal
import time
import uuid
from dataclasses import dataclass, field, replace
from datetime import UTC, datetime, timedelta
from functools import partial
from pathlib import Path
from typing import Any, Callable

import asyncpg

from . import context, db
from . import diffs as file_diffs
from . import files as shared_files
from . import harness
from .browser import blank_url
from . import routines as rtn
from .alerts import Alerts, run_level
from .acp import AcpError, AcpProcess, MethodNotFound
from .tool_images import ToolImages, is_empty, named_in, split as split_images
from . import refs
from .attachments import Attachments, UnknownUpload, prompt_blocks
from . import storage as store
from .codex_accounts import MAIN, AccountError, CodexAccounts
from .config import Engine, Profile, Settings
from .logins import LoginError, Logins
from .outcomes import classify
from .plan_meter import claude_windows, meter_windows
from .plan_usage import MIN_GAP_S, PlanUsage
from .profiles import (PRESETS, Gateways, ProfileError, check_gateway, set_key, slug, valid_url,
                       write_claude_settings, write_profiles)
from .routines import Invalid
from .reminders import RemindersMixin
from .dispatch import DispatchMixin
from .recovery import RecoveryMixin
from .board import BoardMixin, CardChat, krewd_command, with_cards
from .projects import ProjectsMixin
from .chat_files import ChatFiles
from .outputs import root_for
from .voice import RULES as VOICE_RULES, Voice
from .waits import WaitsMixin

log = logging.getLogger("krewd.hub")

TEXT_FLUSH_SECONDS = 0.3
CLIP = 4000
OUTPUT_HEAD, OUTPUT_TAIL = 1000, 3000  # what is kept of a tool's output: its start and, mostly, its end
OUTPUT_FLUSH_SECONDS = 2.0  # how often a running command's output reaches the chat
DONE_TOOL = ("completed", "failed")
TITLE_MAX = 80
PREVIEW_MAX = 280
# A Krewd chat id in a reply: a full UUID, bare or in a krewd://chat/ link.
CHAT_ID_RE = re.compile(r"(?<![0-9a-fA-F-])([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})(?![0-9a-fA-F-])")
SCHEDULER_TICK = 15  # seconds between looks for due routines
PROBE_RETRY = 60.0  # seconds before probing an engine again after a failed probe
RUN_SUMMARY_MAX = 2000
# Before the server stops, how long an open app may take to be told.
SAY_RESTARTING_SECONDS = 1.0
BROWSER_VIEW_IDLE = 60.0  # seconds of agent work without the browser that fold a chat's picture-in-picture
BROWSER_VIEW_TICK = 5.0  # seconds between looks at that clock
ACTIVE_TOOL = (None, "pending", "in_progress")
AGENT_TURN_QUIET = 20.0  # seconds without output (and no tool running) that end a turn the agent started itself
AGENT_TURN_CONTENT = ("agent_message_chunk", "agent_thought_chunk", "tool_call", "tool_call_update", "plan")
RESULT_MAX = 20000  # characters of a reply sent back to the chat that asked for it
MAX_HOPS = 4  # replies sent back in a chain (a sub-agent of a sub-agent...) before the next one stops owing one
NO_RETURN = ("compact", "switch", "routine", "reminder", "manager", "board")  # Krewd's own turns: their replies never go back to another chat
NOTES_MAX = 8000
MANAGER_SLOT = "#manager"  # added to the engine's id: the board manager's own agent process
NOTES_HISTORY_KEEP = 50  # earlier texts of a routine's notes kept for undo
TRIGGER_NAME = re.compile(r"^[a-z0-9][a-z0-9 _-]{0,39}$")
HANDOVER_PROMPT = (
    "Krewd is compacting this chat: the owner asked to start a fresh agent session that keeps only what "
    "matters. Write a handover for that next session, and nothing else: the goal, the decisions and facts "
    "established so far (with exact names, paths, ids and numbers), the owner's preferences and rules from "
    "this chat, what was done and its result, and what is still open or next. Be complete but brief; use "
    "short Markdown sections. Do not run tools for this."
)

class TabTaken(Exception):
    """Another chat's running turn holds the tab."""

    def __init__(self, session_id: uuid.UUID, title: str):
        super().__init__(f"this tab is in use by the chat \"{title}\" until its turn ends; open your own with new_tab()")
        self.session_id = session_id
        self.title = title


class NotFound(Exception):
    pass


class Conflict(Exception):
    pass


class _Cancelled(Exception):
    """Stop arrived while the turn was still opening the agent session."""


@dataclass
class Runtime:
    id: uuid.UUID
    engine: str
    agent_session: str | None
    generation: int = 0
    wake: asyncio.Event = field(default_factory=asyncio.Event)
    running: bool = False
    cancel_requested: bool = False  # Stop came before the agent session was ready
    browser_tab: dict[str, Any] | None = None
    turn_tabs: set[str] = field(default_factory=set)  # tabs the running turn already announced (`browser` event)
    # The picture-in-picture the apps show over the chat (`browser_view`), see _use_view. Memory only.
    view: dict[str, Any] | None = None  # {tab, url, title, key}
    view_used: bool = False  # the running turn has used the browser: the view is live
    view_idle: float = 0.0  # seconds of agent work without the browser since it last used it
    view_tools: set[str] = field(default_factory=set)  # tool calls running when it last used the browser
    turn_key: str | None = None  # made when the running turn first uses the browser; the owner's close lasts for it
    waiting: bool = False  # the running turn waits for the owner's OK
    manager: bool = False  # the board manager's chat (board.py)
    own_process: bool = False  # ... which runs in an agent process of its own, for its own context limit
    card: CardChat | None = None  # the board card this chat works on
    worker: asyncio.Task | None = None
    text: dict[str, Any] | None = None
    flush_task: asyncio.Task | None = None
    tools: dict[str, dict[str, Any]] = field(default_factory=dict)
    tool_clock: dict[str, float] = field(default_factory=dict)  # when each tool call of the turn was first seen
    tool_output: dict[str, "_OutputTail"] = field(default_factory=dict)  # output that arrives in pieces
    run_counter: int = 0
    last_role: str | None = None
    assistant_run: str | None = None
    assistant_text: str = ""  # the turn's last message
    earlier_texts: list[str] = field(default_factory=list)  # and those before it, for the files they name
    usage: dict[str, Any] | None = None
    last_error: str | None = None  # the running turn's error, for its alert
    turn_messages: list[uuid.UUID] = field(default_factory=list)  # messages the running turn started with or took in
    # A turn the agent started by itself, without a prompt from Krewd (Claude Code wakes up when a background
    # command it started ends): Krewd still shows it as running, with Stop and the tab lock, until it goes quiet.
    # A wake steered into an agent-initiated turn belongs to that turn until settlement.
    delivery_lock: asyncio.Lock = field(default_factory=asyncio.Lock)
    finish_lock: asyncio.Lock = field(default_factory=asyncio.Lock)
    agent_turn: bool = False
    agent_turn_tools: set[str] = field(default_factory=set)
    agent_turn_watch: asyncio.Task | None = None

    @property
    def slot(self) -> str:
        """The key of its agent process: one per engine, plus the manager's own where it needs one."""
        return self.engine + MANAGER_SLOT if self.own_process else self.engine

    def forget_tools(self) -> None:
        self.tools.clear()
        self.tool_clock.clear()
        self.tool_output.clear()


def _mtime(path: Any) -> float:
    try:
        return path.stat().st_mtime
    except OSError:
        return float("inf")


def _clip(value: Any, limit: int = CLIP) -> str:
    text = value if isinstance(value, str) else json.dumps(value, ensure_ascii=False)
    return text if len(text) <= limit else text[:limit] + f"\n... ({len(text) - limit} more characters)"


def _command_of(tool_input: Any) -> Any:
    """The command in a tool call's input, as the hub keeps it (JSON text)."""
    try:
        value = json.loads(tool_input) if isinstance(tool_input, str) else tool_input
    except ValueError:
        return None
    return value.get("command") if isinstance(value, dict) else None


def _clip_ends(text: str, head: int = OUTPUT_HEAD, tail: int = OUTPUT_TAIL) -> str:
    """A tool's output with its middle left out: the start says what ran, the end holds the result or the error."""
    if len(text) <= head + tail:
        return text
    return f"{text[:head]}\n... ({len(text) - head - tail} characters skipped) ...\n{text[-tail:]}"


class _OutputTail:
    """Output an agent sends in pieces while a command runs (`_meta.terminal_output_delta`): the first
    [OUTPUT_HEAD] characters and the last [OUTPUT_TAIL], however much comes."""

    def __init__(self) -> None:
        self.head = ""
        self.tail = ""
        self.total = 0
        self.flushed = 0.0  # when the tool event last carried it

    def add(self, data: str) -> None:
        self.total += len(data)
        room = OUTPUT_HEAD - len(self.head)
        if room > 0:
            self.head += data[:room]
            data = data[room:]
        if data:
            self.tail = (self.tail + data)[-OUTPUT_TAIL:]

    def text(self) -> str:
        skipped = self.total - len(self.head) - len(self.tail)
        if skipped <= 0:
            return self.head + self.tail
        return f"{self.head}\n... ({skipped} characters skipped) ...\n{self.tail}"


def _content_text(content: list[dict[str, Any]] | None) -> str | None:
    """The text in ACP tool-call content (file changes are read by diffs.build)."""
    texts: list[str] = []
    for item in content or []:
        if item.get("type") == "content":
            block = item.get("content") or {}
            if block.get("type") == "text":
                texts.append(block.get("text", ""))
    return "\n".join(texts) if texts else None


def _plain(text: str) -> str:
    """Drop Markdown emphasis and code marks for one-line previews."""
    return re.sub(r"(\*\*|__|`+|^#+\s*)", "", text, flags=re.MULTILINE)


def normalise_config(raw: Any) -> list[dict[str, Any]]:
    """ACP configOptions as a flat, agent-agnostic list: id, name, category, current value, choices.

    Grouped select options are flattened (the group name goes into each choice's group field).
    """
    found: list[dict[str, Any]] = []
    for item in raw or []:
        if not isinstance(item, dict) or not item.get("id"):
            continue
        choices: list[dict[str, Any]] = []
        for choice in item.get("options") or []:
            if "options" in choice and "value" not in choice:
                for sub in choice.get("options") or []:
                    choices.append({"value": sub.get("value"), "name": sub.get("name") or sub.get("value"),
                                    "description": sub.get("description"), "group": choice.get("name")})
            else:
                choices.append({"value": choice.get("value"), "name": choice.get("name") or choice.get("value"),
                                "description": choice.get("description")})
        found.append({
            "id": item["id"],
            "name": item.get("name") or item["id"],
            "description": item.get("description"),
            "category": item.get("category"),
            "type": item.get("type", "select"),
            "current": item.get("currentValue"),
            "options": choices,
        })
    return found


def rebase_config(
    options: list[dict[str, Any]], wanted: dict[str, Any], mode: str | None = None
) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    """An agent's options as one chat sees them: the chat's picks where they are still choices (its mode, picked
    through the modes list, for a mode option), else the agent's current values. Returns the options and the picks
    that are still possible."""
    def offered(option: dict[str, Any], value: Any) -> bool:
        return not option.get("options") or any(c.get("value") == value for c in option["options"])

    by_id = {o["id"]: o for o in options}
    kept = {k: v for k, v in wanted.items() if k in by_id and offered(by_id[k], v)}
    rebased = []
    for o in options:
        if o["id"] in kept:
            o = {**o, "current": kept[o["id"]]}
        elif mode and o.get("category") == "mode" and offered(o, mode):
            o = {**o, "current": mode}
        rebased.append(dict(o))
    return rebased, kept


def _reported_model(meta: Any) -> str | None:
    """The model an agent says it used, from usage metadata such as {"_claude/model": "..."}."""
    if not isinstance(meta, dict):
        return None
    for key, value in meta.items():
        if isinstance(value, str) and value and (key == "model" or key.endswith("/model")):
            return value
    return None


def _with_tabs(text: str, tabs: list[dict[str, Any]] | None) -> str:
    """The owner's message plus the browser tabs they added to the chat with "Add to chat"."""
    if not tabs:
        return text
    lines = ["The owner added these tabs of the agents' browser to this chat; use them "
             "(browser-harness can switch to a tab by its DevTools target id):"]
    lines += [f"- {t.get('title') or t.get('url')}: {t.get('url')} (target id {t.get('id')})" for t in tabs]
    return (text + "\n\n" if text else "") + "\n".join(lines)


def _with_chats(text: str, chats: list[dict[str, Any]] | None) -> str:
    """The message plus the Krewd chats the owner attached with @: ids to read, not their transcripts. Chats already
    placed in the text (by their id, see refs.inline) are not listed again: they only get the line on reading one."""
    if not chats:
        return text
    left = [c for c in chats if str(c.get("id")) not in text]
    if not left:
        return text + "\n\n(Read an attached chat only as far as you need, with `krewd chat history <chat id> --last 30`.)"
    lines = ["The owner attached these Krewd chats to this message. Read one only as far as you need, with "
             "`krewd chat history <chat id> --last 30`:"]
    for c in left:
        about = f", {c['relation']}" if c.get("relation") else ""
        lines.append(f"- \"{c.get('title') or 'Untitled'}\" (chat id {c.get('id')}{about})")
    return (text + "\n\n" if text else "") + "\n".join(lines)


def _with_notes(
    text: str, notes: list[dict[str, Any]] | None, files: list[dict[str, Any]] | None = None,
    chats: list[dict[str, Any]] | None = None,
) -> str:
    """Margin notes first: each quoted part of an earlier reply with the owner's note on it, then the message. A note
    may place the message's [files] and [chats] in its text, like the message itself (refs.inline)."""
    if not notes:
        return text
    lines = ["The owner left notes on parts of your earlier replies (they see the same numbers, also where you write [1]):"]
    for i, n in enumerate(notes, 1):
        quote = "\n".join("> " + line for line in str(n.get("quote") or "").strip().splitlines())
        note = refs.inline(str(n.get("note") or ""), files, chats).strip()
        lines += ["", f"[{i}] On this part:", quote, f"Note: {note}" if note else "(No note of its own: see the message below.)"]
    out = "\n".join(lines)
    return out + ("\n\nMessage:\n" + text if text.strip() else "")


def _prompt_text(
    text: str, tabs: list[dict[str, Any]] | None, chats: list[dict[str, Any]] | None,
    notes: list[dict[str, Any]] | None = None, files: list[dict[str, Any]] | None = None,
) -> str:
    return _with_chats(_with_tabs(_with_notes(text, notes, files, chats), tabs), chats)


def _merged(batch: list[Any]) -> tuple[str, list[Any], list[Any], list[Any], dict[str, Any] | None]:
    """One turn's prompt from the owner's messages queued together: their texts in order (each with its own margin
    notes in front), all their files, tabs and chats. One message stays as it is."""
    first = batch[0]
    if len(batch) == 1:
        return (refs.inline(first["text"] or "", first["attachments"], first["chats"]), first["attachments"], first["tabs"],
                first["chats"], first["meta"])
    parts, files, tabs, chats = [], [], [], []
    for m in batch:
        text = _with_notes(refs.inline(m["text"] or "", m["attachments"], m["chats"]), (m["meta"] or {}).get("notes"),
                           m["attachments"], m["chats"])
        if text.strip():
            parts.append(text)
        files += m["attachments"] or []
        tabs += [t for t in m["tabs"] or [] if t not in tabs]
        chats += [c for c in m["chats"] or [] if c.get("id") not in {x.get("id") for x in chats}]
    text = (f"The owner sent {len(batch)} messages while you were working; here they are together, in order:\n\n"
            + "\n\n---\n\n".join(parts))
    meta = {k: v for k, v in (first["meta"] or {}).items() if k != "notes"}
    return text, files, tabs, chats, meta or None


def _clean_notes(notes: list[dict[str, Any]] | None) -> list[dict[str, Any]]:
    """Margin notes as stored: quote, note and the app's ref, strings only, quotes required."""
    out = []
    for n in notes or []:
        quote = str(n.get("quote") or "").strip()
        if quote:
            out.append({"quote": quote, "note": str(n.get("note") or "").strip(), "ref": n.get("ref") or None})
    return out


def _uuid_text(value: Any) -> str | None:
    try:
        return str(uuid.UUID(str(value)))
    except ValueError:
        return None


def _short(session_id: Any) -> str:
    return str(session_id)[:8]


def _first_line(text: str, limit: int) -> str:
    line = text.strip().splitlines()[0] if text.strip() else ""
    return line if len(line) <= limit else line[: limit - 1] + "…"



def _swap_passage(text: str, old: str, new: str) -> str:
    """`old` (found once) replaced by `new`; removing a whole line also removes its line break."""
    i = text.index(old)
    j = i + len(old)
    if not new and (i == 0 or text[i - 1] == "\n") and (j == len(text) or text[j] == "\n"):
        if j < len(text):
            j += 1  # the line's own break
        elif i > 0:
            i -= 1  # the last line: drop the break before it
    return text[:i] + new + text[j:]


def _tidy_notes(text: str) -> str:
    """Notes after a passage was replaced or removed: no runs of blank lines, no blank start or end."""
    return re.sub(r"\n{3,}", "\n\n", "\n".join(line.rstrip() for line in text.splitlines())).strip()

class Hub(RecoveryMixin, DispatchMixin, RemindersMixin, BoardMixin, ProjectsMixin, ChatFiles, WaitsMixin):
    def __init__(self, settings: Settings, pool: asyncpg.Pool):
        self.settings = settings
        self.pool = pool
        self.alerts = Alerts(pool, self.emit)  # notifications, their levels and the Needs you items (alerts.py)
        self.live_apps: set[Any] = set()  # each open live connection's `send` (api.py, live)
        self.restarting = False
        self.procs: dict[str, AcpProcess] = {}
        self.proc_locks: dict[str, asyncio.Lock] = {}
        self.runtimes: dict[uuid.UUID, Runtime] = {}
        self.by_agent_session: dict[tuple[str, str], uuid.UUID] = {}
        self.suppressed: set[str] = set()
        self.waiters: dict[uuid.UUID, tuple[uuid.UUID, asyncio.Future]] = {}
        self.cond = asyncio.Condition()
        self.emit_lock = asyncio.Lock()
        self.last_seq = 0
        self.closing = False
        self.engine_info: dict[str, dict[str, Any]] = {}
        self.attachments = Attachments(settings.data_dir / "common" / "attachments", settings.max_upload_mb * 1024 * 1024)
        self.tool_images = ToolImages(settings.data_dir / "common" / "tool-images")
        self.transcripts = store.Transcripts(settings.workdir, settings.claude_dir, settings.codex_dir)
        self.storage_lock = asyncio.Lock()  # one storage scan or cleanup at a time
        self.probing: set[str] = set()
        self.tab_owner: dict[str, uuid.UUID] = {}  # browser tab id -> session that last used it (table browser_tabs)
        self.harness_workspace = settings.data_dir / "browser-harness"  # BH_AGENT_WORKSPACE of the agents
        self.harness_sweeper: asyncio.Task | None = None
        self.last_sent: dict[uuid.UUID, dict[str, Any]] = {}  # last session state emitted, to skip repeats
        self.default_timezone = rtn.local_timezone()
        self.scheduler: asyncio.Task | None = None
        self.board_loop: asyncio.Task | None = None
        self._board_init()
        self._projects_init()
        self._files_init()
        self._waits_init()
        self.claude_cli_sync: asyncio.Task | None = None
        self.view_folder: asyncio.Task | None = None
        # Whether the owner has a question or secret of a chat to answer (api.py sets it): the fold clock waits.
        self.owner_actions = lambda sid: []
        self.owner_waits: Callable[[uuid.UUID], bool] = lambda _session_id: False
        self.gateways = Gateways(settings.port)
        self.probe_failed: dict[str, float] = {}  # engine id -> when its last probe failed
        self.probe_tasks: set[asyncio.Task[None]] = set()  # probes in flight, stopped on close
        # Agents whose profile or context limit changed during a turn; True: their options are listed again too.
        self.restart_after_turn: dict[str, bool] = {}
        self.context_limits: dict[str, int] = {}  # agent -> the owner's pick (context.py), kept in app_prefs
        self.windows: dict[str, int | None] = {}  # agent -> the limit its chats run with now; None: as reported
        self.restarted: dict[str, float] = {}  # agent -> when its process was last stopped on purpose
        self.listed_on: dict[str, str] = {}  # agent -> the profile ("" its sign-in account) its options were listed on
        self.profiles_lock = asyncio.Lock()  # one profile change at a time
        self.logins = Logins()
        # Codex can have several sign-ins, one of them active (codex_accounts.py).
        self.accounts = CodexAccounts(settings.data_dir / "codex-accounts", settings.codex_dir)
        # Plan usage (Settings > Plan usage): each agent's own usage command, in a short-lived process of its own.
        self.meter_locks: dict[str, asyncio.Lock] = {}
        self.plan_usage = PlanUsage(settings.state_dir / "usage", settings.state_dir)
        self.checking: set[str] = set()  # sign-ins being checked (`_refresh_login`)
        self.voice = Voice(self, settings.voice)  # voice input: the phone listening in a chat (voice.py)

    # lifecycle

    async def start(self) -> None:
        await db.migrate(self.pool)
        self.attachments.prepare()
        self.tool_images.prepare()
        self.last_seq = await self.pool.fetchval("select coalesce(max(seq), 0) from events")
        for row in await self.pool.fetch("select * from engines"):
            self.engine_info[row["id"]] = {
                "agent": row["agent"], "config_options": row["config_options"] or [], "modes": row["modes"],
                # Lists saved before 0.13 hold names only: None asks the agent again, for the descriptions.
                "steering": row["steering"],
                "commands": None if any(isinstance(c, str) for c in row["commands"] or []) else row["commands"],
            }
        picks = await self.pool.fetchval("select value from app_prefs where key = $1", context.PREF)
        for engine_id, value in (picks if isinstance(picks, dict) else {}).items():
            if limit := context.tokens(value):
                self.context_limits[engine_id] = min(limit, context.MOST)
        for engine in self.settings.engines.values():
            self.windows[engine.id] = self._window(engine)
            if engine.gateway == "codex":
                self.accounts.sweep(engine)
        await self._board_load()
        await self._recover()
        await self._waits_recover()
        await self.restore_failures()
        await self._files_start()
        await self._recover_dispatches()
        # Messages stored before a restart still run, in order.
        for row in await self.pool.fetch("select distinct session_id from messages where state in ('queued', 'steering')"):
            await self.pool.execute("update messages set state = 'queued' where session_id = $1 and state = 'steering'",
                                    row["session_id"])
            self._kick(await self._runtime(row["session_id"]))
        for row in await self.pool.fetch("select id, browser_tab from sessions where browser_tab is not null"):
            self.tab_owner.setdefault(row["browser_tab"]["id"], row["id"])
        for row in await self.pool.fetch("select tab_id, session_id from browser_tabs"):
            self.tab_owner[row["tab_id"]] = row["session_id"]
        try:
            harness.prepare_workspace(self.harness_workspace)
        except OSError as exc:
            log.warning("could not prepare the browser-harness workspace: %s", exc)
        self.harness_sweeper = asyncio.create_task(self._sweep_harness_loop())
        self.view_folder = asyncio.create_task(self._view_loop())
        self.scheduler = asyncio.create_task(self._schedule_loop())
        self.board_loop = asyncio.create_task(self._board_loop())
        self.waits_loop = asyncio.create_task(self._waits_loop())
        self.voice.start()
        self.claude_cli_sync = asyncio.create_task(self.sync_claude_cli())  # asks the gateway: not before startup

    async def close(self) -> None:
        self.closing = True
        await self.logins.close()
        await self.alerts.close()
        await self.voice.close()
        for task in (*self.board_tasks, self.board_loop, self.waits_loop, self.scheduler, self.harness_sweeper, self.claude_cli_sync, self.view_folder):
            if task:
                task.cancel()
                await asyncio.gather(task, return_exceptions=True)
        await self.plan_usage.close()
        for task in (*self.probe_tasks, *self.file_looks):
            task.cancel()
        await asyncio.gather(*self.probe_tasks, *self.file_looks, return_exceptions=True)
        workers = [rt.worker for rt in self.runtimes.values() if rt.worker]
        for worker in workers:
            worker.cancel()
        await asyncio.gather(*workers, return_exceptions=True)
        for proc in list(self.procs.values()):
            await proc.stop()

    async def _recover(self) -> None:
        """A restart kills the agent processes, so in-flight turns and approvals cannot continue."""
        interrupted = await self.pool.fetch(
            "update sessions set status = 'error' where status in ('running', 'waiting') returning id"
        )
        await self.pool.execute(
            "update approvals set status = 'expired', decided_by = 'system', decided_at = now() where status = 'pending'"
        )
        await self.pool.execute(
            """update routine_runs set status = 'error', finished_at = now(),
                   summary = coalesce(summary, 'Krewd restarted during this run.') where status = 'running'"""
        )
        # A reminder's agent cut off by the restart: the owner can run it again from the reminder.
        await self.pool.execute(
            "update reminders set agent_status = 'error', updated_at = now() where agent_status = 'running'"
        )
        for row in interrupted:
            await self.emit(row["id"], "error", {"message": "Krewd restarted during this turn. Send a message to continue."})
            end: dict[str, Any] = {"stop_reason": "error"}
            if made := await self._cards_made(row["id"]):
                end["cards"] = made
            await self._replied(row["id"], await self.emit(row["id"], "turn_end", end))
        # Replies owed by turns the restart cut off: the chats waiting on them hear why nothing comes.
        owed = await self.pool.fetch(
            """select id from messages where state = 'delivered' and return_to is not null and returned_at is null"""
        )
        await self._owed_notes([r["id"] for r in owed], "was interrupted by a Krewd restart")
        await self._board_recover({row["id"] for row in interrupted})

    # engines

    def engines(self) -> list[dict[str, Any]]:
        """Each engine with what it last advertised. Starts a background probe for engines never seen."""
        listing = []
        for engine in self.settings.engines.values():
            info = self.engine_info.get(engine.id) or {}
            unknown = not info.get("config_options") or info.get("steering") is None or info.get("commands") is None
            profile = self._profile_of(engine)
            if engine.gateway and self.listed_on.get(engine.id) != (profile.id if profile else ""):
                unknown = True  # its models were listed on another profile (or before this start): ask again
            retry = time.monotonic() - self.probe_failed.get(engine.id, -PROBE_RETRY) >= PROBE_RETRY
            problem = self._problem(engine)
            if unknown and retry and engine.id not in self.probing and not self.closing and not problem:
                self.probing.add(engine.id)
                task = asyncio.create_task(self._probe(engine.id))
                self.probe_tasks.add(task)
                task.add_done_callback(self.probe_tasks.discard)
            listing.append({
                "id": engine.id,
                "name": engine.name,
                "default": engine.id == self.settings.default_engine,
                "agent": info.get("agent"),
                "config_options": info.get("config_options") or [],
                "modes": info.get("modes"),
                "steering": bool(info.get("steering")),
                "commands": db.command_list(info.get("commands")),
                "profile": profile.id if profile else None,  # None: its own sign-in account (or no gateway kind)
                "problem": problem,
            })
        return listing

    def can_steer(self, engine_id: str) -> bool:
        proc = self.procs.get(engine_id)
        if proc and proc.alive:
            return proc.steering
        return bool((self.engine_info.get(engine_id) or {}).get("steering"))

    async def _remember_engine(self, engine_id: str, **info: Any) -> None:
        engine = self.settings.engines.get(engine_id)
        if info.get("config_options") is not None and engine and engine.gateway:
            profile = self._profile_of(engine)
            self.listed_on[engine_id] = profile.id if profile else ""
        if info.get("config_options"):
            await self._rebase_chats(engine_id, info["config_options"])
        current = self.engine_info.setdefault(engine_id, {})
        changes = {k: v for k, v in info.items() if v is not None and current.get(k) != v}
        if not changes:
            return
        current.update(changes)
        await self.pool.execute(
            """insert into engines (id, agent, config_options, modes, steering, commands)
               values ($1, $2, $3, $4, $5, $6)
               on conflict (id) do update set agent = excluded.agent, config_options = excluded.config_options,
                   modes = excluded.modes, steering = excluded.steering, commands = excluded.commands,
                   updated_at = now()""",
            engine_id,
            current.get("agent"),
            current.get("config_options"),
            current.get("modes"),
            current.get("steering"),
            current.get("commands"),
        )

    def _live(self, session_id: uuid.UUID, engine_id: str) -> bool:
        """The chat's agent session is open in the agent's current process (its options are the agent's own)."""
        rt = self.runtimes.get(session_id)
        proc = self.procs.get(rt.slot if rt else engine_id)
        return bool(rt and rt.engine == engine_id and rt.agent_session and proc and proc.alive
                    and rt.generation == proc.generation)

    async def _rebase_chats(self, engine_id: str, options: list[dict[str, Any]]) -> None:
        """Chats on the agent that are not open in its current process take the options it lists now.

        A chat keeps the options it was started with, but after a switch of profile or sign-in the agent's models
        are another gateway's: the app would offer models the agent no longer has, even after a restart. Each chat
        keeps its own picks where the new list still has them; a pick it no longer has is dropped, so reopening the
        chat does not ask the agent for it.
        """
        for table, key in (("sessions", "id"), ("session_agents", "session_id")):
            where = "engine = $1" + (" and not archived" if table == "sessions" else "")
            rows = await self.pool.fetch(
                f"select {key} as id, mode, config_wanted, config_options from {table} where {where}", engine_id
            )
            for row in rows:
                if table == "sessions" and self._live(row["id"], engine_id):
                    continue
                rebased, wanted = rebase_config(options, row["config_wanted"] or {}, row["mode"])
                if rebased == (row["config_options"] or []) and wanted == (row["config_wanted"] or {}):
                    continue
                await self.pool.execute(
                    f"update {table} set config_options = $3, config_wanted = $4 where {key} = $1 and engine = $2",
                    row["id"], engine_id, rebased, wanted,
                )
                if table == "sessions":
                    await self.emit_session(row["id"])

    async def _probe(self, engine_id: str) -> None:
        """Open and drop a throwaway session to learn an engine's models and options."""
        on_gateway = self._profile_of(self.settings.engines[engine_id]) is not None
        try:
            proc = await self._proc(engine_id)
            self.settings.state_dir.mkdir(parents=True, exist_ok=True)
            # A gateway's model list can arrive after the first session (Claude Code's discovery), so an agent on a
            # profile is asked twice.
            for attempt in range(2 if on_gateway else 1):
                if attempt:
                    await asyncio.sleep(3)
                result = await proc.request(
                    "session/new", {"cwd": str(self.settings.state_dir), "mcpServers": []}, timeout=120
                )
                await self._remember_engine(
                    engine_id, config_options=normalise_config(result.get("configOptions")), modes=result.get("modes")
                )
                # An agent may list its commands and skills only after answering session/new.
                for _ in range(30):
                    if self.closing or (self.engine_info.get(engine_id) or {}).get("commands") is not None:
                        break
                    await asyncio.sleep(0.1)
                if self.closing:
                    return
                if (self.engine_info.get(engine_id) or {}).get("commands") is None:
                    await self._remember_engine(engine_id, commands=[])  # lists none: do not probe again for them
                caps = proc.capabilities.get("sessionCapabilities") or {}
                for method in ("delete", "close"):
                    if method in caps:
                        try:
                            await proc.request(f"session/{method}", {"sessionId": result["sessionId"]}, timeout=30)
                            break
                        except AcpError:
                            continue
        except Exception as exc:  # a probe is best effort; real tasks report their own errors
            if time.monotonic() - self.restarted.get(engine_id, -60.0) > 10:  # not just stopped on purpose
                self.probe_failed[engine_id] = time.monotonic()
            log.warning("could not probe %s: %s", engine_id, exc)
        finally:
            self.probing.discard(engine_id)

    # agents: which profile each runs on, and its own sign-in (the app: Settings > Agents)

    def _profile_of(self, engine: Any) -> Profile | None:
        """The gateway profile an agent runs on; None for its own sign-in account."""
        if not engine.gateway:
            return None
        profile = self.settings.profiles.get(self.settings.agent_profiles.get(engine.id, ""))
        return profile if profile and profile.url_for(engine.gateway) else None

    def _problem(self, engine: Any) -> str | None:
        """Why an agent cannot run as set up now: its profile has no key, or its sign-in account is not signed in."""
        profile = self._profile_of(engine)
        if profile:
            return self.gateways.problem(profile)
        if self._signed_in(engine) is False:
            return "Not signed in: sign in, or pick a profile, under Settings > Agents"
        return None

    # an agent's accounts: Codex can have several sign-ins, every other agent has one

    def _on_account(self, engine: Engine, account_id: str | None = None) -> Engine:
        """The agent as one of its accounts (None: the active one): that account's home in its environment, and an id
        of its own for `logins`, so each account has its own status. The main account keeps the agent's id."""
        if engine.gateway != "codex":
            return engine
        account_id = account_id or self.accounts.active(engine.id)
        return replace(engine, id=engine.id if account_id == MAIN else f"{engine.id}-{account_id}",
                       env={**engine.env, **self.accounts.env(engine, account_id)})

    async def _check_login(self, engine: Engine, account_id: str | None = None, full: bool = False) -> dict[str, Any]:
        """Ask the CLI about one account now, and keep who it is."""
        if engine.gateway != "codex":
            return await self.logins.check(engine, full)
        account_id = account_id or self.accounts.active(engine.id)
        await asyncio.to_thread(self.accounts.link, engine, account_id)
        status = await self.logins.check(self._on_account(engine, account_id), full)
        if self.accounts.get(engine.id, account_id):  # not removed meanwhile
            self.accounts.remember(engine.id, account_id, status)
        return status

    def _refresh_login(self, engine: Engine, account_id: str | None = None) -> bool:
        """Check a sign-in in the background when what is known is old. True while a check runs."""
        if engine.gateway == "codex":
            account_id = account_id or self.accounts.active(engine.id)
        on = self._on_account(engine, account_id)
        name = on.id
        if name in self.checking:
            return True
        if self.closing or not self.logins.stale(on.id):
            return False
        self.checking.add(name)

        async def check() -> None:
            try:
                await self._check_login(engine, account_id)
            except (AccountError, OSError) as exc:
                log.warning("could not check the sign-in of %s: %s", on.id, exc)
            finally:
                self.checking.discard(name)

        task = asyncio.create_task(check())
        self.probe_tasks.add(task)
        task.add_done_callback(self.probe_tasks.discard)
        return True

    def _signed_in(self, engine: Any) -> bool | None:
        """Cached sign-in state of an agent with a gateway kind (its active account); refreshed in the background."""
        if not engine.gateway:
            return None
        self._refresh_login(engine)
        return self.logins.known(self._on_account(engine).id)

    def _account_list(self, engine: Engine, *, usage: bool = False) -> list[dict[str, Any]]:
        listing = []
        for account in self.accounts.all(engine.id):
            status = self.logins.status.get(self._on_account(engine, account["id"]).id) or {}
            listing.append({
                "id": account["id"],
                "main": account["id"] == MAIN,  # the machine's own Codex sign-in: never removed
                "active": account["id"] == self.accounts.active(engine.id),
                "email": account.get("email"),
                "plan": account.get("plan"),
                "logged_in": status.get("logged_in"),
                "expired": bool(status.get("expired")),
                "usage": status.get("usage") if usage else None,
                "error": status.get("error"),
            })
        return listing

    def agents(self) -> dict[str, Any]:
        agents = []
        for engine in self.settings.engines.values():
            if not engine.gateway:
                continue
            codex = engine.gateway == "codex"
            if codex:  # account selection needs sign-in state only
                checking = any([self._refresh_login(engine, a["id"]) for a in self.accounts.all(engine.id)])
            else:
                checking = self._refresh_login(engine)
            status = self.logins.status.get(self._on_account(engine).id) or {}
            profile = self._profile_of(engine)
            agents.append({
                "engine": engine.id,
                "name": engine.name,
                "gateway": engine.gateway,
                "logged_in": status.get("logged_in"),
                "account": status.get("account"),
                "error": status.get("error"),
                "accounts": self._account_list(engine) if codex else None,
                "checking": checking,  # ask again in a moment: a sign-in is being checked
                "waiting": engine.id in self.restart_after_turn,  # a turn still runs on what it ran on before
                "profile": profile.id if profile else None,
                "profile_choices": [p.id for p in self.settings.profiles.values() if p.url_for(engine.gateway)],
                "flow": self.logins.flow(engine.id),
                "context_limit": self._context_limit(engine),
            })
        return {"agents": agents}

    def _agent_entry(self, engine_id: str) -> dict[str, Any]:
        return next(a for a in self.agents()["agents"] if a["engine"] == engine_id)

    def _with_accounts(self, engine_id: str, account_id: str | None = None) -> Engine:
        engine = self._agent(engine_id)
        if account_id is not None and (engine.gateway != "codex" or not self.accounts.get(engine_id, account_id)):
            raise NotFound("no such account")
        return engine

    async def set_account(self, engine_id: str, account_id: str) -> dict[str, Any]:
        """Run an agent on one of its accounts, and off any profile. Every chat and routine on it follows, as with
        a profile: a running turn finishes on the account it started on."""
        engine = self._with_accounts(engine_id, account_id)
        async with self.profiles_lock:
            status = await self._check_login(engine, account_id)
            if not status["logged_in"]:
                raise Conflict(status["error"] or "That account is signed out: sign in to it again first")
            if not self.accounts.get(engine_id, account_id):
                raise NotFound("no such account")
            changed = self.accounts.active(engine_id) != account_id
            if engine_id in self.settings.agent_profiles:
                if self.settings.profiles_file is None:
                    raise Conflict("Profiles are not managed from the app on this server")
                self.settings.agent_profiles.pop(engine_id)
                write_profiles(self.settings.profiles_file, self.settings.profiles, self.settings.agent_profiles)
                changed = True
            if self.accounts.active(engine_id) != account_id:
                self.accounts.activate(engine_id, account_id)
        if changed:
            log.info("%s now runs on account %s", engine_id, account_id)
            await self._restart_agent(engine_id)
        return self._agent_entry(engine_id)

    async def remove_account(self, engine_id: str, account_id: str) -> dict[str, Any]:
        """Sign an added account out and forget it. Its chats stay: they are the agent's, not the account's."""
        engine = self._with_accounts(engine_id, account_id)
        if account_id == MAIN:
            raise Conflict(f"This is {engine.name}'s own sign-in on this machine: it can be signed out, not removed")
        async with self.profiles_lock:
            if self.accounts.active(engine_id) == account_id:
                raise Conflict(f"{engine.name} runs on this account: switch to another one first")
            on = self._on_account(engine, account_id)
            try:
                if (await self.logins.check(on))["logged_in"]:
                    await self.logins.logout(on)
                async with self.logins.lock(on.id):  # no check is using its home
                    await asyncio.to_thread(self.accounts.remove, engine, account_id)
                    self.logins.status.pop(on.id, None)
            except (LoginError, AccountError) as exc:
                raise Conflict(str(exc)) from None
        return self._agent_entry(engine_id)

    async def _adopt_login(self, engine: Engine, home: Path) -> dict[str, Any]:
        """A finished Codex sign-in, made in a home of its own, goes where it belongs: over the account it is, when
        that is here already; to the main account, when that never had one; else to a new account."""
        told = await self.logins.check(replace(engine, id=f"{engine.id}-{home.name}", env={**engine.env, "CODEX_HOME": str(home)}), full=True)
        self.logins.status.pop(f"{engine.id}-{home.name}", None)
        if not told["logged_in"]:
            return told
        async with self.profiles_lock:
            for account in self.accounts.all(engine.id):
                if not account.get("key"):  # who it is was never asked
                    await self._check_login(engine, account["id"], full=True)
            main = self.accounts.get(engine.id, MAIN) or {}
            empty = not main.get("key") and not self.logins.known(self._on_account(engine, MAIN).id)
            account_id = self.accounts.by_key(engine.id, told["key"]) or (MAIN if empty else self.accounts.new_id())
            on = self._on_account(engine, account_id)
            async with self.logins.lock(on.id):
                await asyncio.to_thread(self.accounts.place, engine, home, account_id)
                self.accounts.remember(engine.id, account_id, told)
            status = await self._check_login(engine, account_id, full=True)
        if not status["logged_in"]:
            raise LoginError("Codex does not see the sign-in Krewd put in its home: its config.toml may keep sign-ins "
                             "outside auth.json (cli_auth_credentials_store)")
        if account_id == self.accounts.active(engine.id):
            await self._signed_in_changed(engine.id)
        return status

    async def plan_meter(self, engine_id: str) -> dict[str, Any]:
        """Ask only the active subscription. Share the existing account and /usage caches."""
        engine = self.settings.engines.get(engine_id)
        if engine is None:
            raise NotFound("no such agent")
        hidden = {"state": "hidden", "windows": []}
        unavailable = {"state": "unavailable", "windows": []}
        async with self.meter_locks.setdefault(engine_id, asyncio.Lock()):
            if self.closing or engine.gateway not in ("codex", "claude") or self._profile_of(engine):
                return hidden
            if engine_id in self.restart_after_turn:
                return unavailable
            on = self._on_account(engine)
            codex = engine.gateway == "codex"
            stale = self.logins.stale_full if codex else self.logins.stale
            if stale(on.id):
                try:
                    status = await self._check_login(engine, full=codex)
                except (AccountError, OSError) as exc:
                    log.warning("Plan meter unavailable for %s: %s", engine_id, type(exc).__name__)
                    return unavailable
            else:
                status = self.logins.status[on.id]
            if not status.get("logged_in") or status.get("expired"):
                return hidden
            if codex:
                windows = (status.get("usage") or {}).get("windows", [])
                if not windows and not status.get("plan"):
                    return hidden
            else:
                if not status.get("subscription"):
                    return hidden
                env = dict(on.env)
                env.setdefault("BH_AGENT_WORKSPACE", str(self.harness_workspace))
                report = await self.plan_usage.get(on, env, False)
                if report["state"] != "ok":
                    return unavailable
                windows = claude_windows(report["text"], datetime.fromisoformat(report["checked_at"]))
            # A sign-in/profile switch can finish while the old check is in flight.
            if engine_id in self.restart_after_turn or self._profile_of(engine) or on.id != self._on_account(engine).id:
                return hidden
            windows = meter_windows(windows, datetime.now(UTC))
            return {"state": "ok", "windows": windows} if windows else unavailable

    async def _usage_accounts(self, engine: Engine, refresh: bool) -> list[dict[str, Any]]:
        """Only Plan usage asks all accounts. Coalesce visits with active panel checks."""
        async def check(account_id: str) -> None:
            key = self._on_account(engine, account_id).id
            last = (self.logins.status.get(key) or {}).get("asked")
            if not self.logins.stale_full(key) and not (refresh and last is not None and time.monotonic() - last >= MIN_GAP_S):
                return
            try:
                await self._check_login(engine, account_id, full=True)
            except (AccountError, OSError) as exc:
                log.warning("Account usage unavailable for %s: %s", key, type(exc).__name__)
                raise Conflict("Could not check account usage") from None

        async with self.meter_locks.setdefault(engine.id, asyncio.Lock()):
            await asyncio.gather(*(check(a["id"]) for a in self.accounts.all(engine.id)))
            return self._account_list(engine, usage=True)

    async def usage(self, refresh: bool = False) -> dict[str, Any]:
        """Plan usage of every agent (Settings > Plan usage). Only an agent on its sign-in account has plan limits:
        one on a profile is billed by its gateway and is not asked, nor is one that is not signed in. The agents
        are asked at the same time; see plan_usage.py for how and how often."""

        async def one(engine: Any) -> dict[str, Any]:
            entry: dict[str, Any] = {"engine": engine.id, "name": engine.name}
            profile = self._profile_of(engine)
            if profile:
                return {**entry, "state": "profile", "profile": profile.name}
            on = self._on_account(engine)
            if engine.gateway == "codex":
                entry["accounts"] = await self._usage_accounts(engine, refresh)
                entry["account"] = next((a["email"] for a in entry["accounts"] if a["active"]), None)
            if self._signed_in(engine) is False:
                return {**entry, "state": "signed_out"}
            env = dict(on.env)
            env.setdefault("BH_AGENT_WORKSPACE", str(self.harness_workspace))
            report = await self.plan_usage.get(on, env, refresh)
            if self._profile_of(engine) or on.id != self._on_account(engine).id:
                raise Conflict("Account changed during check")
            if engine.gateway == "claude" and report["state"] == "ok":
                windows = claude_windows(report["text"], datetime.fromisoformat(report["checked_at"]))
                entry["windows"] = meter_windows(windows, datetime.now(UTC))
            return {**entry, **report}

        if self.closing:
            raise Conflict("Krewd is shutting down")
        return {"agents": list(await asyncio.gather(*(one(e) for e in self.settings.engines.values())))}

    def _agent(self, engine_id: str) -> Any:
        engine = self.settings.engines.get(engine_id)
        if engine is None or not engine.gateway:
            raise NotFound("no such agent with a sign-in")
        return engine

    async def start_login(self, engine_id: str) -> dict[str, Any]:
        """Start a sign-in. Codex: in a home of its own, so the accounts here stay as they are until it is done."""
        engine = self._agent(engine_id)
        try:
            if engine.gateway != "codex":
                return await self.logins.start(engine, self._signed_in_changed)
            home = await asyncio.to_thread(self.accounts.new_home, engine)
            try:
                return await self.logins.start(
                    replace(engine, env={**engine.env, "CODEX_HOME": str(home)}), self._login_kept,
                    adopt=partial(self._adopt_login, engine, home), discard=partial(self.accounts.discard, home))
            except (LoginError, OSError):
                self.accounts.discard(home)
                raise
        except (LoginError, OSError) as exc:
            raise Invalid(str(exc)) from None

    async def _login_kept(self, engine_id: str) -> None:
        """`_adopt_login` has done it all."""

    async def submit_login(self, engine_id: str, code: str) -> dict[str, Any]:
        self._agent(engine_id)
        try:
            return await self.logins.submit(engine_id, code)
        except LoginError as exc:
            raise Invalid(str(exc)) from None

    async def cancel_login(self, engine_id: str) -> None:
        self._agent(engine_id)
        await self.logins.cancel(engine_id)

    async def logout(self, engine_id: str, account_id: str | None = None) -> dict[str, Any]:
        """Sign an agent out (Codex: one of its accounts, by default the active one, which stays in the list)."""
        engine = self._with_accounts(engine_id, account_id)
        on = self._on_account(engine, account_id)
        try:
            status = await self.logins.logout(on)
        except LoginError as exc:
            raise Invalid(str(exc)) from None
        if on.id == self._on_account(engine).id:
            await self._signed_in_changed(engine_id)
        return status

    async def set_profile(self, engine_id: str, profile_id: str | None) -> dict[str, Any]:
        """Run an agent on a profile (None: its own sign-in account). Every chat and routine on it follows."""
        engine = self._agent(engine_id)
        path = self.settings.profiles_file
        if path is None:
            raise Conflict("Profiles are not managed from the app on this server")
        profile = self.settings.profiles.get(profile_id) if profile_id else None
        if profile_id and not (profile and profile.url_for(engine.gateway)):
            raise Invalid(f"{profile_id} is not a profile {engine.name} can use")
        async with self.profiles_lock:
            if profile_id:
                self.settings.agent_profiles[engine_id] = profile_id
            else:
                self.settings.agent_profiles.pop(engine_id, None)
            write_profiles(path, self.settings.profiles, self.settings.agent_profiles)
        await self._restart_agent(engine_id)
        await self.sync_claude_cli()
        return self._agent_entry(engine_id)

    # the context limit (context.py)

    def _picked_limit(self, engine: Any) -> int:
        return self.context_limits.get(engine.id) or context.default(engine)

    def _window(self, engine: Any) -> int | None:
        """The limit a process of this agent started now would follow."""
        if not context.has_limit(engine):
            return None
        overridden, limit = context.from_settings(self.settings.claude_settings, self.settings.workdir)
        return limit if overridden else self._picked_limit(engine)

    def _context_limit(self, engine: Any) -> dict[str, Any] | None:
        if not context.has_limit(engine):
            return None
        overridden, limit = context.from_settings(self.settings.claude_settings, self.settings.workdir)
        return {
            "value": self._picked_limit(engine), "default": context.default(engine),
            "min": context.LEAST, "max": context.MOST,
            # Claude's own settings file sets the variable: that wins (`value` null: to nothing it can use).
            "override": {"value": limit} if overridden else None,
            "waiting": engine.id in self.restart_after_turn,  # a turn still runs on the old limit
        }

    async def set_context_limit(self, engine_id: str, limit: int | None) -> dict[str, Any]:
        """The owner's context limit for an agent (None: the default). Its chats follow from their next message: the
        idle process starts again with it, and while a turn runs that waits for the turn's end."""
        engine = self._agent(engine_id)
        if not context.has_limit(engine):
            raise Invalid(f"{engine.name} has no context limit to set")
        if limit is not None and not context.LEAST <= limit <= context.MOST:
            raise Invalid(f"The context limit is between {context.LEAST:,} and {context.MOST:,} tokens")
        async with self.profiles_lock:
            picks = {**self.context_limits}
            if limit is None:
                picks.pop(engine_id, None)
            else:
                picks[engine_id] = limit
            await self.pool.execute(
                """insert into app_prefs (key, value) values ($1, $2)
                   on conflict (key) do update set value = $2, updated_at = now()""", context.PREF, picks)
            self.context_limits = picks
        await self._restart_agent(engine_id, relist=False)
        return self._agent_entry(engine_id)

    async def _take_window(self, engine_id: str) -> None:
        """The agent's chats run with the current limit from now on: their context rings show it."""
        before, now = self.windows.get(engine_id), self._window(self.settings.engines[engine_id])
        self.windows[engine_id] = now
        if before == now:
            return
        for row in await self.pool.fetch("select id, usage from sessions where engine = $1 and usage is not null", engine_id):
            if context.shown(row["usage"], before) != context.shown(row["usage"], now):
                await self.emit_session(row["id"])

    async def sync_claude_cli(self) -> None:
        """Keep the owner's own `claude` on what the Claude agent runs on: one provider for both. Writes only
        Krewd's part of ~/.claude/settings.json (a profile's gateway and key helper; none on the sign-in account);
        the key stays in its key file. Best effort: a problem is logged and `doctor` reports it."""
        path = self.settings.claude_settings
        if path is None:
            return
        try:
            target = await self.gateways.claude_cli(self.settings.engines, self.settings.profiles,
                                                    self.settings.agent_profiles)
            if target is None:
                return
            what, env, helper = target
            if await asyncio.to_thread(write_claude_settings, path, env, helper):
                log.info("claude CLI settings (%s) now on %s", path, what)
        except (ProfileError, OSError) as exc:
            log.warning("could not bring the claude CLI settings in step with the Claude agent: %s", exc)

    async def _signed_in_changed(self, engine_id: str) -> None:
        """After a sign-in or sign-out: an agent on its sign-in account starts again on it."""
        engine = self.settings.engines.get(engine_id)
        if engine and self._profile_of(engine) is None:
            await self._restart_agent(engine_id)

    async def _restart_agent(self, engine_id: str, relist: bool = True) -> None:
        """Stop the agent's idle process (it starts again on its current settings at the next turn) and relist its
        options. A running turn finishes first on the old settings; the process restarts after it."""
        if relist:
            # Probed again: the models differ between gateways and sign-ins. Until then the app shows no stale choices.
            self.listed_on.pop(engine_id, None)
            self.plan_usage.forget(engine_id)  # another account or profile: its limits are not the old ones
            info = self.engine_info.get(engine_id)
            if info is not None:
                info["config_options"] = []
        # Under the engine's lock: a process still starting (a probe, a chat) is stopped too, once it is up.
        async with self.proc_locks.setdefault(engine_id, asyncio.Lock()):
            self.restarted[engine_id] = time.monotonic()
            self.probe_failed.pop(engine_id, None)
            if any(rt.engine == engine_id and rt.running for rt in self.runtimes.values()):
                self.restart_after_turn[engine_id] = relist or self.restart_after_turn.get(engine_id, False)
                return
            self.restart_after_turn.pop(engine_id, None)
            for slot in (engine_id, engine_id + MANAGER_SLOT):
                proc = self.procs.get(slot)
                if proc and proc.alive:
                    await proc.stop()
            await self._take_window(engine_id)

    # profiles (the app: Settings > Profiles)

    def profiles(self) -> dict[str, Any]:
        """The profiles (never their keys: only whether one is set and its last 4 characters) and the presets."""
        listing = []
        for profile in self.settings.profiles.values():
            key = profile.read_key()
            listing.append({
                "id": profile.id,
                "name": profile.name,
                "openai": profile.openai,
                "anthropic": profile.anthropic,
                "key_set": bool(key),
                "key_hint": key[-4:] if key and len(key) >= 12 else None,
                "agents": [a for a, p in self.settings.agent_profiles.items() if p == profile.id],
            })
        presets = [{k: v for k, v in p.items() if k != "key"} for p in PRESETS]
        return {"profiles": listing, "presets": presets, "managed": self.settings.profiles_file is not None}

    async def save_profile(self, profile_id: str | None, fields: dict[str, Any], key: str | None) -> dict[str, Any]:
        """Create (profile_id None) or change a profile; the gateway is asked for the key's models first."""
        path = self.settings.profiles_file
        if path is None:
            raise Conflict("Profiles are not managed from the app on this server")
        async with self.profiles_lock:
            profiles = dict(self.settings.profiles)
            current = profiles.get(profile_id) if profile_id else None
            if profile_id and current is None:
                raise NotFound("no such profile")
            preset = next((p for p in PRESETS if p["id"] == fields.get("preset")), None) if not current else None
            name = (fields.get("name") or (current.name if current else None) or (preset or {}).get("name") or "").strip()
            if not name:
                raise Invalid("Give the profile a name")
            urls = {}
            for kind in ("openai", "anthropic"):
                value = fields.get(kind)
                if value is None:
                    value = getattr(current, kind) if current else (preset or {}).get(kind)
                value = (value or "").strip().rstrip("/") or None
                if value and not valid_url(value):
                    raise Invalid(f"{value} is not an http(s) address")
                urls[kind] = value
            if not (urls["openai"] or urls["anthropic"]):
                raise Invalid("A profile needs an OpenAI (for Codex) or Anthropic (for Claude Code) address")
            new_id = current.id if current else slug(name, set(profiles))
            key_name = current.key if current else ((preset or {}).get("key") or f"{new_id.upper().replace('-', '_')}_API_KEY")
            key_file = current.key_file if current else path.parent / "keys.env"
            profile = Profile(id=new_id, name=name, key=key_name, key_file=key_file, **urls)
            key = (key or "").strip() or None
            usable_key = key or profile.read_key()
            if not usable_key:
                raise Invalid("Paste the gateway's API key")
            if key or not current or (current.openai, current.anthropic) != (profile.openai, profile.anthropic):
                try:
                    await asyncio.to_thread(check_gateway, profile.openai, profile.anthropic, usable_key)
                except ProfileError as exc:
                    raise Invalid(f"{name}: {exc}") from None
            for agent, used in self.settings.agent_profiles.items():
                engine = self.settings.engines.get(agent)
                if used == new_id and engine and not profile.url_for(engine.gateway):
                    raise Conflict(f"{engine.name} runs on it: keep its address, or move {engine.name} to another profile first")
            profiles[new_id] = profile
            write_profiles(path, profiles, self.settings.agent_profiles)
            if key:
                set_key(profile.key_file, profile.key, key)
            self.settings.profiles.clear()
            self.settings.profiles.update(profiles)
            self.gateways.forget(new_id)
        for agent, used in list(self.settings.agent_profiles.items()):
            if used == new_id:
                await self._restart_agent(agent)
        if new_id in self.settings.agent_profiles.values():
            await self.sync_claude_cli()
        return next(p for p in self.profiles()["profiles"] if p["id"] == new_id)

    async def delete_profile(self, profile_id: str) -> None:
        path = self.settings.profiles_file
        if path is None:
            raise Conflict("Profiles are not managed from the app on this server")
        async with self.profiles_lock:
            profiles = dict(self.settings.profiles)
            profile = profiles.pop(profile_id, None)
            if profile is None:
                raise NotFound("no such profile")
            users = [self._engine_name(a) for a, p in self.settings.agent_profiles.items() if p == profile_id]
            if users:
                raise Conflict(f"{' and '.join(users)} run on it: move them to another profile first (Settings > Agents)")
            write_profiles(path, profiles, self.settings.agent_profiles)
            if profile.key_file == path.parent / "keys.env" and not any(p.key == profile.key for p in profiles.values()):
                set_key(profile.key_file, profile.key, None)  # a shared key file (key_file) is left alone
            self.settings.profiles.clear()
            self.settings.profiles.update(profiles)
            self.gateways.forget(profile_id)

    # events

    async def emit(self, session_id: uuid.UUID | None, kind: str, payload: dict[str, Any]) -> int:
        # Serialised so seq values commit in order and long-pollers never skip an event.
        async with self.emit_lock:
            seq = await self.pool.fetchval(
                "insert into events (session_id, kind, payload) values ($1, $2, $3) returning seq",
                session_id,
                kind,
                payload,
            )
        async with self.cond:
            self.last_seq = max(self.last_seq, seq)
            self.cond.notify_all()
        return seq

    async def emit_session(self, session_id: uuid.UUID) -> None:
        """Send the session's state, unless it is the same as the last one sent (the time stamp aside)."""
        try:
            session = await self.get_session(session_id)
        except NotFound:
            return
        same = {k: v for k, v in session.items() if k != "updated_at"}
        if self.last_sent.get(session_id) == same:
            return
        self.last_sent[session_id] = same
        seq = await self.emit(session_id, "session", session)
        # The app only uses a chat's newest snapshot: older ones are dead weight (most of the database).
        await self.pool.execute(
            "delete from events where session_id = $1 and kind = 'session' and seq < $2", session_id, seq
        )

    async def _replied(self, session_id: uuid.UUID, seq: int) -> None:
        """A finished reply (its turn_end event): the chat shows as unread until the owner has seen that event."""
        await self.pool.execute("update sessions set reply_seq = greatest(reply_seq, $2) where id = $1", session_id, seq)

    async def mark_read(self, session_id: uuid.UUID, seq: int | None = None) -> dict[str, Any]:
        """The owner has seen the chat up to event `seq` (everything when not given). Only ever moves forward,
        and never past the chat's newest event, so a later reply still shows as unread."""
        row = await self.pool.fetchrow(
            """update sessions set read_seq = greatest(read_seq, least(coalesce($2, reply_seq), reply_seq))
               where id = $1 returning id""",
            session_id, seq,
        )
        if row is None:
            raise NotFound("session not found")
        await self.emit_session(session_id)
        return await self.get_session(session_id)

    async def mark_unread(self, session_id: uuid.UUID) -> dict[str, Any]:
        """Back to unread: the newest reply counts as not seen (a chat with no reply yet stays read)."""
        row = await self.pool.fetchrow(
            """update sessions set read_seq = case when reply_seq > 0 then least(read_seq, reply_seq - 1) else read_seq end
               where id = $1 returning id""",
            session_id,
        )
        if row is None:
            raise NotFound("session not found")
        await self.emit_session(session_id)
        return await self.get_session(session_id)

    async def events(self, after: int, session_id: uuid.UUID | None = None, limit: int = 1000) -> list[dict[str, Any]]:
        if session_id is None:
            rows = await self.pool.fetch("select * from events where seq > $1 order by seq limit $2", after, limit)
        else:
            rows = await self.pool.fetch(
                "select * from events where session_id = $1 and seq > $2 order by seq limit $3", session_id, after, limit
            )
        return [db.event_json(r) for r in rows]

    async def wait_events(self, after: int, timeout: float, session_id: uuid.UUID | None = None) -> list[dict[str, Any]]:
        loop = asyncio.get_running_loop()
        deadline = loop.time() + timeout
        while True:
            watermark = self.last_seq
            found = await self.events(after, session_id)
            remaining = deadline - loop.time()
            if found or remaining <= 0:
                return found
            async with self.cond:
                try:
                    await asyncio.wait_for(self.cond.wait_for(lambda: self.last_seq > watermark), remaining)
                except TimeoutError:
                    return []

    # sessions

    async def list_sessions(self, archived: bool = False) -> list[dict[str, Any]]:
        rows = await self.pool.fetch(
            f"""select {db.SESSION_COLUMNS},
                   (select count(*) from approvals a where a.session_id = s.id and a.status = 'pending') as pending
                from sessions s where archived = $1
                order by pinned desc, updated_at desc""",
            archived,
        )
        return [self._with_runtime(db.session_json(r, r["pending"])) for r in rows]

    def _with_runtime(self, session: dict[str, Any]) -> dict[str, Any]:
        """Adds what only the running process knows: the browser view, and whether the running turn has browsed."""
        rt = self.runtimes.get(uuid.UUID(session["id"]))
        window = self._manager_window(session["engine"]) if session["manager"] else self.windows.get(session["engine"])
        session["usage"] = context.shown(session["usage"], window)
        session["actions"] = self.owner_actions(uuid.UUID(session["id"]))
        session["browser_in_turn"] = bool(rt and rt.running and rt.turn_tabs)  # apps before 0.46
        session["browser_view"] = (
            {**rt.view, "live": bool(rt.running and rt.view_used and session["status"] == "running")}
            if rt and rt.view else None
        )
        return session

    async def get_session(self, session_id: uuid.UUID) -> dict[str, Any]:
        row = await self.pool.fetchrow(
            f"""select {db.SESSION_COLUMNS},
                   (select count(*) from approvals a where a.session_id = s.id and a.status = 'pending') as pending
                from sessions s where id = $1""",
            session_id,
        )
        if row is None:
            raise NotFound("session not found")
        return self._with_runtime(db.session_json(row, row["pending"]))

    async def create_session(
        self,
        text: str,
        engine: str | None = None,
        mode: str | None = None,
        auto_approve: bool = False,
        config: dict[str, str] | None = None,
        attachments: list[str] | None = None,
        tabs: list[dict[str, Any]] | None = None,
        client_id: str | None = None,
        chats: list[dict[str, Any]] | None = None,
        parent_id: uuid.UUID | None = None,
        returns: bool = False,
        title: str | None = None,
        told: bool = True,
    ) -> dict[str, Any]:
        """A new chat; with `parent_id` a side session of that chat (a sub-agent with `returns`).

        A side session gets its parent attached to its first message. Its parent hears of it before its own next
        prompt (`told`; a sent proposal tells it itself) and shows it in its timeline.
        """
        if attachments:
            for upload_id in attachments:
                if not (self.attachments.incoming / f"{upload_id}.json").is_file():
                    raise NotFound(f"unknown upload {upload_id}")
        if parent_id:
            await self.get_session(parent_id)
            if not any(str((c.get("id") if isinstance(c, dict) else c)) == str(parent_id) for c in chats or []):
                chats = [{"id": str(parent_id)}, *(chats or [])]
                text = refs.shift_chats(text, 1)
        session_id = await self._insert_session(
            (title or "").strip()[:200] or _first_line(refs.strip(text), TITLE_MAX) or self._upload_name(attachments)
            or "New task",
            engine, mode, auto_approve, config, title_locked=bool((title or "").strip()),
        )
        if parent_id:
            # It starts in its parent's project.
            await self.pool.execute(
                """update sessions set parent_id = $2, returns = $3, project_id = (
                       select p.id from sessions s join projects p on p.id = s.project_id and p.deleted_at is null
                       where s.id = $2) where id = $1""", session_id, parent_id, returns
            )
        await self.send(session_id, text, attachments, tabs=tabs, client_id=client_id, chats=chats)
        session = await self.get_session(session_id)
        if parent_id:
            what = "sub-agent" if returns else "side session"
            await self.emit(parent_id, "link", {"kind": "subagent" if returns else "side", "chat_id": str(session_id),
                                               "title": session["title"], "returns": returns})
            if told:
                follow = ("each reply it finishes comes back to this chat" if returns else
                          f"nothing comes back; read it when the owner asks, with `krewd chat history {_short(session_id)}`")
                await self._add_carry(parent_id, f"Krewd note: the owner started a {what} of this chat, "
                                                 f"\"{session['title']}\" (Krewd chat {session_id}); {follow}.")
            await self.emit_session(parent_id)
        return session

    async def _insert_session(
        self, title: str, engine: str | None, mode: str | None, auto_approve: bool, config: dict[str, str] | None,
        title_locked: bool = False, run_chat: bool = False, session_id: uuid.UUID | None = None,
    ) -> uuid.UUID:
        engine = engine or self.settings.default_engine
        if engine not in self.settings.engines:
            raise NotFound(f"unknown engine {engine}")
        session_id = session_id or uuid.uuid4()
        # The agent's last listed options with this chat's picks as their values: until its agent session opens, the
        # chat shows what was picked, not the agent's defaults. Every pick is kept (another model may offer a level
        # this list does not have); the agent's session decides when it opens.
        listed = (self.engine_info.get(engine) or {}).get("config_options")
        if listed:
            listed = rebase_config(listed, config or {}, mode)[0]
        await self.pool.execute(
            """insert into sessions (id, engine, title, title_locked, mode, auto_approve, config_wanted, agent,
                   config_options, commands, run_chat)
               values ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11)""",
            session_id,
            engine,
            title,
            title_locked,
            mode,
            auto_approve,
            config or {},
            (self.engine_info.get(engine) or {}).get("agent"),
            listed,
            (self.engine_info.get(engine) or {}).get("commands"),
            run_chat,
        )
        return session_id

    def _upload_name(self, upload_ids: list[str] | None) -> str | None:
        for upload_id in upload_ids or []:
            meta = self.attachments.incoming / f"{upload_id}.json"
            if meta.is_file():
                return "File: " + json.loads(meta.read_text())["name"]
        return None

    async def update_session(self, session_id: uuid.UUID, changes: dict[str, Any]) -> dict[str, Any]:
        await self.get_session(session_id)
        if "project" in changes or "project_id" in changes:
            await self.set_chat_project(session_id, changes.get("project_id"), changes.get("project"))
        if "title" in changes:
            await self.pool.execute(
                "update sessions set title = $2, title_locked = true where id = $1", session_id, changes["title"]
            )
        for column in ("auto_approve", "pinned", "archived"):
            if column in changes:
                await self.pool.execute(f"update sessions set {column} = $2 where id = $1", session_id, changes[column])
        if "returns" in changes:
            # Sub-agent or side session: whether replies finished from now on go back to the parent.
            row = await self.pool.fetchrow(
                "update sessions set returns = $2 where id = $1 and parent_id is not null returning parent_id",
                session_id, changes["returns"],
            )
            if row is None:
                raise Conflict("only a side session has a parent to send replies to")
            if not changes["returns"]:
                await self.pool.execute(
                    """update messages set return_to = null where session_id = $1 and return_to = $2
                       and returned_at is null""",
                    session_id, row["parent_id"],
                )
            await self.emit_session(row["parent_id"])
        if "mode" in changes:
            # A mode picked through the older modes list replaces any mode pick made as a config option.
            await self.pool.execute(
                """update sessions set mode = $2, config_wanted = config_wanted - coalesce(
                       (select array_agg(o->>'id') from jsonb_array_elements(config_options) o
                        where o->>'category' = 'mode'), '{}'::text[]) where id = $1""",
                session_id,
                changes["mode"],
            )
            rt = self.runtimes.get(session_id)
            proc = self.procs.get(rt.slot) if rt else None
            if rt and proc and proc.alive and rt.agent_session and rt.generation == proc.generation:
                await self._apply_mode(rt, proc, changes["mode"])
        if changes.get("config"):
            await self.pool.execute(
                "update sessions set config_wanted = config_wanted || $2 where id = $1", session_id, changes["config"]
            )
            rt = self.runtimes.get(session_id)
            proc = self.procs.get(rt.slot) if rt else None
            if rt and proc and proc.alive and rt.agent_session and rt.generation == proc.generation:
                # The new picks always; the chat's earlier picks again where a model switch has just reset them.
                wanted = await self.pool.fetchval("select config_wanted from sessions where id = $1", session_id)
                await self._apply_wanted(rt, proc, wanted or {}, force=set(changes["config"]))
            else:
                # No live agent session (idle since a restart, or its agent not started): the pick is sent when the
                # session reopens for its next step. Show it now; otherwise the app keeps the old value and a model
                # pick looks ignored however often it is tapped.
                row = await self.pool.fetchrow(
                    "select config_options, config_wanted, mode from sessions where id = $1", session_id
                )
                if row["config_options"]:
                    options = rebase_config(row["config_options"], row["config_wanted"] or {}, row["mode"])[0]
                    if options != row["config_options"]:
                        await self.pool.execute(
                            "update sessions set config_options = $2 where id = $1", session_id, options
                        )
        if changes.get("auto_approve"):
            # Answer what is already waiting, the same way new requests will be answered.
            for approval_id, (sid, _) in list(self.waiters.items()):
                if sid == session_id:
                    row = await self.pool.fetchrow("select options from approvals where id = $1", approval_id)
                    option = self._auto_option(row["options"])
                    if option:
                        await self.decide(approval_id, option, decided_by="auto")
        await self.emit_session(session_id)
        return await self.get_session(session_id)

    async def delete_session(self, session_id: uuid.UUID, *, remove_files: bool = True) -> set[str]:
        """Delete a task for good: stop its turn, forget its agent session, drop its history and messages.

        Returns the chat's agent sessions; with remove_files=False the caller removes its files (see delete_old_chats)."""
        await self.get_session(session_id)
        self.voice.forget(session_id)
        rt = self.runtimes.pop(session_id, None)
        if rt:
            await self._stop_turn(rt)
            if rt.worker:
                rt.worker.cancel()
                await asyncio.gather(rt.worker, return_exceptions=True)
            if rt.agent_session:
                self.by_agent_session.pop((rt.engine, rt.agent_session), None)
                proc = self.procs.get(rt.slot)
                caps = (proc.capabilities.get("sessionCapabilities") or {}) if proc and proc.alive else {}
                for method in ("delete", "close"):
                    if method in caps:
                        try:
                            await proc.request(f"session/{method}", {"sessionId": rt.agent_session}, timeout=30)
                            break
                        except AcpError:
                            continue
        for tab, owner in list(self.tab_owner.items()):
            if owner == session_id:
                del self.tab_owner[tab]
        ids = await self._agent_sessions(session_id)
        for agent_session in ids:
            self._background(harness.stop_daemon(harness.daemon_name(agent_session)))
        owed = await self.pool.fetch(
            """select id from messages where session_id = $1 and return_to is not null and returned_at is null
               and state <> 'cancelled'""",
            session_id,
        )
        await self._owed_notes([r["id"] for r in owed], "was deleted before it replied")
        await self.pool.execute(
            "update messages set returned_at = now() where return_to = $1 and returned_at is null", session_id
        )
        for p in await self.pool.fetch(
            """update proposals set status = 'void', decided_at = now() where target_id = $1 and status = 'pending'
               returning session_id""",
            session_id,
        ):
            await self._emit_proposals(p["session_id"])
        children = [r["id"] for r in await self.pool.fetch("select id from sessions where parent_id = $1", session_id)]
        card = await self._card_chat_going(session_id)
        made = [r["id"] for r in await self.pool.fetch("select id from board_cards where from_session = $1", session_id)]
        # Events, approvals and messages go with it (on delete cascade).
        await self.pool.execute("delete from sessions where id = $1", session_id)
        await self.waits_changed()  # its waits went with it
        await self._card_chat_gone(card, session_id)
        for made_card in made:
            await self.card_changed(made_card)
        for child in children:
            await self.emit_session(child)
        self.last_sent.pop(session_id, None)
        if remove_files:
            try:
                await self._remove_chat_files({session_id: ids})
            except Exception as exc:  # the chat is gone either way; Storage > Free up space finds what is left
                log.warning("could not remove the files of chat %s: %s", session_id, exc)
        return ids

    # deleting chats by age (Settings > Delete chats)

    _AGE_SCOPES = {"recent": ">=", "older": "<"}

    async def old_chats(self, days: int, scope: str) -> dict[str, Any]:
        """The chats last active in the past `days` days (scope "recent") or before them ("older"), newest first.

        Pinned chats are never in it, nor chats that are working (running, waiting for the owner, or with a
        queued message); those are only counted, so the app can say what stays."""
        if scope not in self._AGE_SCOPES or not 1 <= days <= 3650:
            raise Invalid("days must be 1 to 3650 and scope recent or older")
        rows = await self.pool.fetch(
            f"""select s.id, s.title, s.updated_at, s.pinned, s.archived, {db.ROUTINE_OF} as routine_id,
                   (s.status in ('running', 'waiting')
                    or exists (select 1 from messages m where m.session_id = s.id and m.state in ('queued', 'editing', 'parked'))
                    or exists (select 1 from board_cards c where c.session_id = s.id and c.stage <> 'done')
                    or exists (select 1 from board b where b.session_id = s.id)
                    or exists (select 1 from approvals a where a.session_id = s.id and a.status = 'pending')) as working
                from sessions s
                where s.updated_at {self._AGE_SCOPES[scope]} now() - make_interval(days => $1)
                order by s.updated_at desc""",
            days,
        )
        chats, pinned, working = [], 0, 0
        for r in rows:
            if r["pinned"]:
                pinned += 1
            elif r["working"] or self._busy(r["id"]):
                working += 1
            else:
                chats.append({"id": str(r["id"]), "title": r["title"], "updated_at": r["updated_at"].isoformat(),
                              "archived": r["archived"], "routine_id": str(r["routine_id"]) if r["routine_id"] else None})
        return {"days": days, "scope": scope, "count": len(chats), "chats": chats,
                "kept": {"pinned": pinned, "working": working}}

    async def delete_old_chats(self, days: int, scope: str, ids: list[uuid.UUID]) -> dict[str, Any]:
        """Deletes the chats the owner saw in the preview (`ids`) that still match it: a chat pinned, started
        working or moved out of the range since then stays. Files go in one pass at the end."""
        match = {uuid.UUID(c["id"]) for c in (await self.old_chats(days, scope))["chats"]}
        return await self._delete_chats(ids, match)

    async def delete_archived(self, ids: list[uuid.UUID]) -> dict[str, Any]:
        """Deletes the archived chats the owner saw (`ids`) that are still archived and not working."""
        rows = await self.pool.fetch("select id from sessions where archived and id = any($1::uuid[])", list(set(ids)))
        return await self._delete_chats(ids, {r["id"] for r in rows})

    async def _delete_chats(self, ids: list[uuid.UUID], match: set[uuid.UUID]) -> dict[str, Any]:
        """Deletes the chats in `ids` that are in `match` and not working; files go in one pass at the end."""
        deleted: list[str] = []
        files: dict[uuid.UUID, set[str]] = {}
        for session_id in dict.fromkeys(ids):
            if session_id not in match or self._busy(session_id):
                continue
            try:
                files[session_id] = await self.delete_session(session_id, remove_files=False)
            except NotFound:
                continue
            except Exception:
                log.exception("could not delete chat %s", session_id)
                continue
            deleted.append(str(session_id))
        try:
            await self._remove_chat_files(files)
        except Exception as exc:
            log.warning("could not remove the files of %d deleted chats: %s", len(files), exc)
        return {"deleted": deleted, "count": len(deleted), "skipped": len(set(ids)) - len(deleted)}

    # storage

    async def _agent_sessions(self, session_id: uuid.UUID) -> set[str]:
        rows = await self.pool.fetch(
            """select agent_session from sessions where id = $1 and agent_session is not null
               union select agent_session from session_agents where session_id = $1 and agent_session is not null""",
            session_id,
        )
        return {r["agent_session"] for r in rows}

    async def _remove_chat_files(self, chats: dict[uuid.UUID, set[str]]) -> int:
        """Deleted chats' attachments, tool images and agent transcripts (none of them is used again)."""
        if not chats:
            return 0
        gone = {str(c)[:8] for c in chats}
        agent_sessions = set().union(*chats.values())
        async with self.storage_lock:
            return await asyncio.to_thread(self._remove_chat_files_sync, gone, agent_sessions,
                                           await self._known_prefixes(), await self._used_agent_sessions())

    def _remove_chat_files_sync(self, gone: set[str], agent_sessions: set[str], prefixes: set[str], used: set[str]) -> int:
        freed = 0
        gone = gone - prefixes  # another chat whose id starts the same way keeps the files
        if gone:
            for folder in (self.attachments.root, self.tool_images.root):
                for prefix, items in store.files_by_prefix(folder).items():
                    if prefix in gone:
                        for path, size in items:
                            path.unlink(missing_ok=True)
                            freed += size
        if agent_sessions - used:
            found = self.transcripts.scan()
            for agent_session in agent_sessions - used:
                if agent_session in found:
                    freed += self.transcripts.remove(found[agent_session])
        return freed

    async def _known_prefixes(self) -> set[str]:
        return {str(r["id"])[:8] for r in await self.pool.fetch(
            "select id from sessions union select id from board_cards")}

    async def _used_agent_sessions(self) -> set[str]:
        rows = await self.pool.fetch(
            """select agent_session from sessions where agent_session is not null
               union select agent_session from session_agents where agent_session is not null"""
        )
        return {r["agent_session"] for r in rows}

    # Repeated rows, counted in one pass (window functions; a correlated subquery per row took minutes on a big
    # history): every `session` row but a chat's newest, and every copy of a tool call but its newest.
    _REPEATS = """
        select session_id, count(*) as n, coalesce(sum(size), 0) as bytes from (
            select session_id, pg_column_size(payload) as size, seq < max(seq) over (partition by session_id) as stale
            from events where kind = 'session'
            union all
            select session_id, pg_column_size(payload), seq < max(seq) over (partition by session_id, payload->>'tool_call_id')
            from events where kind = 'tool' and payload ? 'tool_call_id'
        ) e where stale group by session_id"""

    async def storage_report(self) -> dict[str, Any]:
        """What each chat takes, and what can go without touching any chat an agent can still resume."""
        async with self.storage_lock:
            sessions = await self.pool.fetch(
                f"""select s.id, s.title, s.engine, s.status, s.pinned, s.archived, s.updated_at,
                          {db.ROUTINE_OF} as routine_id,
                          coalesce(e.n, 0) as events, coalesce(e.bytes, 0) as event_bytes
                   from sessions s left join (select session_id, count(*) as n, sum(pg_column_size(payload)) as bytes
                                              from events group by session_id) e on e.session_id = s.id"""
            )
            repeats = {r["session_id"]: r for r in await self.pool.fetch(self._REPEATS)}
            links = await self.pool.fetch(
                """select id as session_id, agent_session from sessions where agent_session is not null
                   union select session_id, agent_session from session_agents where agent_session is not null"""
            )
            database = await self.pool.fetchval("select pg_database_size(current_database())")
            scan = await asyncio.to_thread(self._scan_files)
        attachments, images, transcripts = scan
        by_chat: dict[uuid.UUID, set[str]] = {}
        for link in links:
            by_chat.setdefault(link["session_id"], set()).add(link["agent_session"])
        prefixes = {str(r["id"])[:8] for r in sessions}
        chats = []
        for r in sessions:
            prefix = str(r["id"])[:8]
            att = attachments.get(prefix, [])
            img = images.get(prefix, [])
            mine = [transcripts[a] for a in by_chat.get(r["id"], set()) if a in transcripts]
            rep = repeats.get(r["id"])
            chat = {
                "id": str(r["id"]), "title": r["title"], "engine": r["engine"], "status": r["status"],
                "pinned": r["pinned"], "archived": r["archived"], "routine_id": str(r["routine_id"]) if r["routine_id"] else None,
                "updated_at": r["updated_at"].isoformat(),
                "history": {"bytes": int(r["event_bytes"]), "events": r["events"],
                            "repeats_bytes": int(rep["bytes"]) if rep else 0, "repeats": rep["n"] if rep else 0},
                "attachments": {"bytes": sum(s for _, s in att), "count": len(att)},
                "tool_images": {"bytes": sum(s for _, s in img), "count": len(img)},
                "transcript": {"bytes": sum(t.bytes for t in mine), "count": len(mine)},
            }
            chat["bytes"] = sum(chat[k]["bytes"] for k in ("history", "attachments", "tool_images", "transcript"))
            chats.append(chat)
        chats.sort(key=lambda c: c["bytes"], reverse=True)
        used = {a for links_ in by_chat.values() for a in links_}
        cutoff = time.time() - store.FILE_QUIET_SECONDS
        loose_files = [(p, s) for group in (attachments, images) for pre, items in group.items() if pre not in prefixes
                       for p, s in items if _mtime(p) < cutoff]
        now = time.time()
        loose_transcripts = [t for a, t in transcripts.items() if t.krewd and a not in used and store.quiet(t, now)]
        return {
            "database_bytes": database,
            "chats": chats,
            "total_bytes": sum(c["bytes"] for c in chats),
            "reclaimable": {
                "repeats_bytes": sum(c["history"]["repeats_bytes"] for c in chats),
                "loose_files": {"bytes": sum(s for _, s in loose_files), "count": len(loose_files)},
                "loose_transcripts": {"bytes": sum(t.bytes for t in loose_transcripts), "count": len(loose_transcripts)},
            },
        }

    def _scan_files(self):
        return (store.files_by_prefix(self.attachments.root), store.files_by_prefix(self.tool_images.root),
                self.transcripts.scan())

    async def _drop_repeats(self, session_ids: list[uuid.UUID]) -> int:
        """Old copies of each chat's state and of each tool call; every tool call keeps its place with its last copy."""
        if not session_ids:
            return 0
        async with self.emit_lock:
            async with self.pool.acquire() as conn, conn.transaction():
                freed = await conn.fetchval(
                    """select coalesce(sum(size), 0) from (
                         select pg_column_size(payload) as size, seq < max(seq) over (partition by session_id) as gone
                         from events where session_id = any($1::uuid[]) and kind = 'session'
                         union all
                         select pg_column_size(payload), seq > min(seq) over (partition by session_id, payload->>'tool_call_id')
                         from events where session_id = any($1::uuid[]) and kind = 'tool' and payload ? 'tool_call_id'
                       ) e where gone""",
                    session_ids,
                )
                await conn.execute(
                    """delete from events e using (select session_id, max(seq) as last from events
                                                    where session_id = any($1::uuid[]) and kind = 'session' group by 1) g
                       where e.session_id = g.session_id and e.kind = 'session' and e.seq < g.last""",
                    session_ids,
                )
                await conn.execute(
                    """with g as (select session_id, payload->>'tool_call_id' as tid, min(seq) as first, max(seq) as last
                                  from events where session_id = any($1::uuid[]) and kind = 'tool' and payload ? 'tool_call_id'
                                  group by 1, 2 having count(*) > 1)
                       update events e set payload = l.payload from g join events l on l.seq = g.last
                       where e.seq = g.first""",
                    session_ids,
                )
                await conn.execute(
                    """delete from events e using (select session_id, payload->>'tool_call_id' as tid, min(seq) as first
                                                    from events where session_id = any($1::uuid[]) and kind = 'tool'
                                                    and payload ? 'tool_call_id' group by 1, 2) g
                       where e.session_id = g.session_id and e.kind = 'tool' and e.payload->>'tool_call_id' = g.tid
                       and e.seq > g.first""",
                    session_ids,
                )
        return int(freed)

    async def _vacuum(self) -> None:
        """Give the freed table space back to the disk (a short lock; Krewd's role owns its tables)."""
        try:
            async with self.emit_lock:
                await self.pool.execute("vacuum full events")
        except asyncpg.PostgresError as exc:
            log.warning("could not vacuum events: %s", exc)

    async def _idle_chats(self) -> list[uuid.UUID]:
        rows = await self.pool.fetch(
            """select id from sessions s where status not in ('running', 'waiting')
               and not exists (select 1 from messages m where m.session_id = s.id and m.state in ('queued', 'editing', 'parked'))"""
        )
        return [r["id"] for r in rows if not self._busy(r["id"])]

    def _busy(self, session_id: uuid.UUID) -> bool:
        rt = self.runtimes.get(session_id)
        return bool(rt and rt.running)

    async def clean_storage(self) -> dict[str, Any]:
        """Frees what no chat needs: repeated history rows (idle chats), files of deleted chats, and transcripts
        Krewd's agents left behind for sessions no chat uses. Live chats stay resumable."""
        repeats = 0
        for chat in await self._idle_chats():  # one chat at a time, so live updates only ever wait a moment
            if not self._busy(chat):
                repeats += await self._drop_repeats([chat])
        freed = {"repeats_bytes": repeats}
        async with self.storage_lock:
            prefixes, used = await self._known_prefixes(), await self._used_agent_sessions()
            freed.update(await asyncio.to_thread(self._clean_files_sync, prefixes, used))
        await self._vacuum()
        freed["bytes"] = sum(freed.values())
        return freed

    def _clean_files_sync(self, prefixes: set[str], used: set[str]) -> dict[str, int]:
        files = 0
        for folder in (self.attachments.root, self.tool_images.root):
            for prefix, items in store.files_by_prefix(folder, settled=True).items():
                if prefix in prefixes:
                    continue
                for path, size in items:
                    path.unlink(missing_ok=True)
                    files += size
        transcripts = 0
        now = time.time()
        for agent_session, t in self.transcripts.scan().items():
            if t.krewd and agent_session not in used and store.quiet(t, now):
                transcripts += self.transcripts.remove(t)
        return {"files_bytes": files, "transcripts_bytes": transcripts}

    async def trim_session(self, session_id: uuid.UUID) -> dict[str, Any]:
        """Shrink a chat's history in Krewd only: repeated rows go, tool calls keep a short input and output,
        tool images are removed. Messages, attachments and the agent's own session stay, so it resumes as before."""
        session = await self.get_session(session_id)
        if session["status"] in ("running", "waiting") or self._busy(session_id):
            raise Conflict("this chat is working; trim it when it is done")
        if (rt := self.runtimes.get(session_id)) is not None:
            rt.forget_tools()
        freed = await self._drop_repeats([session_id])
        before = await self.pool.fetchval(
            "select coalesce(sum(pg_column_size(payload)), 0) from events where session_id = $1 and kind = 'tool'", session_id
        )
        async with self.emit_lock:
            rows = await self.pool.fetch("select seq, payload from events where session_id = $1 and kind = 'tool'", session_id)
            for r in rows:
                p = dict(r["payload"])
                changed = False
                for key in ("input", "output"):
                    if isinstance(p.get(key), str) and len(p[key]) > store.TRIM_CLIP:
                        p[key] = _clip(p[key], store.TRIM_CLIP).replace("more characters)", "more characters, trimmed)")
                        changed = True
                if p.pop("images", None):
                    changed = True
                if p.get("diffs"):
                    p["diffs"], cut = file_diffs.trim(p["diffs"], store.TRIM_CLIP)
                    changed = changed or cut
                if changed:
                    await self.pool.execute("update events set payload = $2 where seq = $1", r["seq"], p)
        after = await self.pool.fetchval(
            "select coalesce(sum(pg_column_size(payload)), 0) from events where session_id = $1 and kind = 'tool'", session_id
        )
        prefix = str(session_id)[:8]
        images = 0
        shared = await self.pool.fetchval(
            "select count(*) from sessions where id <> $1 and left(id::text, 8) = $2", session_id, prefix
        )
        if not shared:  # another chat whose id starts the same way keeps its images
            for path, size in store.files_by_prefix(self.tool_images.root).get(prefix, []):
                path.unlink(missing_ok=True)
                images += size
        await self._vacuum()
        result = {"repeats_bytes": freed, "tools_bytes": max(0, int(before) - int(after)), "images_bytes": images}
        result["bytes"] = sum(result.values())
        return result

    async def send(
        self,
        session_id: uuid.UUID,
        text: str,
        attachments: list[str] | None = None,
        tabs: list[dict[str, Any]] | None = None,
        delivery: str | None = None,
        client_id: str | None = None,
        purpose: str | None = None,
        meta: dict[str, Any] | None = None,
        message_id: uuid.UUID | None = None,
        preview: str | None = None,
        chats: list[dict[str, Any]] | None = None,
        return_to: uuid.UUID | None = None,
        notes: list[dict[str, Any]] | None = None,
        park: bool = False,
        when: str | None = None,
        files: list[dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        """Store a message, then deliver it: steer it into the running turn, queue it, or interrupt and send.

        `park`: it waits (state 'parked') until the board starts the chat's card. `when`, for a message to a card that
        is not in progress: "now" or "free" (board.py, _card_message). `files`: files Krewd already has
        for this chat (a card's), named in `attachments` by their path.

        Without a delivery choice it steers where the engine supports steering, else it queues.
        A repeated client_id returns the stored message instead of sending it twice.
        `chats` are Krewd chats attached with @. `return_to` is a chat owed the reply of the turn this message runs
        in; in a sub-agent (a chat with a parent and `returns` on) every message but Krewd's own owes its parent one.
        """
        rt = await self._runtime(session_id)
        if client_id:
            row = await self.pool.fetchrow(
                "select * from messages where session_id = $1 and client_id = $2", session_id, client_id
            )
            if row:
                return db.message_json(row)
        if purpose is None and not park:
            park = await self._card_message(rt, when)  # a card that is not in progress goes on, or waits its turn
        text, files, tabs, chats, notes = await self._content(session_id, text, attachments, tabs, chats, notes, has=files)
        if notes:  # kept with the message; the prompt puts them in front of its text
            meta = {**(meta or {}), "notes": notes}
        if return_to is None and purpose not in NO_RETURN and int((meta or {}).get("hops") or 0) < MAX_HOPS:
            link = await self.pool.fetchrow("select parent_id, returns from sessions where id = $1", session_id)
            if link and link["returns"] and link["parent_id"]:
                return_to = link["parent_id"]
        wanted = delivery or ("steer" if self.can_steer(rt.engine) else "queue")
        if wanted == "steer" and not rt.running:
            wanted = "queue"  # nothing to steer into: it simply starts the next turn
        if park:
            wanted = "queue"
        message_id = message_id or uuid.uuid4()
        try:
            await self.pool.execute(
                """insert into messages (id, session_id, client_id, text, attachments, tabs, delivery, priority,
                       purpose, meta, chats, return_to, state)
                   values ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)""",
                message_id, session_id, client_id, text, files, tabs, wanted, 0 if wanted == "interrupt" else 1,
                purpose, meta, chats, return_to, "parked" if park else "queued",
            )
        except asyncpg.UniqueViolationError:
            row = await self.pool.fetchrow(
                "select * from messages where session_id = $1 and client_id = $2", session_id, client_id
            )
            return db.message_json(row)
        # waits: queued behind a running turn, so the apps show it above the composer until it is sent (a steer,
        # an interrupt or a message to an idle chat goes straight into the chat).
        payload: dict[str, Any] = {"text": text, "message_id": str(message_id), "delivery": wanted,
                                   "waits": park or (wanted == "queue" and rt.running)}
        if files:
            payload["attachments"] = files
        if tabs:
            payload["tabs"] = tabs
        if chats:
            payload["chats"] = chats
        if notes:
            payload["notes"] = notes
        if return_to:
            payload["return_to"] = str(return_to)
        if client_id:
            payload["client_id"] = client_id
        if purpose:
            payload["purpose"] = purpose
            payload["meta"] = dict(meta or {})
            if purpose in ("board", "manager", "wait") and preview:
                payload["meta"]["title"] = preview  # the apps show Krewd's own prompt folded, by this line
        elif meta and meta.get("voice"):
            payload["meta"] = {"voice": True}  # sent from voice mode: the bubble shows a mic
        seq = await self.emit(session_id, "user", payload)
        await self.pool.execute("update messages set event_seq = $2 where id = $1", message_id, seq)
        noted = (refs.plain(notes[0]["note"], files, chats) or notes[0]["quote"]) if notes else ""
        preview = (preview or refs.plain(text, files, chats) or noted or ", ".join(f["name"] for f in files) or ", ".join(t["title"] or t["url"] for t in tabs)
                   or ", ".join(c["title"] for c in chats))
        await self.pool.execute(
            "update sessions set last_text = $2, updated_at = now(), archived = false where id = $1",
            session_id,
            _first_line(preview, PREVIEW_MAX),
        )
        if wanted == "interrupt" and rt.running:
            await self._stop_turn(rt)
        elif wanted == "steer" and rt.running and self.can_steer(rt.engine):
            await self._steer(rt, message_id)
        if not park:
            self._kick(rt)
        if return_to:
            await self.emit_session(return_to)  # it now waits on this chat
        return db.message_json(await self.pool.fetchrow("select * from messages where id = $1", message_id))

    async def _content(
        self,
        session_id: uuid.UUID,
        text: str,
        attachments: list[str] | None,
        tabs: list[dict[str, Any]] | None,
        chats: list[dict[str, Any]] | None,
        notes: list[dict[str, Any]] | None,
        has: list[dict[str, Any]] | None = None,
    ) -> tuple[str, list[dict[str, Any]], list[dict[str, Any]], list[dict[str, Any]], list[dict[str, Any]]]:
        """A message's text, files, tabs, chats and notes as stored: uploads claimed, refs by their final places.
        [has]: the files the message already holds (an edit), named in `attachments` by their path."""
        mine = {f["path"]: f for f in has or []}
        names = list(dict.fromkeys(attachments or []))
        if len(names) != len(attachments or []):
            raise Invalid("each attachment once")
        try:
            claimed = iter(self.attachments.claim(session_id, [n for n in names if n not in mine]))
        except UnknownUpload as exc:
            raise NotFound(f"unknown upload {exc}") from None
        files = [mine[n] if n in mine else next(claimed) for n in names]
        tabs = [{k: str(t.get(k) or "") for k in ("id", "title", "url")} for t in tabs or []]
        sent_chats = [_uuid_text(c.get("id") if isinstance(c, dict) else c) for c in chats or []]
        chats = await self._chat_refs(session_id, chats)
        kept = {c["id"]: i for i, c in enumerate(chats)}
        places = {i: kept[cid] for i, cid in enumerate(sent_chats) if cid in kept}
        text = refs.remap(text, len(files), places)
        notes = [{**n, "note": refs.remap(n["note"], len(files), places)} for n in _clean_notes(notes)]
        return text, files, tabs, chats, notes

    async def _chat_refs(self, session_id: uuid.UUID, chats: list[dict[str, Any]] | None) -> list[dict[str, Any]]:
        """Chats attached with @, as `{id, title, relation}`: known chats only, not this one, each once."""
        ids: list[uuid.UUID] = []
        for c in chats or []:
            try:
                cid = uuid.UUID(str(c.get("id") if isinstance(c, dict) else c))
            except ValueError:
                continue
            if cid != session_id and cid not in ids:
                ids.append(cid)
        if not ids:
            return []
        rows = await self.pool.fetch("select id, title, parent_id, returns, engine from sessions where id = any($1::uuid[])", ids)
        me = await self.pool.fetchrow("select parent_id from sessions where id = $1", session_id)
        found = {r["id"]: r for r in rows}
        out = []
        for cid in ids:
            r = found.get(cid)
            if r is None:
                continue
            if me and me["parent_id"] == cid:
                relation = "this chat's parent"
            elif r["parent_id"] == session_id:
                relation = "a sub-agent of this chat" if r["returns"] else "a side session of this chat"
            else:
                relation = ""
            out.append({"id": str(cid), "title": r["title"], "relation": relation, "engine": r["engine"]})
        return out

    async def _steer(self, rt: Runtime, message_id: uuid.UUID) -> None:
        async with rt.delivery_lock:
            if rt.running:
                await self._inject(rt, message_id)

    async def _inject(self, rt: Runtime, message_id: uuid.UUID) -> None:
        """Inject a stored message into the running turn. If no turn is running it stays queued."""
        proc = self.procs.get(rt.slot)
        if not (proc and proc.alive and rt.agent_session and rt.generation == proc.generation):
            return
        row = await self.pool.fetchrow(
            "update messages set state = 'steering' where id = $1 and state = 'queued' returning *", message_id
        )
        if row is None:
            return
        outcome = None
        text, carried_rules = await self._voice_text(rt, row["text"], row["meta"])
        try:
            result = await proc.request(
                "_session/steering",
                {
                    "sessionId": rt.agent_session,
                    "prompt": prompt_blocks(
                        _prompt_text(refs.inline(text, row["attachments"], row["chats"]), row["tabs"], row["chats"],
                                     (row["meta"] or {}).get("notes"), row["attachments"]),
                        row["attachments"] or [],
                    ),
                    "_meta": {"steering": {"idleBehavior": "promptRequired"}},
                },
                timeout=30,
            )
            outcome = result.get("outcome")
        except (AcpError, TimeoutError) as exc:
            log.warning("steering failed for %s, queueing instead: %s", rt.id, exc)
        if outcome == "injected":
            if await self._delivered(message_id, "steered", "steering"):
                rt.turn_messages.append(message_id)
        else:  # promptRequired (the turn just ended) or an error: run it as the next prompt
            row = await self.pool.fetchrow(
                "update messages set state = 'queued', delivery = 'queue' where id = $1 and state = 'steering' returning *",
                message_id,
            )
            if row:  # the apps move it from the chat to the messages waiting above the composer
                await self.emit(row["session_id"], "message", db.message_json(row))
            if carried_rules:  # the voice rules this attempt carried did not arrive: the next prompt brings them
                await self.pool.execute("update sessions set voice_rules_for = null where id = $1 and voice_rules_for = $2",
                                        rt.id, rt.agent_session)

    async def _delivered(self, message_id: uuid.UUID, how: str, from_state: str = "queued") -> asyncpg.Record | None:
        row = await self.pool.fetchrow(
            """update messages set state = 'delivered', delivered_how = $2, delivered_at = now()
               where id = $1 and state = $3 returning *""",
            message_id, how, from_state,
        )
        if row:
            await self.emit(row["session_id"], "message", db.message_json(row))
            if (row["meta"] or {}).get("waits"):
                # Hide the wake card on delivery. Keep tracking the retry until its turn settles.
                await self.waits_changed()
        return row

    async def _voice_text(self, rt: Runtime, text: str, meta: dict[str, Any] | None) -> tuple[str, bool]:
        """A message as the agent reads it, and whether it carries Krewd's voice rules: the first message sent from
        voice mode that an agent session gets has them in front (voice.RULES)."""
        if not (meta or {}).get("voice") or not rt.agent_session:
            return text, False
        given = await self.pool.fetchval(
            """update sessions set voice_rules_for = $2 where id = $1 and voice_rules_for is distinct from $2
               returning id""",
            rt.id, rt.agent_session,
        )
        if not given:
            return text, False
        return VOICE_RULES + "\n\n---\n\n" + text, True

    def _kick(self, rt: Runtime) -> None:
        rt.wake.set()
        if rt.worker is None or rt.worker.done():
            rt.worker = asyncio.create_task(self._worker(rt))

    async def withdraw(self, session_id: uuid.UUID, message_id: uuid.UUID) -> dict[str, Any]:
        """Take back one of the owner's queued messages before it runs (the apps' Remove on the queue)."""
        row = await self.pool.fetchrow(
            """update messages set state = 'withdrawn' where id = $1 and session_id = $2 and state in ('queued', 'editing', 'parked')
                   and purpose is null returning *""",
            message_id, session_id,
        )
        if row is None:
            raise Conflict("That message is no longer waiting: it has been sent or stopped")
        await self.emit(session_id, "message", db.message_json(row))
        await self._owed_notes([row["id"]], "was taken back by the owner before it was sent")
        await self._card_message_gone(session_id)
        return db.message_json(row)

    # Editing a queued message in its place: `hold` keeps it from the agent (state 'editing') until the owner saves
    # (`edit_message`) or cancels (`release`). The turn may end meanwhile: the other messages go, this one stays held,
    # also over a restart, so a half-edited message is never sent. It keeps its created_at, so its place too.

    async def _own_message(self, session_id: uuid.UUID, message_id: uuid.UUID) -> asyncpg.Record:
        row = await self.pool.fetchrow(
            "select * from messages where id = $1 and session_id = $2 and purpose is null", message_id, session_id
        )
        if row is None:
            raise NotFound("message not found")
        return row

    async def hold(self, session_id: uuid.UUID, message_id: uuid.UUID) -> dict[str, Any]:
        """The owner edits a queued message: it waits for them. Held already (another device): the same answer."""
        row = await self.pool.fetchrow(
            """update messages set state = 'editing' where id = $1 and session_id = $2 and state in ('queued', 'parked')
                   and purpose is null returning *""",
            message_id, session_id,
        )
        if row is None:
            row = await self._own_message(session_id, message_id)
            if row["state"] != "editing":
                raise Conflict("That message is no longer waiting: it has been sent or stopped")
            return db.message_json(row)
        await self.emit(session_id, "message", db.message_json(row))
        return db.message_json(row)

    async def edit_message(
        self,
        session_id: uuid.UUID,
        message_id: uuid.UUID,
        text: str,
        attachments: list[str] | None = None,
        tabs: list[dict[str, Any]] | None = None,
        chats: list[dict[str, Any]] | None = None,
        notes: list[dict[str, Any]] | None = None,
        delivery: str | None = None,
        client_id: str | None = None,
    ) -> dict[str, Any]:
        """Save an edited message and put it back in the queue, in its place. `attachments` holds new upload ids and,
        by their path, the files it already has that stay. The same client_id again (its answer was lost) changes nothing."""
        row = await self._own_message(session_id, message_id)
        if client_id and (row["meta"] or {}).get("edit") == client_id:
            if row["state"] == "editing":  # saved, but Krewd stopped before it was back in the queue
                return await self._requeue(row, delivery)
            return db.message_json(row)
        if row["state"] in ("queued", "parked"):
            await self.hold(session_id, message_id)
        elif row["state"] != "editing":
            raise Conflict("That message is no longer waiting: it has been sent or stopped")
        text, files, tabs, chats, notes = await self._content(
            session_id, text, attachments, tabs, chats, notes, has=row["attachments"])
        meta = {k: v for k, v in (row["meta"] or {}).items() if k not in ("notes", "edit")}
        if notes:
            meta["notes"] = notes
        if client_id:
            meta["edit"] = client_id
        content = {"text": text, "attachments": files, "tabs": tabs, "chats": chats, "notes": notes, "edited": True}
        async with self.pool.acquire() as conn, conn.transaction():
            row = await conn.fetchrow(
                """update messages set text = $2, attachments = $3, tabs = $4, chats = $5, meta = $6
                   where id = $1 and state = 'editing' returning *""",
                message_id, text, files, tabs, chats, meta or None,
            )
            if row is None:
                raise Conflict("That message is no longer waiting: it has been sent or stopped")
            # The chat's own record of it too, so a chat opened later (and the transcript) has the edited message.
            await conn.execute("update events set payload = payload || $2 where seq = $1", row["event_seq"], content)
        return await self._requeue(row, delivery, content)

    async def release(self, session_id: uuid.UUID, message_id: uuid.UUID, delivery: str | None = None) -> dict[str, Any]:
        """The edit was cancelled: the message goes on as it was. Nothing to do when it is not held (any more)."""
        row = await self._own_message(session_id, message_id)
        return await self._requeue(row, delivery) if row["state"] == "editing" else db.message_json(row)

    async def restore(self, session_id: uuid.UUID, message_id: uuid.UUID) -> dict[str, Any]:
        """Undo of Remove: a withdrawn message waits again, in its place."""
        row = await self._own_message(session_id, message_id)
        if row["state"] != "withdrawn":
            return db.message_json(row)
        await self.pool.execute("update messages set returned_at = null where id = $1", message_id)  # a reply is owed again
        return await self._requeue(row, None)

    async def _requeue(
        self, row: asyncpg.Record, delivery: str | None, content: dict[str, Any] | None = None
    ) -> dict[str, Any]:
        """A held or withdrawn message back into the queue; with `delivery` "steer" into the running turn, where the
        agent can. [content]: what an edit changed, for the apps."""
        rt = await self._runtime(row["session_id"])
        # The event first: the worker may take the message the moment it is queued, and "delivered" must come after.
        await self.emit(rt.id, "message", {**db.message_json(row), "state": "queued", **({"content": content} if content else {})})
        # Changes to a card that waits for its turn on the board go on waiting.
        waits = await self._card_message(rt, None, resend=True)
        await self.pool.execute("update messages set state = $3 where id = $1 and state = $2", row["id"], row["state"],
                                "parked" if waits else "queued")
        if delivery == "steer" and rt.running and self.can_steer(rt.engine):
            await self._steer(rt, row["id"])
        self._kick(rt)
        return db.message_json(await self.pool.fetchrow("select * from messages where id = $1", row["id"]))

    async def cancel(self, session_id: uuid.UUID) -> None:
        """Stop: end the running turn and drop the messages still waiting behind it.

        Replies sent back from other chats stay: they are not the owner's messages, and they run next. So does a
        message the owner is editing: it is in their hands, and goes when they save it.
        """
        rt = await self._runtime(session_id)
        dropped = []
        for row in await self.pool.fetch(
            """update messages set state = 'cancelled' where session_id = $1 and state = 'queued'
                   and coalesce(purpose, '') <> 'result' returning *""",
            session_id,
        ):
            dropped.append(row["id"])
            await self.emit(session_id, "message", db.message_json(row))
            await self._run_finished(row["id"], "cancelled", "Stopped before it started.")
            await self._reminder_finished(row["id"], "cancelled", None)
        await self._owed_notes(dropped, "was stopped before it got to the message")
        await self._stop_turn(rt)

    async def _stop_turn(self, rt: Runtime) -> None:
        if rt.running and not rt.agent_turn:
            rt.cancel_requested = True
        for approval_id, (sid, _) in list(self.waiters.items()):
            if sid == rt.id:
                await self._resolve(approval_id, None, "cancelled", "user")
        proc = self.procs.get(rt.slot)
        if proc and proc.alive and rt.agent_session:
            await proc.notify("session/cancel", {"sessionId": rt.agent_session})
        if rt.agent_turn:
            await self._agent_turn_ended(rt, "cancelled")

    # turns the agent starts by itself

    async def _agent_turn_started(self, rt: Runtime) -> None:
        rt.agent_turn, rt.agent_turn_tools = True, set()
        rt.running, rt.cancel_requested = True, False
        rt.assistant_run, rt.assistant_text, rt.earlier_texts = None, "", []
        rt.turn_tabs = set()
        rt.view_used, rt.turn_key = False, None
        rt.last_error = None
        log.info("agent of %s started a turn by itself", rt.id)
        await self._set_status(rt, "running")
        await self.emit(rt.id, "turn_start", {"message_id": None, "by": "agent"})
        await self._board_turn_started(rt, None)

    def _watch_agent_turn(self, rt: Runtime) -> None:
        if rt.agent_turn_watch and not rt.agent_turn_watch.done():
            rt.agent_turn_watch.cancel()
        rt.agent_turn_watch = asyncio.create_task(self._agent_turn_quiet(rt))

    async def _agent_turn_quiet(self, rt: Runtime) -> None:
        try:
            while rt.agent_turn:
                await asyncio.sleep(AGENT_TURN_QUIET)
                busy = [t for t in rt.agent_turn_tools
                        if rt.tools.get(t, {}).get("status") in (None, "pending", "in_progress")]
                if rt.agent_turn and not busy:
                    await self._agent_turn_ended(rt, "end_turn")
        except asyncio.CancelledError:
            pass
        except Exception:
            log.exception("ending the agent's own turn failed for %s", rt.id)

    def _agent_turn_over(self, rt: Runtime) -> None:
        """Forget an agent's own turn without ending it in the chat (a Krewd turn takes over)."""
        rt.agent_turn, rt.agent_turn_tools = False, set()
        watch, rt.agent_turn_watch = rt.agent_turn_watch, None
        if watch and not watch.done() and watch is not asyncio.current_task():
            watch.cancel()

    async def _agent_turn_ended(self, rt: Runtime, stop_reason: str) -> None:
        async with rt.finish_lock:
            if not rt.agent_turn:
                return
            self._agent_turn_over(rt)
            rt.running = False
            await self._finish_turn(rt, stop_reason, by_agent=True)
            rt.wake.set()

    async def say_restarting(self) -> None:
        """Tell every open app that the server stops now, so it can say "Restarting" instead of guessing. Once."""
        if self.restarting:
            return
        self.restarting = True
        await asyncio.gather(*(asyncio.wait_for(send({"type": "restarting"}), SAY_RESTARTING_SECONDS) for send in list(self.live_apps)),
                             return_exceptions=True)  # an app that is gone hears nothing: it sees the connection end

    def restart(self) -> None:
        """Emergency restart from the app: stop every agent process group, then exit.

        systemd starts the server again; startup marks the interrupted turns as errors. The browser is
        a separate unit and is left alone.
        """
        async def go() -> None:
            await self.say_restarting()
            await asyncio.sleep(0.5)  # let the HTTP answer go out
            log.warning("restart requested from the app: stopping agents and exiting")
            groups = [p.pid for p in self.procs.values() if p.pid]
            for sig in (signal.SIGTERM, signal.SIGKILL):
                for pid in groups:
                    try:
                        os.killpg(pid, sig)
                    except (ProcessLookupError, PermissionError):
                        pass
                await asyncio.sleep(2)
            os._exit(3)

        asyncio.create_task(go())

    def tab_busy(self, tab_id: str) -> uuid.UUID | None:
        """The session whose agent is using this tab right now: it last drove the tab and a turn is running."""
        owner = self.tab_owner.get(tab_id)
        rt = self.runtimes.get(owner) if owner else None
        return owner if rt and rt.running else None

    async def _own_tab(self, rt: Runtime, tab: dict[str, Any] | None, tab_id: str) -> None:
        """Record that a session uses a tab (kept across restarts) and, for a page, show it in the chat."""
        previous = self.tab_owner.get(tab_id)
        self.tab_owner[tab_id] = rt.id
        await self.pool.execute(
            """insert into browser_tabs (tab_id, session_id) values ($1, $2)
               on conflict (tab_id) do update set session_id = excluded.session_id, updated_at = now()""",
            tab_id, rt.id,
        )
        if previous is not None and previous != rt.id:
            await self._lose_tab(previous, tab_id)
        if tab is None:
            return
        url = tab.get("url", "")
        if blank_url(url):
            # Nothing to watch (browser-harness starts on a blank tab, often for calls that only read cookies):
            # the tab stays locked, but the chat shows it only once it opens a real page.
            if rt.view and rt.view["tab"] == tab_id:
                rt.view = None
                await self.emit_session(rt.id)
            return
        info = {"id": tab_id, "url": url, "title": tab.get("title") or url}
        # The first use of a tab in a turn is announced even when it is the tab the chat had before: the app
        # shows the picture-in-picture for browser use, not for a tab linked in some earlier turn.
        first_in_turn = rt.running and tab_id not in rt.turn_tabs
        if rt.running:
            rt.turn_tabs.add(tab_id)
        shown = self._use_view(rt, info)
        if rt.browser_tab and rt.browser_tab["id"] == info["id"] and rt.browser_tab["url"] == info["url"]:
            if first_in_turn:
                await self.emit(rt.id, "browser", info)
            if first_in_turn or shown:
                await self.emit_session(rt.id)
            return
        rt.browser_tab = info
        await self.pool.execute("update sessions set browser_tab = $2 where id = $1", rt.id, info)
        await self.emit(rt.id, "browser", info)
        await self.emit_session(rt.id)

    def _use_view(self, rt: Runtime, info: dict[str, Any]) -> bool:
        """The chat's agent used a page: show it live and restart the fold clock. True when `browser_view` changed.

        The view (the picture-in-picture over the chat) is live while the running turn uses the browser, and stays,
        paused, after the turn and while the chat waits for the owner. It folds (goes away) after
        BROWSER_VIEW_IDLE seconds of agent work without the browser (see _fold_views), and when its tab closes,
        goes blank or another chat takes it. Outside a turn nothing new is shown.
        """
        if not rt.running:
            if rt.view and rt.view["tab"] == info["id"] and rt.view["url"] != info["url"]:
                rt.view = {**rt.view, "url": info["url"], "title": info["title"]}
                return True
            return False
        rt.view_idle = 0.0
        rt.view_tools = {t for t, v in rt.tools.items() if v.get("status") in ACTIVE_TOOL}
        if rt.turn_key is None:
            rt.turn_key = uuid.uuid4().hex[:12]
        before = (rt.view, rt.view_used)
        rt.view = {"tab": info["id"], "url": info["url"], "title": info["title"], "key": rt.turn_key}
        rt.view_used = True
        return (rt.view, rt.view_used) != before

    async def _lose_tab(self, session_id: uuid.UUID, tab_id: str) -> None:
        """Another chat took a tab: it is no longer this chat's to show."""
        changed = False
        rt = self.runtimes.get(session_id)
        if rt:
            rt.turn_tabs.discard(tab_id)
            if rt.view and rt.view["tab"] == tab_id:
                rt.view, changed = None, True
            if rt.browser_tab and rt.browser_tab["id"] == tab_id:
                rt.browser_tab = None
        cleared = await self.pool.fetchval(
            "update sessions set browser_tab = null where id = $1 and browser_tab->>'id' = $2 returning id",
            session_id, tab_id,
        )
        if changed or cleared:
            await self.emit_session(session_id)

    async def _fold_views(self, elapsed: float) -> None:
        """Run each chat's fold clock on by `elapsed` seconds and fold the views it ran out on.

        The clock runs only while the agent works: not between turns, not while the chat waits for the owner (an
        approval, a secret, a question), and not while a tool call that used the browser is still running.
        """
        for rt in list(self.runtimes.values()):
            if rt.view is None or not rt.running or rt.waiting or self.owner_waits(rt.id):
                continue
            if any(rt.tools[t].get("status") in ACTIVE_TOOL for t in rt.view_tools if t in rt.tools):
                continue
            rt.view_idle += elapsed
            if rt.view_idle >= BROWSER_VIEW_IDLE:
                rt.view = None
                await self.emit_session(rt.id)

    async def _view_loop(self) -> None:
        while True:
            await asyncio.sleep(BROWSER_VIEW_TICK)
            try:
                await self._fold_views(BROWSER_VIEW_TICK)
            except Exception:
                log.exception("folding browser views failed")

    async def browser_activity(self, tab: dict[str, Any]) -> uuid.UUID | None:
        """A tab opened or navigated without the owner touching it: link it to the session doing that.

        Detected from the browser side, so it works for any engine and for browsing that does not go through
        browser-harness (which claims its tabs, see claim_tab): the one session with a running turn (or, if
        several run, the one in the middle of a tool call) is taken to be the one browsing. A tab another
        running turn holds stays with it.
        """
        busy = self.tab_busy(tab["id"])
        if busy:
            await self._own_tab(self.runtimes[busy], tab, tab["id"])
            return busy
        running = [rt for rt in self.runtimes.values() if rt.running]
        if len(running) > 1:
            running = [rt for rt in running
                       if any(t.get("status") in (None, "pending", "in_progress") for t in rt.tools.values())]
        if len(running) != 1:
            return None
        await self._own_tab(running[0], tab, tab["id"])
        return running[0].id

    async def session_of_agent(self, agent_session: str) -> uuid.UUID | None:
        """The chat an agent session belongs to (its current agent or one it switched from)."""
        for (_, known), session_id in self.by_agent_session.items():
            if known == agent_session:
                return session_id
        return await self.pool.fetchval(
            """select id from sessions where agent_session = $1
               union select session_id from session_agents where agent_session = $1 limit 1""",
            agent_session,
        )

    async def chat_browser(self, session_id: uuid.UUID) -> str | None:
        """The person's browser a chat uses (`krewd browser use`); None: the main one."""
        return await self.pool.fetchval("select browser from sessions where id = $1", session_id)

    async def set_chat_browser(self, session_id: uuid.UUID, name: str | None) -> None:
        """Switch a chat to another browser. Its browser-harness daemons are stopped, so the next call starts one
        on the new browser (a daemon stays connected to the browser it started on)."""
        await self.pool.execute("update sessions set browser = $2 where id = $1", session_id, name)
        running = await asyncio.to_thread(harness.krewd_daemons)
        for agent_session in await self._agent_sessions(session_id):
            if harness.daemon_name(agent_session) in running:
                await harness.stop_daemon(harness.daemon_name(agent_session))

    async def claim_tab(self, agent_session: str, tab_id: str, tab: dict[str, Any] | None) -> dict[str, Any]:
        """An agent's browser-harness is about to use a tab: lock it for the agent's chat.

        `tab` is the page as the browser lists it (None for a target that is not a page, such as an iframe).
        Raises NotFound for an agent session Krewd does not run, and TabTaken when another chat's turn holds it.
        """
        session_id = await self.session_of_agent(agent_session)
        if session_id is None:
            raise NotFound("not an agent session of a Krewd chat")
        busy = self.tab_busy(tab_id)
        if busy and busy != session_id:
            row = await self.pool.fetchrow("select title from sessions where id = $1", busy)
            raise TabTaken(busy, (row["title"] if row else "") or "another chat")
        rt = await self._runtime(session_id)
        await self._own_tab(rt, tab, tab_id)
        return {"session_id": str(session_id), "locked": rt.running}

    async def forget_tabs(self, open_ids: set[str] | None = None, closed: str | None = None) -> None:
        """Drop owners of tabs that closed: one that just closed, or every tab not in the browser's list."""
        gone = {closed} if closed else {t for t in self.tab_owner if open_ids is not None and t not in open_ids}
        if not gone:
            return
        for tab_id in gone:
            self.tab_owner.pop(tab_id, None)
        await self.pool.execute("delete from browser_tabs where tab_id = any($1::text[])", list(gone))
        # Chats that showed a closed tab show nothing (their linked tab is gone, not "reconnecting").
        rows = await self.pool.fetch(
            "update sessions set browser_tab = null where browser_tab->>'id' = any($1::text[]) returning id", list(gone)
        )
        changed = {r["id"] for r in rows}
        for rt in self.runtimes.values():
            rt.turn_tabs -= gone
            if rt.browser_tab and rt.browser_tab["id"] in gone:
                rt.browser_tab = None
            if rt.view and rt.view["tab"] in gone:
                rt.view = None
                changed.add(rt.id)
        for session_id in changed:
            await self.emit_session(session_id)

    def _background(self, coro) -> None:
        task = asyncio.create_task(coro)
        self.probe_tasks.add(task)
        task.add_done_callback(self.probe_tasks.discard)

    HARNESS_IDLE = timedelta(minutes=30)

    async def _sweep_harness_loop(self) -> None:
        while True:
            await asyncio.sleep(600)
            try:
                await self.sweep_harness()
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                log.warning("browser-harness sweep: %s", exc)

    async def sweep_harness(self) -> list[str]:
        """Stop the chat daemons whose chat is gone or has had no running turn for HARNESS_IDLE."""
        names = await asyncio.to_thread(harness.krewd_daemons)
        if not names:
            return []
        rows = await self.pool.fetch(
            """select s.id, s.updated_at, a.agent_session from sessions s
               join (select id as session_id, agent_session from sessions where agent_session is not null
                     union select session_id, agent_session from session_agents where agent_session is not null) a
                 on a.session_id = s.id""",
        )
        quiet_since = datetime.now(UTC) - self.HARNESS_IDLE
        keep = set()
        for row in rows:
            rt = self.runtimes.get(row["id"])
            if (rt and rt.running) or row["updated_at"] > quiet_since:
                keep.add(harness.daemon_name(row["agent_session"]))
        stopped = []
        for name in sorted(names - keep):
            if await harness.stop_daemon(name):
                stopped.append(name)
        return stopped

    # approvals

    async def approvals(self, status: str | None = "pending") -> list[dict[str, Any]]:
        if status:
            rows = await self.pool.fetch("select * from approvals where status = $1 order by created_at", status)
        else:
            rows = await self.pool.fetch("select * from approvals order by created_at desc limit 200")
        return [db.approval_json(r) for r in rows]

    async def decide(self, approval_id: uuid.UUID, option_id: str, decided_by: str = "user") -> dict[str, Any]:
        row = await self.pool.fetchrow("select * from approvals where id = $1", approval_id)
        if row is None:
            raise NotFound("approval not found")
        if row["status"] != "pending" or approval_id not in self.waiters:
            raise Conflict(f"approval is {row['status'] if row['status'] != 'pending' else 'no longer waiting'}")
        option = next((o for o in row["options"] if o.get("optionId") == option_id), None)
        if option is None:
            raise NotFound("unknown option")
        status = "approved" if str(option.get("kind", "")).startswith("allow") else "denied"
        return await self._resolve(approval_id, option_id, status, decided_by)

    async def _resolve(self, approval_id: uuid.UUID, option_id: str | None, status: str, decided_by: str) -> dict[str, Any]:
        row = await self.pool.fetchrow(
            """update approvals set status = $2, option_id = $3, decided_by = $4, decided_at = now()
               where id = $1 returning *""",
            approval_id,
            status,
            option_id,
            decided_by,
        )
        approval = db.approval_json(row)
        await self.emit(row["session_id"], "approval", approval)
        waiter = self.waiters.pop(approval_id, None)
        if waiter and not waiter[1].done():
            waiter[1].set_result(option_id)
        return approval

    @staticmethod
    def _auto_option(options: list[dict[str, Any]]) -> str | None:
        for wanted in ("allow_once", "allow_always"):
            for option in options:
                if option.get("kind") == wanted:
                    return option.get("optionId")
        return None

    # agent processes

    async def _proc(self, slot: str) -> AcpProcess:
        """The agent process of a slot (Runtime.slot), started when there is none."""
        # Both slots share the engine lifecycle lock so a switch cannot miss a starting manager.
        lock = self.proc_locks.setdefault(slot.removesuffix(MANAGER_SLOT), asyncio.Lock())
        async with lock:
            proc = self.procs.get(slot)
            if proc and proc.alive:
                return proc
            engine_id = slot.removesuffix(MANAGER_SLOT)
            engine = self.settings.engines[engine_id]
            env = dict(engine.env)
            # browser-harness loads the Krewd hook from here: a daemon per chat, and tab claims (harness.py).
            env.setdefault("BH_AGENT_WORKSPACE", str(self.harness_workspace))
            profile = self._profile_of(engine)
            try:
                if profile:
                    env.update(await self.gateways.engine_env(engine, profile))
                elif engine.gateway == "codex":
                    account = self.accounts.active(engine_id)
                    await asyncio.to_thread(self.accounts.link, engine, account)
                    env.update(self.accounts.env(engine, account))
            except (ProfileError, AccountError, OSError) as exc:
                raise AcpError(f"Could not start {engine.name}: {exc}") from exc
            if context.has_limit(engine):
                env[context.VARIABLE] = str(self._picked_limit(engine))
                await self._take_window(engine_id)  # Claude's own settings file may have changed since
            if slot != engine_id:
                env.update(context.codex_env(env, self.board["context_limit"]))
            proc = AcpProcess(
                engine_id=slot,
                command=engine.command,
                env=env,
                cwd=self.settings.workdir,
                log_dir=self.settings.state_dir,
                on_notification=partial(self._on_notification, engine_id),
                on_request=partial(self._on_request, engine_id),
                on_exit=self._on_exit,
            )
            try:
                await proc.start()
            except (OSError, AcpError, TimeoutError) as exc:
                await proc.stop()
                raise AcpError(f"Could not start {engine.name}: {exc}") from exc
            except BaseException:  # cancelled while starting: do not leave the process behind
                await asyncio.shield(proc.stop())
                raise
            self.procs[slot] = proc
            log.info("started %s (generation %s)", slot, proc.generation)
            await self._remember_engine(engine_id, agent=proc.init_result.get("agentInfo"), steering=proc.steering)
            return proc

    async def _on_exit(self, proc: AcpProcess) -> None:
        if self.procs.get(proc.engine_id) is proc:
            del self.procs[proc.engine_id]
        if self.closing:
            return
        log.warning("%s agent exited", proc.engine_id)
        for approval_id, (sid, _) in list(self.waiters.items()):
            rt = self.runtimes.get(sid)
            if rt and rt.slot == proc.engine_id:
                await self._resolve(approval_id, None, "expired", "system")

    async def _runtime(self, session_id: uuid.UUID) -> Runtime:
        rt = self.runtimes.get(session_id)
        if rt:
            return rt
        row = await self.pool.fetchrow("select engine, agent_session from sessions where id = $1", session_id)
        if row is None:
            raise NotFound("session not found")
        rt = Runtime(id=session_id, engine=row["engine"], agent_session=row["agent_session"])
        await self._board_runtime(rt)
        self.runtimes[session_id] = rt
        if rt.agent_session:
            self.by_agent_session[(rt.engine, rt.agent_session)] = session_id
        return rt

    async def _ensure_loaded(self, rt: Runtime) -> AcpProcess:
        proc = await self._proc(rt.slot)
        cwd = str(self.settings.workdir)
        reopened = False
        if rt.agent_session is None:
            result = await proc.request("session/new", {"cwd": cwd, "mcpServers": [], **self._session_meta(rt)}, timeout=120)
            rt.agent_session = result["sessionId"]
            rt.generation = proc.generation
            self.by_agent_session[(rt.engine, rt.agent_session)] = rt.id
            modes = result.get("modes") or {}
            options = normalise_config(result.get("configOptions"))
            agent_options = options
            # The chat shows its own picks over the new session's defaults while they are sent below, so the apps
            # never show the agent's default effort or model for a moment and then the pick.
            row = await self.pool.fetchrow("select config_wanted, mode from sessions where id = $1", rt.id)
            shown = rebase_config(options, row["config_wanted"] or {}, row["mode"] or modes.get("currentModeId"))[0]
            await self.pool.execute(
                """update sessions set agent_session = $2, modes = $3, mode = coalesce(mode, $4),
                       config_options = $5, agent = $6 where id = $1""",
                rt.id,
                rt.agent_session,
                modes or None,
                modes.get("currentModeId"),
                shown,
                proc.init_result.get("agentInfo"),
            )
            await self._remember_engine(rt.engine, config_options=options or None, modes=modes or None)
        elif rt.generation != proc.generation:
            params = {"sessionId": rt.agent_session, "cwd": cwd, "mcpServers": [], **self._session_meta(rt)}
            caps = proc.capabilities
            result: dict[str, Any] = {}
            if "resume" in (caps.get("sessionCapabilities") or {}):
                try:
                    result = await proc.request("session/resume", params, timeout=120) or {}
                    reopened = True
                except AcpError as exc:
                    log.warning("session/resume failed, trying session/load: %s", exc)
            if not reopened and caps.get("loadSession"):
                self.suppressed.add(rt.agent_session)
                try:
                    result = await proc.request("session/load", params, timeout=300) or {}
                    reopened = True
                finally:
                    self.suppressed.discard(rt.agent_session)
            if not reopened:
                raise AcpError("This agent cannot reopen the session after a restart. Start a new task.")
            rt.generation = proc.generation
            # What the reopened session offers now (another gateway's models after a switch of profile).
            options = normalise_config(result.get("configOptions"))
            if options:
                # The agent's own current values; picks it still offers are sent again below, the rest dropped.
                wanted = rebase_config(options, await self.pool.fetchval(
                    "select config_wanted from sessions where id = $1", rt.id) or {})[1]
                await self.pool.execute(
                    "update sessions set config_options = $2, config_wanted = $3 where id = $1", rt.id, options, wanted
                )
            agent_options = options or None
        else:
            return proc
        row = await self.pool.fetchrow("select mode, config_wanted, config_options from sessions where id = $1", rt.id)
        if row["mode"]:
            await self._apply_mode(rt, proc, row["mode"])
        # A reopened session may not remember the picks, so they are all sent again; a new one only where it differs.
        wanted = row["config_wanted"] or {}
        await self._apply_wanted(rt, proc, wanted, force=set(wanted) if reopened else set(),
                                 agent_options=agent_options if agent_options is not None else row["config_options"])
        await self.emit_session(rt.id)
        return proc

    async def _apply_wanted(
        self, rt: Runtime, proc: AcpProcess, wanted: dict[str, Any], force: set[str],
        agent_options: list[dict[str, Any]] | None = None,
    ) -> None:
        """Sends a chat's picks to its agent: the model first, then each other pick the agent does not already have
        (ids in `force` always). Each pick is compared with the agent's options as its previous answer left them: a
        model switch can reset other options (claude-agent-acp puts effort back to Default for a model without its
        own effort setting), so one snapshot from before the switch would skip a pick the switch has just undone.
        The options are stored once, at the end, as the agent reports them: the apps go on showing the picks
        meanwhile instead of a default that lasts until the next pick lands."""
        if agent_options is None:
            agent_options = await self.pool.fetchval("select config_options from sessions where id = $1", rt.id)
        agent = [dict(o) for o in agent_options or []]

        def find(config_id: str) -> dict[str, Any] | None:
            return next((o for o in agent if o.get("id") == config_id), None)

        order = sorted(wanted, key=lambda k: (find(k) or {}).get("category") != "model")
        for config_id in order:
            value = wanted[config_id]
            option = find(config_id)
            if config_id not in force and option is not None:
                if option.get("current") == value:
                    continue
                if option.get("options") and not any(c.get("value") == value for c in option["options"]):
                    continue  # not offered now (a level another model has): nothing to send, nothing to report
            ok, reported = await self._apply_config(rt, proc, config_id, value, emit=False, store=False)
            if reported is not None:
                agent = [dict(o) for o in reported]
            elif ok and option is not None:
                option["current"] = value
        await self.pool.execute("update sessions set config_options = $2 where id = $1", rt.id, agent or None)

    async def _apply_mode(self, rt: Runtime, proc: AcpProcess, mode: str) -> None:
        try:
            await proc.request("session/set_mode", {"sessionId": rt.agent_session, "modeId": mode}, timeout=30)
        except AcpError as exc:
            await self.emit(rt.id, "error", {"message": f"Could not switch to mode {mode}: {exc}"})

    async def _apply_config(
        self, rt: Runtime, proc: AcpProcess, config_id: str, value: Any, emit: bool = True, store: bool = True
    ) -> tuple[bool, list[dict[str, Any]] | None]:
        """Sends one pick. Returns whether the agent took it and the options it reported after it (None when it did
        not list them). `store`: write the result to the chat now (else the caller stores its final options)."""
        try:
            result = await proc.request(
                "session/set_config_option",
                {"sessionId": rt.agent_session, "configId": config_id, "value": value},
                timeout=30,
            )
        except AcpError as exc:
            await self.emit(rt.id, "error", {"message": f"Could not set {config_id} to {value}: {exc}"})
            return False, None
        options = normalise_config(result["configOptions"]) if (result or {}).get("configOptions") else None
        if store:
            if options is not None:
                await self.pool.execute("update sessions set config_options = $2 where id = $1", rt.id, options)
            else:
                await self.pool.execute(
                    """update sessions set config_options = (
                           select jsonb_agg(case when o->>'id' = $2 then o || jsonb_build_object('current', $3::jsonb)
                                            else o end)
                           from jsonb_array_elements(config_options) o) where id = $1 and config_options is not null""",
                    rt.id,
                    config_id,
                    value,
                )
        if emit:
            await self.emit_session(rt.id)
        return True, options

    # turns

    async def _worker(self, rt: Runtime) -> None:
        """Runs a session's stored messages one turn at a time, oldest first ("interrupt" ones first)."""
        while True:
            rt.wake.clear()
            row = await self.pool.fetchrow(
                """select id from messages where session_id = $1 and state = 'queued'
                   order by priority, created_at limit 1""",
                rt.id,
            )
            if row is None:
                await rt.wake.wait()
                continue
            message = await self._delivered(row["id"], "started")
            if message is None:
                continue
            if message["purpose"] == "switch":  # no turn: the agent that leaves does nothing for it
                try:
                    await self._switched(rt, message["meta"] or {})
                except Exception:
                    log.exception("switch failed for %s", rt.id)
                continue
            batch = [message]
            if not message["purpose"]:
                batch += await self._queued_with(rt, message)
            async with rt.finish_lock:
                self._agent_turn_over(rt)
                rt.turn_messages.extend(m["id"] for m in batch)
            try:
                text, files, tabs, chats, meta = _merged(batch)
                await self._run_turn(
                    rt, text, files, tabs, message["id"], purpose=message["purpose"], meta=meta, chats=chats,
                )
            except Exception:
                log.exception("turn failed for %s", rt.id)
                rt.running = rt.waiting = False
                await self._set_status(rt, "error")
                if rt.turn_messages:
                    # Includes failures while preparing the prompt. A failed wake must remain retryable.
                    rt.last_error = "Krewd could not finish the turn. Check the chat before retrying."
                    await self.remember_failure(rt, classify("error", rt.last_error), message["purpose"], message["id"])
                    await self._settle_returns(rt, "error", message["purpose"])

    async def _queued_with(self, rt: Runtime, first: asyncpg.Record) -> list[asyncpg.Record]:
        """The owner's other messages queued behind [first] (up to the first one of Krewd's own, such as a routine run
        or a compact): they go together with it as one turn, so several added while a turn ran do not each wait for a
        turn of their own."""
        more = []
        for row in await self.pool.fetch(
            """select id, purpose from messages where session_id = $1 and state = 'queued' and priority = $2
               order by created_at""",
            rt.id, first["priority"],
        ):
            if row["purpose"]:
                break
            delivered = await self._delivered(row["id"], "started")
            if delivered is not None:
                more.append(delivered)
        return more

    async def _set_status(self, rt: Runtime, status: str) -> None:
        rt.waiting = status == "waiting"
        await self.pool.execute("update sessions set status = $2, updated_at = now() where id = $1", rt.id, status)
        await self.emit_session(rt.id)
        if rt.card:
            await self.card_changed(rt.card.id)  # waiting for the owner's OK, or going on

    async def _run_turn(
        self,
        rt: Runtime,
        text: str,
        files: list[dict[str, Any]] | None = None,
        tabs: list[dict[str, Any]] | None = None,
        message_id: uuid.UUID | None = None,
        purpose: str | None = None,
        meta: dict[str, Any] | None = None,
        chats: list[dict[str, Any]] | None = None,
    ) -> None:
        self._agent_turn_over(rt)  # a prompt now: this turn carries on what the agent was doing by itself
        rt.assistant_run, rt.assistant_text, rt.earlier_texts = None, "", []
        rt.running, rt.cancel_requested = True, False
        rt.turn_tabs = set()
        rt.view_used, rt.turn_key = False, None
        rt.last_error = None
        stop_reason = "error"
        usage = None
        carry = None
        try:
            await self._set_status(rt, "running")
            await self.emit(rt.id, "turn_start", {"message_id": str(message_id) if message_id else None})
            await self._board_turn_started(rt, purpose)
            if message_id and purpose == "routine":
                await self._run_started(message_id)
            if message_id and purpose == "reminder":
                await self._reminder_started(message_id)
            if purpose == "routine" and not (meta or {}).get("continued"):
                # A run starts in a fresh agent session (its own new chat, so normally there is none to drop) and
                # without carried text (a switch handover or a compact summary): what runs learn lives in the
                # routine's notes, which every run's prompt carries. A follow-up attempt continues its chat's
                # session instead.
                await self._drop_agent_session(rt)
                await self.emit_session(rt.id)
            fresh = rt.agent_session is None
            proc = await self._ensure_loaded(rt)
            if rt.cancel_requested:
                raise _Cancelled()
            prompt_text = _prompt_text((await self._voice_text(rt, text, meta))[0], tabs, chats, (meta or {}).get("notes"), files)
            if purpose != "compact" and (rules := await self._board_preface(rt, fresh)):
                prompt_text = rules + "\n\n---\n\n" + prompt_text
            if purpose != "compact" and not prompt_text.startswith("/") and (root := root_for(self.settings)):
                prompt_text += f"\n\n(Krewd deliverables folder: {root}/chats/{rt.id}/. Create as needed and save new deliverables only there.)"
            if fresh:
                # A new agent session learns which chat it is, for `krewd chat history` and `krewd side`. At the end,
                # since agents name a chat after the start of its first prompt.
                prompt_text = prompt_text + f"\n\n(This is Krewd chat {rt.id}.)"
            if purpose == "compact" and (meta or {}).get("how") == "native":
                prompt_text = "/compact"
            else:
                carry = await self.pool.fetchval("select carry from sessions where id = $1", rt.id)
                if carry:
                    prompt_text = carry + "\n\n---\n\nThe next message in the chat:\n\n" + prompt_text
            result = await proc.request(
                "session/prompt",
                {"sessionId": rt.agent_session, "prompt": prompt_blocks(prompt_text, files or [])},
            )
            if carry:
                await self.pool.execute("update sessions set carry = null where id = $1", rt.id)
            stop_reason = result.get("stopReason") or "error"
            usage = result.get("usage")
        except _Cancelled:
            stop_reason = "cancelled"
        except Exception as exc:
            if not isinstance(exc, AcpError):
                log.exception("unexpected turn failure for %s", rt.id)
            rt.last_error = str(exc) if isinstance(exc, AcpError) else "The agent could not finish this turn."
        finally:
            rt.running = False
        async with rt.finish_lock:
            await self._finish_turn(rt, stop_reason, message_id, purpose, meta, usage)

    async def _finish_turn(self, rt: Runtime, stop_reason: str, message_id: uuid.UUID | None = None,
                           purpose: str | None = None, meta: dict[str, Any] | None = None,
                           usage: Any = None, *, by_agent: bool = False) -> None:
        """Both prompted and spontaneous turns finish here, including replies and injected wakes."""
        async with rt.delivery_lock:  # finish any in-flight steering acknowledgement first
            rt.waiting = False
        reported = stop_reason
        outcome = classify(stop_reason, rt.last_error, stopped=rt.cancel_requested or by_agent)
        stop_reason = outcome.stop
        rt.last_error = outcome.detail or None
        if rt.last_error:
            await self._flush_text(rt)
            if rt.last_error.strip() not in rt.assistant_text:
                await self.emit(rt.id, "error", {"message": rt.last_error})
        if rt.engine in self.restart_after_turn and not any(r.engine == rt.engine and r.running for r in self.runtimes.values()):
            # Its profile or context limit changed during the turn.
            await self._restart_agent(rt.engine, relist=self.restart_after_turn.pop(rt.engine))
        await self._flush_text(rt)
        preview = _first_line(_plain(rt.assistant_text), PREVIEW_MAX) if rt.assistant_text else None
        await self.pool.execute(
            """update sessions set status = $2, usage = coalesce($3, usage),
                   last_text = coalesce($4, last_text), updated_at = now() where id = $1""",
            rt.id,
            "error" if stop_reason == "error" else "idle",
            rt.usage,
            preview,
        )
        end: dict[str, Any] = {"stop_reason": stop_reason, "usage": usage, "preview": preview}
        end["outcome"] = outcome.kind
        if reported == "cancelled" and (self.closing or self.restarting):
            end["stop_reason"] = reported
        if by_agent:
            end["by"] = "agent"
        handed = shared_files.mentioned("\n\n".join([*rt.earlier_texts, rt.assistant_text]), self.settings.shared)
        if handed:
            end["files"] = handed
        named = await self.named_chats(rt.assistant_text, exclude=rt.id)
        if named:
            end["chats"] = named
        made = await self._cards_made(rt.id)
        if made:
            end["cards"] = made
        end_seq = await self.emit(rt.id, "turn_end", end)
        self._files_turn_ended(rt.id)
        self.look_at_own_waits()
        if purpose not in ("compact", "manager") and stop_reason != "cancelled":
            await self._replied(rt.id, end_seq)
        on_board = await self._board_turn_ended(rt, stop_reason, purpose, preview, made)
        if purpose not in ("routine", "compact", "reminder") and not on_board:
            if stop_reason == "error":
                await self._alert_chat(rt.id, "error", "action", "Stopped: {title}",
                                       with_cards(rt.last_error or "The task stopped with an error", made))
            elif stop_reason != "cancelled":
                await self._alert_chat(rt.id, "finished", "action", "{title}", with_cards(preview or "Finished", made))
        if purpose == "compact":
            await self._compacted(rt, stop_reason, (meta or {}).get("how"))
        if message_id and purpose == "routine":
            status = outcome.job_status
            await self._run_finished(message_id, status, _clip(rt.last_error or rt.assistant_text.strip(), RUN_SUMMARY_MAX) or None)
        if message_id and purpose == "reminder":
            status = outcome.job_status
            await self._reminder_finished(message_id, status, rt.last_error or rt.assistant_text.strip() or None)
        await self.remember_failure(rt, outcome, purpose, message_id)
        await self._settle_returns(rt, stop_reason, purpose)
        await self.emit_session(rt.id)

    # agent -> client

    def _session_for(self, engine_id: str, agent_session: str | None) -> Runtime | None:
        if not agent_session or agent_session in self.suppressed:
            return None
        session_id = self.by_agent_session.get((engine_id, agent_session))
        return self.runtimes.get(session_id) if session_id else None

    async def _on_notification(self, engine_id: str, method: str, params: dict[str, Any]) -> None:
        if method != "session/update":
            return
        rt = self._session_for(engine_id, params.get("sessionId"))
        if rt is None:
            update = params.get("update") or {}
            if update.get("sessionUpdate") == "available_commands_update":
                # From a probe or another session Krewd does not track: still the engine's current list.
                await self._remember_engine(engine_id, commands=db.command_list(update.get("availableCommands")))
            return
        update = params.get("update") or {}
        kind = update.get("sessionUpdate")
        if kind in AGENT_TURN_CONTENT:
            if not rt.running:
                await self._agent_turn_started(rt)
            if rt.agent_turn:
                if kind in ("tool_call", "tool_call_update") and update.get("toolCallId"):
                    rt.agent_turn_tools.add(update["toolCallId"])
                self._watch_agent_turn(rt)
        if kind in ("agent_message_chunk", "agent_thought_chunk"):
            block = update.get("content") or {}
            if block.get("type") == "text" and block.get("text"):
                role = "assistant" if kind == "agent_message_chunk" else "thought"
                await self._text(rt, role, update.get("messageId"), block["text"])
        elif kind in ("tool_call", "tool_call_update"):
            await self._flush_text(rt)
            await self._tool(rt, update)
        elif kind == "plan":
            await self._flush_text(rt)
            await self.emit(rt.id, "plan", {"entries": update.get("entries", [])})
        elif kind == "session_info_update" and update.get("title"):
            await self.pool.execute(
                "update sessions set title = $2 where id = $1 and not title_locked",
                rt.id,
                _first_line(update["title"], TITLE_MAX),
            )
            await self.emit_session(rt.id)
        elif kind == "usage_update":
            usage = {key: update[key] for key in ("used", "size", "cost") if key in update}
            if usage != rt.usage:
                # Saved and sent at once, so the app's context ring moves during a turn, not only at its end.
                rt.usage = usage
                await self.pool.execute("update sessions set usage = $2 where id = $1", rt.id, usage)
                await self.emit_session(rt.id)
            model = _reported_model(update.get("_meta"))
            if model:
                changed = await self.pool.fetchval(
                    "update sessions set model_used = $2 where id = $1 and model_used is distinct from $2 returning id",
                    rt.id,
                    model,
                )
                if changed:
                    await self.emit_session(rt.id)
        elif kind == "available_commands_update":
            commands = db.command_list(update.get("availableCommands"))
            changed = await self.pool.fetchval(
                "update sessions set commands = $2 where id = $1 and commands is distinct from $2 returning id",
                rt.id,
                commands,
            )
            await self._remember_engine(engine_id, commands=commands)
            if changed:
                await self.emit_session(rt.id)
        elif kind == "config_option_update" and update.get("configOptions") is not None:
            options = normalise_config(update["configOptions"])
            await self.pool.execute("update sessions set config_options = $2 where id = $1", rt.id, options)
            await self.emit_session(rt.id)
        elif kind == "current_mode_update" and update.get("currentModeId"):
            await self.pool.execute(
                """update sessions set mode = $2, config_options = (
                       select jsonb_agg(case when o->>'category' = 'mode'
                                        then o || jsonb_build_object('current', $2::text) else o end)
                       from jsonb_array_elements(config_options) o) where id = $1""",
                rt.id,
                update["currentModeId"],
            )
            await self.emit_session(rt.id)

    async def _on_request(self, engine_id: str, method: str, params: dict[str, Any]) -> dict[str, Any]:
        if method != "session/request_permission":
            raise MethodNotFound(method)
        rt = self._session_for(engine_id, params.get("sessionId"))
        if rt is None:
            update = params.get("update") or {}
            if update.get("sessionUpdate") == "available_commands_update":
                # From a probe or another session Krewd does not track: still the engine's current list.
                await self._remember_engine(engine_id, commands=db.command_list(update.get("availableCommands")))
            return {"outcome": {"outcome": "cancelled"}}
        await self._flush_text(rt)
        call = params.get("toolCall") or {}
        known = rt.tools.get(call.get("toolCallId", ""), {})
        tool = {
            "tool_call_id": call.get("toolCallId"),
            "title": call.get("title") or known.get("title") or "Tool",
            "kind": call.get("kind") or known.get("kind"),
            "input": _clip(call["rawInput"]) if call.get("rawInput") else known.get("input"),
        }
        # What an edit would change, so the owner sees it before allowing it. The file is still as it was, so a
        # change without line numbers is found by its old lines.
        changes = file_diffs.build(call.get("content"), call.get("locations")) or known.get("diffs")
        if changes:
            if file_diffs.unnumbered(changes):
                changes = await asyncio.to_thread(file_diffs.locate, changes, "old")
            tool["diffs"] = changes
        options = [
            {"optionId": o.get("optionId"), "name": o.get("name"), "kind": o.get("kind")}
            for o in params.get("options", [])
        ]
        approval_id = uuid.uuid4()
        await self.pool.execute(
            "insert into approvals (id, session_id, tool, options) values ($1, $2, $3, $4)",
            approval_id,
            rt.id,
            tool,
            options,
        )
        future: asyncio.Future = asyncio.get_running_loop().create_future()
        self.waiters[approval_id] = (rt.id, future)
        auto = await self.pool.fetchval("select auto_approve from sessions where id = $1", rt.id)
        if (rt.manager or rt.card) and krewd_command((call.get("rawInput") or {}).get("command")
                                                     or _command_of(known.get("input"))):
            auto = True  # what the board's own agents tell the board needs no OK
        auto_option = self._auto_option(options) if auto else None
        if auto_option:
            await self._resolve(approval_id, auto_option, "approved", "auto")
        else:
            await self._set_status(rt, "waiting")
            row = await self.pool.fetchrow("select * from approvals where id = $1", approval_id)
            await self.emit(rt.id, "approval", db.approval_json(row))
            await self._alert_chat(rt.id, "approval", "action", "Needs your OK: {title}",
                                   f"{self._engine_name(rt.engine)} wants to: {tool['title']}", ref_id=str(approval_id))
        option_id = await future
        if not auto_option:
            await self._set_status(rt, "running")
        if option_id is None:
            return {"outcome": {"outcome": "cancelled"}}
        return {"outcome": {"outcome": "selected", "optionId": option_id}}

    async def _text(self, rt: Runtime, role: str, message_id: str | None, text: str) -> None:
        if role != rt.last_role:
            rt.run_counter += 1
            rt.last_role = role
        # Each contiguous run gets its own id, so thought -> answer -> thought keeps its order.
        run_id = f"{message_id or 'run'}:{role}:{rt.run_counter}"
        current = rt.text
        if current and current["message_id"] != run_id:
            await self._flush_text(rt)
            current = None
        if current is None:
            rt.text = {"message_id": run_id, "role": role, "text": ""}
        rt.text["text"] += text
        if role == "assistant":
            if run_id != rt.assistant_run:
                if rt.assistant_text:
                    rt.earlier_texts.append(rt.assistant_text)
                rt.assistant_run, rt.assistant_text = run_id, ""
            rt.assistant_text += text
        if rt.flush_task is None:
            rt.flush_task = asyncio.create_task(self._delayed_flush(rt))

    async def _delayed_flush(self, rt: Runtime) -> None:
        await asyncio.sleep(TEXT_FLUSH_SECONDS)
        rt.flush_task = None
        await self._flush_text(rt)

    async def _flush_text(self, rt: Runtime) -> None:
        task, rt.flush_task = rt.flush_task, None
        if task and task is not asyncio.current_task():
            task.cancel()
        current, rt.text = rt.text, None
        if current and current["text"]:
            await self.emit(rt.id, "text", current)

    async def _tool(self, rt: Runtime, update: dict[str, Any]) -> None:
        tool_id = update.get("toolCallId")
        if not tool_id:
            return
        rt.last_role = None
        now = time.monotonic()
        before = dict(rt.tools.get(tool_id, {}))
        tool = rt.tools.setdefault(tool_id, {"tool_call_id": tool_id})
        if not before:
            rt.tool_clock[tool_id] = now
            tool["started"] = int(time.time() * 1000)  # wall clock, for the apps' live timer on a running step
        for key in ("title", "kind", "status"):
            if update.get(key):
                tool[key] = update[key]
        done = tool.get("status") in DONE_TOOL
        if update.get("rawInput"):
            tool["input"] = _clip(update["rawInput"])
        content, images = split_images(update.get("content"))
        raw, raw_images = split_images(update.get("rawOutput"))
        if isinstance(raw, dict) and isinstance(raw.get("exit_code"), int) and not isinstance(raw["exit_code"], bool):
            tool["exit"] = raw["exit_code"]  # Codex reports a command's exit code this way
            raw = {k: v for k, v in raw.items() if k != "exit_code"}
        # Output that comes in pieces while a command runs (codex-acp): kept by its ends, shown every few seconds.
        meta = update.get("_meta") if isinstance(update.get("_meta"), dict) else {}
        piece = meta.get("terminal_output_delta")
        if isinstance(piece, dict) and isinstance(piece.get("data"), str) and piece["data"]:
            rt.tool_output.setdefault(tool_id, _OutputTail()).add(piece["data"])
        stream = rt.tool_output.get(tool_id)
        text = _content_text(content)
        if text:
            tool["output"] = _clip_ends(text)
        elif stream is not None and (done or now - stream.flushed >= OUTPUT_FLUSH_SECONDS):
            stream.flushed = now
            tool["output"] = stream.text()
        elif not is_empty(raw) and "output" not in tool and stream is None:
            tool["output"] = _clip_ends(raw) if isinstance(raw, str) else _clip(raw)
        changes = file_diffs.build(content, update.get("locations"))
        if changes:
            tool["diffs"] = changes
            tool["paths"] = [c["path"] for c in changes]
        if done and before.get("status") not in DONE_TOOL:
            started = rt.tool_clock.pop(tool_id, None)
            if started is not None:
                tool["ms"] = int((now - started) * 1000)
            rt.tool_output.pop(tool_id, None)
            if tool["status"] == "completed" and file_diffs.unnumbered(tool.get("diffs")):
                # The agent gave no line numbers (Codex): the edit is done, so its lines are in the file.
                tool["diffs"] = await asyncio.to_thread(file_diffs.locate, tool["diffs"], "new")
        # Images come back as base64 (content blocks, or raw output): saved as files, never shown as text.
        names = self.tool_images.save(rt.id, images or raw_images)
        # Some ACP adapters report only the path on a successful View Image read.
        if (not names and not tool.get("images") and tool.get("status") == "completed"
                and before.get("status") not in DONE_TOOL and tool.get("kind") == "read"
                and str(tool.get("title", "")).startswith("View Image ")):
            roots = [self.settings.workdir / "cases", *self.settings.shared, *self.settings.tool_image_dirs]
            preview = await asyncio.to_thread(self.tool_images.preview, tool, roots)
            if preview:
                names = self.tool_images.save(rt.id, [preview])
        if "krewd phone" in str(tool.get("input") or "") and isinstance(tool.get("output"), str):
            # A phone screenshot: the command printed where it saved it; the step shows that picture.
            names += [n for n in named_in(tool["output"], rt.id) if self.tool_images.path(n) is not None]
        if names:
            tool["images"] = list(dict.fromkeys(tool.get("images", []) + names))
        if tool != before:
            await self.emit(rt.id, "tool", dict(tool))

    # compaction

    async def compact(self, session_id: uuid.UUID) -> dict[str, Any]:
        """Compact a chat's agent context, after the running turn if there is one.

        Where the agent advertises a `compact` slash command (Claude Code, Codex) Krewd sends it. Otherwise
        the agent writes a handover, Krewd opens a fresh agent session in the same chat and gives it the
        handover with the next message. The chat history in Krewd stays as it is either way.
        """
        row = await self.pool.fetchrow("select agent_session, commands from sessions where id = $1", session_id)
        if row is None:
            raise NotFound("session not found")
        if not row["agent_session"]:
            raise Conflict("Nothing to compact yet: this chat has no agent context")
        waiting = await self.pool.fetchrow(
            "select * from messages where session_id = $1 and purpose = 'compact' and state in ('queued', 'steering')",
            session_id,
        )
        if waiting:
            return db.message_json(waiting)
        how = "native" if "compact" in db.command_names(row["commands"]) else "handover"
        text = "/compact" if how == "native" else HANDOVER_PROMPT
        return await self.send(
            session_id, text, delivery="queue", purpose="compact", meta={"how": how}, preview="Compacting the context"
        )

    async def _compacted(self, rt: Runtime, stop_reason: str, how: str | None) -> None:
        if stop_reason != "end_turn":
            await self.emit(rt.id, "compact", {"how": how, "ok": False})
            return
        if how == "handover":
            summary = rt.assistant_text.strip()
            if not summary:
                await self.emit(rt.id, "compact", {"how": how, "ok": False})
                return
            carry = ("Handover from the earlier part of this chat, which was compacted (written by the agent before "
                     "the reset):\n\n" + summary)
            await self._drop_agent_session(rt, carry)
        else:
            await self._add_carry(rt.id, f"(This is Krewd chat {rt.id}.)" + self._board_reminder(rt))
        await self.emit(rt.id, "compact", {"how": how, "ok": True})

    async def _drop_agent_session(self, rt: Runtime, carry: str | None = None) -> None:
        """End the chat's agent session, so its next turn starts a fresh one (empty context).

        The chat and its history stay; only the agent forgets. `carry` is put in front of the next prompt.
        """
        old = rt.agent_session
        proc = self.procs.get(rt.slot)
        if old:
            self.by_agent_session.pop((rt.engine, old), None)
            caps = (proc.capabilities.get("sessionCapabilities") or {}) if proc and proc.alive else {}
            for method in ("close", "delete"):
                if method in caps:
                    try:
                        await proc.request(f"session/{method}", {"sessionId": old}, timeout=30)
                        break
                    except AcpError:
                        continue
        rt.agent_session = None
        rt.forget_tools()
        await self.pool.execute(
            "update sessions set agent_session = null, carry = $2, usage = null where id = $1", rt.id, carry
        )
        rt.usage = None

    # switching agents in one chat

    def _engine_name(self, engine_id: str) -> str:
        engine = self.settings.engines.get(engine_id)
        return engine.name if engine else engine_id

    async def switch_engine(
        self, session_id: uuid.UUID, engine: str, config: dict[str, str] | None = None, mode: str | None = None,
        first: bool = False, fresh: bool = False,
    ) -> dict[str, Any]:
        """Move a chat to another agent, after the running turn if there is one (`first`: at once, stopping it).

        The current agent does nothing for it (it may be out of quota or signed out): Krewd briefs the new one,
        which reads what it needs from the chat's history on this machine. The chat stays one chat: each agent keeps
        its own session, and an agent that comes back resumes its own and reads only what it missed.
        `config`/`mode` are picks for the new agent. `fresh`: it starts with an empty context and is told nothing (the
        board's manager, whose memory is the board).
        """
        if engine not in self.settings.engines:
            raise NotFound(f"unknown engine {engine}")
        row = await self.pool.fetchrow("select engine, agent_session from sessions where id = $1", session_id)
        if row is None:
            raise NotFound("session not found")
        meta = {"from": row["engine"], "to": engine, "config": config or {}, "mode": mode, "fresh": fresh}
        waiting = await self.pool.fetchrow(
            "select * from messages where session_id = $1 and purpose = 'switch' and state in ('queued', 'steering')",
            session_id,
        )
        if waiting:  # a newer pick replaces the target of a switch still waiting
            await self.pool.execute(
                "update messages set meta = meta || $2, text = $3 where id = $1",
                waiting["id"], {"to": engine, "config": config or {}, "mode": mode},
                f"Switch to {self._engine_name(engine)}",
            )
            if first:
                await self.pool.execute("update messages set priority = 0 where id = $1", waiting["id"])
                rt = await self._runtime(session_id)
                if rt.running:
                    await self._stop_turn(rt)
            return db.message_json(await self.pool.fetchrow("select * from messages where id = $1", waiting["id"]))
        if engine == row["engine"]:
            if config or mode:
                await self.update_session(session_id, {k: v for k, v in (("config", config), ("mode", mode)) if v})
            return {"switched": False}
        return await self.send(
            session_id, f"Switch to {self._engine_name(engine)}", delivery="interrupt" if first else "queue",
            purpose="switch", meta=meta, preview=f"Switching to {self._engine_name(engine)}",
        )

    async def _switched(self, rt: Runtime, meta: dict[str, Any]) -> None:
        """Park the current agent's session and settings, bring in the target agent's, and brief it."""
        to = meta.get("to")
        if not to or to not in self.settings.engines:
            return
        cur = await self.pool.fetchrow(
            """select engine, agent_session, mode, config_wanted, config_options, modes, agent, commands, carry, title
               from sessions where id = $1""",
            rt.id,
        )
        if cur["engine"] == to:
            return
        if meta.get("fresh"):
            await self.pool.execute("delete from session_agents where session_id = $1 and engine = $2", rt.id, to)
        target = await self.pool.fetchrow(
            "select * from session_agents where session_id = $1 and engine = $2", rt.id, to
        )
        # Anything to read: a chat whose agent never started has only the message that starts it now.
        since = target["last_seq"] if target else 0
        talked = await self.pool.fetchval(
            """select 1 from events where session_id = $1 and seq > $2 and kind in ('text', 'turn_start')
               limit 1""", rt.id, since,
        ) and not meta.get("fresh")
        # The switch event itself is the last thing the parked agent saw.
        seen = await self.emit(rt.id, "switch", {
            "from": cur["engine"], "to": to, "from_session": cur["agent_session"], "summary": None,
            "from_name": self._engine_name(cur["engine"]), "to_name": self._engine_name(to),
        })
        await self.pool.execute(
            """insert into session_agents (session_id, engine, agent_session, mode, config_wanted, config_options,
                   modes, agent, commands, last_seq) values ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10)
               on conflict (session_id, engine) do update set agent_session = excluded.agent_session,
                   mode = excluded.mode, config_wanted = excluded.config_wanted,
                   config_options = excluded.config_options, modes = excluded.modes, agent = excluded.agent,
                   commands = excluded.commands, last_seq = excluded.last_seq, updated_at = now()""",
            rt.id, cur["engine"], cur["agent_session"], cur["mode"], cur["config_wanted"] or {}, cur["config_options"],
            cur["modes"], cur["agent"], cur["commands"], seen,
        )
        carry = cur["carry"]
        if talked:
            # A briefing not read yet (a second switch before any message) is replaced: the new one covers it.
            kept = carry if carry and "moves between agents" not in carry else None
            briefing = await self._switch_briefing(rt.id, cur["title"], to, since if target and target["agent_session"] else None)
            carry = f"{kept}\n\n{briefing}" if kept else briefing
        info = self.engine_info.get(to) or {}
        config_wanted = dict((target["config_wanted"] if target else None) or {})
        config_wanted.update(meta.get("config") or {})
        await self.pool.execute(
            """update sessions set engine = $2, agent_session = $3, mode = $4, config_wanted = $5,
                   config_options = $6, modes = $7, agent = $8, commands = $9, carry = $10, usage = null,
                   model_used = null, updated_at = now() where id = $1""",
            rt.id, to,
            target["agent_session"] if target else None,
            meta.get("mode") or (target["mode"] if target else None),
            config_wanted,
            (target["config_options"] if target else None) or info.get("config_options"),
            (target["modes"] if target else None) or info.get("modes"),
            (target["agent"] if target else None) or info.get("agent"),
            (target["commands"] if target else None) or info.get("commands"),
            carry,
        )
        if cur["agent_session"]:
            self.by_agent_session.pop((cur["engine"], cur["agent_session"]), None)
        rt.engine = to
        await self._board_runtime(rt)
        rt.agent_session = target["agent_session"] if target else None
        rt.generation = 0  # a returning agent's session is resumed on its next turn
        rt.forget_tools()
        rt.usage = None
        if rt.agent_session:
            self.by_agent_session[(to, rt.agent_session)] = rt.id
        self.last_sent.pop(rt.id, None)
        await self.emit_session(rt.id)

    async def _switch_briefing(self, session_id: uuid.UUID, title: str, to: str, since: int | None) -> str:
        """What an agent that takes a chat over is told, by Krewd, never by the agent before it: where the chat's
        history is, and to go on instead of starting again. `since`: the last event a returning agent saw."""
        names, logs = [], []
        for p in [r["payload"] for r in await self.pool.fetch(
            "select payload from events where session_id = $1 and kind = 'switch' and seq > $2 order by seq desc",
            session_id, since or 0,
        )]:
            name = p.get("from_name") or p.get("from")
            if p.get("from") != to and name not in names:
                names.append(name)
            path = await asyncio.to_thread(self.transcripts.log_of, p["from_session"]) if p.get("from_session") else None
            if path and p.get("from") != to and path not in [x for _, x in logs]:
                logs.append((name, path))
        before = " and ".join(reversed(names)) or "another agent"
        lines = [f"This Krewd chat moves between agents; you are {self._engine_name(to)}, taking over from {before}.",
                 f"Chat: \"{title}\" (chat id {session_id})", ""]
        if since:
            lines += ["You handled this chat before; it went on without you.",
                      f"1. Read what you missed: krewd chat history {session_id} --after {since}"]
        else:
            lines += [f"1. Read the chat: krewd chat history {session_id} --last 30",
                      "   Go further back (a higher --last) if you need to."]
        n = 2
        if logs:
            lines.append(f"{n}. That has the messages only. For commands and file edits, search the full log (it can be "
                         "long: search it, do not read it whole):")
            lines += [f"   {name}: {path}" for name, path in logs[:3]]
            n += 1
        lines += [f"{n}. Check the files and the running processes as they are now.",
                  f"{n + 1}. Then go on from the owner's last message. Do not start over, and do not write a summary of "
                  "the chat unless asked."]
        return "\n".join(lines)

    async def transcript(self, session_id: uuid.UUID, after: int = 0, last: int | None = None) -> list[dict[str, Any]]:
        """The chat as messages (owner, agents, switches), without tool calls or thinking."""
        await self.get_session(session_id)
        rows = await self.pool.fetch(
            """select seq, kind, payload, created_at from events where session_id = $1 and seq > $2
               and kind in ('user', 'text', 'switch', 'compact') order by seq""",
            session_id, after,
        )
        engine = await self.pool.fetchval(
            """select coalesce((select payload->>'from' from events where session_id = $1 and kind = 'switch'
                                order by seq limit 1), (select engine from sessions where id = $1))""",
            session_id,
        )
        out: list[dict[str, Any]] = []
        for r in rows:
            p = r["payload"]
            if r["kind"] == "user":
                who = {"routine": "Krewd (routine run)", "reminder": "Krewd (reminder)", "compact": "Krewd", "switch": "Krewd",
                       "wait": "Krewd (a wait ended)", "board": "Krewd (task board)", "manager": "Krewd (task board)"}.get(p.get("purpose"), "owner")
                if p.get("purpose") in ("result", "prompt"):
                    who = f"Krewd chat \"{(p.get('meta') or {}).get('from_title') or 'another chat'}\""
                if p.get("purpose") in ("compact", "switch"):
                    continue
                text = refs.inline(p.get("text", ""), p.get("attachments"), p.get("chats"))
                out.append({"seq": r["seq"], "from": who, "text": _with_notes(text, p.get("notes"), p.get("attachments"), p.get("chats"))})
            elif r["kind"] == "text":
                if p.get("role") != "assistant":
                    continue
                if out and out[-1].get("message_id") == p.get("message_id") and out[-1]["from"] != "owner":
                    out[-1]["text"] += p.get("text", "")
                else:
                    out.append({"seq": r["seq"], "from": self._engine_name(engine), "text": p.get("text", ""),
                                "message_id": p.get("message_id")})
            elif r["kind"] == "switch":
                engine = p.get("to") or engine
                out.append({"seq": r["seq"], "from": "Krewd",
                            "text": f"Switched from {p.get('from_name')} to {p.get('to_name')}."})
            elif r["kind"] == "compact" and p.get("ok"):
                out.append({"seq": r["seq"], "from": "Krewd", "text": "Context compacted."})
        for item in out:
            item.pop("message_id", None)
        return out[-last:] if last else out

    # chats that work for each other: side sessions, sub-agents, prompts to another chat

    async def _add_carry(self, session_id: uuid.UUID, note: str) -> None:
        """Put a note in front of the chat's next prompt (after anything already waiting there)."""
        await self.pool.execute(
            "update sessions set carry = case when carry is null or carry = '' then $2 else carry || E'\\n\\n' || $2 end"
            " where id = $1",
            session_id, note,
        )

    async def _settle_returns(self, rt: Runtime, stop_reason: str, purpose: str | None) -> None:
        """Send the turn's reply to each chat owed one by a message this turn ran with or took in."""
        ids, rt.turn_messages = rt.turn_messages, []
        if not ids:
            return
        await self._waits_settled(rt.id, ids, stop_reason, rt.cancel_requested, purpose, rt.last_error)
        rows = await self.pool.fetch(
            """update messages set returned_at = now() where id = any($1::uuid[]) and return_to is not null
                   and returned_at is null returning return_to, meta""",
            ids,
        )
        if not rows:
            return
        reply = rt.assistant_text.strip()
        if purpose == "compact":
            ok, note = False, "took the message in while it was compacting; its reply is in that chat"
        elif stop_reason == "cancelled":
            ok, note = False, "was stopped"
        elif stop_reason == "error":
            ok, note = False, "ended with an error"
        elif not reply:
            ok, note = False, "finished without a written reply"
        else:
            ok, note = True, None
        targets: dict[uuid.UUID, int] = {}
        for r in rows:
            hops = int((r["meta"] or {}).get("hops") or 0)
            targets[r["return_to"]] = max(targets.get(r["return_to"], 0), hops)
        for target, hops in targets.items():
            await self._send_result(target, rt.id, reply if ok else None, note, hops)

    async def _owed_notes(self, message_ids: list[uuid.UUID], why: str) -> None:
        """Messages that will never get a reply: tell each chat that waited on one, once."""
        if not message_ids:
            return
        rows = await self.pool.fetch(
            """update messages set returned_at = now() where id = any($1::uuid[]) and return_to is not null
                   and returned_at is null returning session_id, return_to, meta""",
            message_ids,
        )
        done: set[tuple[uuid.UUID, uuid.UUID]] = set()
        for r in rows:
            if (r["session_id"], r["return_to"]) in done:
                continue
            done.add((r["session_id"], r["return_to"]))
            await self._send_result(r["return_to"], r["session_id"], None, why, int((r["meta"] or {}).get("hops") or 0))

    async def _send_result(
        self, target: uuid.UUID, source: uuid.UUID, reply: str | None, note: str | None, hops: int
    ) -> None:
        """A reply (or a note saying why there is none) from chat `source` into chat `target`, steered in."""
        row = await self.pool.fetchrow("select title, parent_id, returns from sessions where id = $1", source)
        title = (row["title"] if row else None) or "a chat"
        what = "Sub-agent" if row and row["parent_id"] == target and row["returns"] else "Chat"
        ref = f'{what} "{title}" (Krewd chat {source})'
        if reply is not None:
            body = _clip(reply, RESULT_MAX)
            text = f"{ref} replied (Krewd sent its reply back here):\n\n{body}"
            if len(reply) > RESULT_MAX:
                text += f"\n\n(Cut at {RESULT_MAX} characters. The whole reply: `krewd chat history {_short(source)} --last 3`.)"
        else:
            text = f"{ref} {note}. No reply comes back from it for that message."
        meta = {"from": str(source), "from_title": title, "kind": what.lower(), "ok": reply is not None, "hops": hops + 1}
        try:
            await self.send(target, text, delivery="steer", purpose="result", meta=meta,
                            preview=f"{'Reply' if reply is not None else 'Note'} from {title}")
        except NotFound:
            return  # the chat that waited is gone
        await self.emit_session(target)

    async def links(self, session_id: uuid.UUID) -> dict[str, Any]:
        """This chat's parent, its side sessions and sub-agents, and the chats it waits on for a reply."""
        me = await self.get_session(session_id)
        parent = None
        if me["parent_id"]:
            try:
                parent = await self.get_session(uuid.UUID(me["parent_id"]))
            except NotFound:
                parent = None
        kids = await self.pool.fetch("select id from sessions where parent_id = $1 order by created_at", session_id)
        children = [await self.get_session(r["id"]) for r in kids]
        waiting = []
        for cid in me["waiting_on"]:
            try:
                waiting.append(await self.get_session(uuid.UUID(cid)))
            except NotFound:
                continue
        return {"session": me, "parent": parent, "children": children, "waiting_on": waiting}

    # proposals: what an agent drafts, and only the owner starts

    async def _proposal(self, proposal_id: uuid.UUID) -> asyncpg.Record:
        row = await self.pool.fetchrow(
            """select p.*, s.title as session_title, t.title as target_title from proposals p
               join sessions s on s.id = p.session_id left join sessions t on t.id = p.target_id where p.id = $1""",
            proposal_id,
        )
        if row is None:
            raise NotFound("proposal not found")
        return row

    async def list_proposals(self, status: str | None = "pending", session_id: uuid.UUID | None = None) -> list[dict[str, Any]]:
        rows = await self.pool.fetch(
            """select p.*, s.title as session_title, t.title as target_title from proposals p
               join sessions s on s.id = p.session_id left join sessions t on t.id = p.target_id
               where ($1::text is null or p.status = $1) and ($2::uuid is null or p.session_id = $2)
               order by p.created_at""",
            status, session_id,
        )
        return [db.proposal_json(r) for r in rows]

    async def _emit_proposals(self, session_id: uuid.UUID, proposal_id: uuid.UUID | None = None) -> None:
        if proposal_id:
            await self.emit(session_id, "proposal", db.proposal_json(await self._proposal(proposal_id)))
        await self.emit_session(session_id)

    async def propose(
        self,
        session_id: uuid.UUID | None,
        kind: str,
        text: str,
        title: str = "",
        engine: str | None = None,
        returns: bool = False,
        target_id: uuid.UUID | None = None,
    ) -> dict[str, Any]:
        """An agent drafts a side session, a sub-agent or a message to another chat; the owner sends it or not.

        Only from a turn that is running in that chat (without a chat id: the one chat running a turn). A message
        may go only to a chat linked to this one or attached to it with @.
        """
        if session_id is None:
            running = [rt.id for rt in self.runtimes.values() if rt.running]
            if len(running) != 1:
                raise Conflict("give the chat id (--chat-id): it is at the end of your first prompt, \"This is Krewd chat ...\"")
            session_id = running[0]
        me = await self.get_session(session_id)
        rt = self.runtimes.get(session_id)
        if not (rt and rt.running):
            raise Conflict("propose from a running turn of that chat (the owner asked for it there)")
        if engine and engine not in self.settings.engines:
            raise NotFound(f"unknown engine {engine}")
        if kind == "prompt":
            if target_id is None:
                raise Invalid("a message needs the chat to send it to")
            if target_id == session_id:
                raise Invalid("that is this chat")
            target = await self.get_session(target_id)
            linked = target_id in (uuid.UUID(me["parent_id"]) if me["parent_id"] else None,) or (
                target["parent_id"] == str(session_id))
            attached = await self.pool.fetchval(
                "select exists(select 1 from messages where session_id = $1 and chats @> $2::jsonb)",
                session_id, [{"id": str(target_id)}],
            )
            if not (linked or attached):
                raise Conflict("you can message only a chat the owner attached with @ or one linked to this chat")
        elif kind != "new":
            raise Invalid("kind is new or prompt")
        proposal_id = uuid.uuid4()
        await self.pool.execute(
            """insert into proposals (id, session_id, kind, target_id, title, text, engine, returns)
               values ($1, $2, $3, $4, $5, $6, $7, $8)""",
            proposal_id, session_id, kind, target_id if kind == "prompt" else None,
            (title or _first_line(text, TITLE_MAX))[:200], text, engine if kind == "new" else None, returns,
        )
        await self._emit_proposals(session_id, proposal_id)
        proposal = db.proposal_json(await self._proposal(proposal_id))
        what = "a message" if kind == "prompt" else ("a sub-agent" if returns else "a side session")
        await self._alert_chat(session_id, "proposal", "action", "{title} proposes " + what, proposal["title"],
                               ref_id=str(proposal_id))
        return proposal

    async def dismiss_proposal(self, proposal_id: uuid.UUID) -> dict[str, Any]:
        row = await self.pool.fetchrow(
            "update proposals set status = 'dismissed', decided_at = now() where id = $1 and status = 'pending' returning *",
            proposal_id,
        )
        if row is None:
            await self._proposal(proposal_id)
            raise Conflict("that proposal was already sent or dismissed")
        await self._add_carry(row["session_id"], f"Krewd note: the owner dismissed your proposal \"{row['title']}\".")
        await self._emit_proposals(row["session_id"], proposal_id)
        return db.proposal_json(await self._proposal(proposal_id))

    async def send_proposal(
        self,
        proposal_id: uuid.UUID,
        text: str | None = None,
        title: str | None = None,
        engine: str | None = None,
        mode: str | None = None,
        config: dict[str, str] | None = None,
        returns: bool | None = None,
        chats: list[dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        """The owner sends a proposal (as drafted or edited): it starts the chat or delivers the message."""
        row = await self.pool.fetchrow(
            "update proposals set status = 'sent', decided_at = now() where id = $1 and status = 'pending' returning *",
            proposal_id,
        )
        if row is None:
            p = await self._proposal(proposal_id)
            raise Conflict(f"that proposal is {p['status']}")
        text = (text if text is not None else row["text"]).strip() or row["text"]
        title = (title or row["title"] or "").strip()
        wants = row["returns"] if returns is None else returns
        source = row["session_id"]
        try:
            if row["kind"] == "new":
                # The proposing chat goes first, so the owner's chats placed in the text move one along.
                session = await self.create_session(
                    refs.shift_chats(text, 1), engine or row["engine"], mode, False, config, chats=[{"id": str(source)}, *(chats or [])],
                    parent_id=source, returns=wants, title=title or None, told=False,
                )
                result_id = uuid.UUID(session["id"])
                what = "sub-agent" if wants else "side session"
                follow = ("each reply it finishes comes back to this chat" if wants else
                          f"nothing comes back; read it when the owner asks, with `krewd chat history {_short(result_id)}`")
                await self._add_carry(source, f"Krewd note: the owner started your proposed {what} \"{session['title']}\" "
                                              f"(Krewd chat {result_id}); {follow}.")
            else:
                if row["target_id"] is None:
                    raise Conflict("the chat it was for is gone")
                me = await self.get_session(source)
                header = (f"Message from Krewd chat \"{me['title']}\" (chat id {source}), sent with the owner's OK"
                          + ("; your reply to it goes back to that chat" if wants else "") + ":\n\n")
                await self.send(
                    row["target_id"], header + text, delivery="queue", purpose="prompt", chats=chats,
                    meta={"from": str(source), "from_title": me["title"], "returns": wants},
                    return_to=source if wants else None, preview=f"From {me['title']}: {text}",
                )
                result_id = row["target_id"]
                target = await self.get_session(result_id)
                follow = "its reply comes back to this chat" if wants else "no reply comes back"
                await self._add_carry(source, f"Krewd note: the owner sent your message to chat \"{target['title']}\" "
                                              f"(Krewd chat {result_id}); {follow}.")
                await self.emit(source, "link", {"kind": "prompt", "chat_id": str(result_id),
                                                 "title": target["title"], "returns": wants})
        except Exception:
            await self.pool.execute("update proposals set status = 'pending', decided_at = null where id = $1", proposal_id)
            raise
        await self.pool.execute("update proposals set result_id = $2 where id = $1", proposal_id, result_id)
        await self._emit_proposals(source, proposal_id)
        return db.proposal_json(await self._proposal(proposal_id))

    # routines

    async def _routine_row(self, routine_id: uuid.UUID) -> asyncpg.Record:
        row = await self.pool.fetchrow("select * from routines where id = $1", routine_id)
        if row is None:
            raise NotFound("routine not found")
        return row

    async def _triggers(self, routine_id: uuid.UUID) -> list[asyncpg.Record]:
        return await self.pool.fetch(
            """select * from routine_triggers where routine_id = $1
               order by kind, position, created_at""",
            routine_id,
        )

    def _norm_triggers(self, triggers: list[dict[str, Any]], timezone: str) -> list[dict[str, Any]]:
        """Checked cron triggers: unique lower-case names, valid schedules, 1 to 10 attempts."""
        found: list[dict[str, Any]] = []
        for t in triggers:
            name = str(t.get("name") or "main").strip().lower()
            if not TRIGGER_NAME.match(name):
                raise rtn.Invalid(f"trigger name {name!r}: use 1 to 40 letters, digits, spaces, - or _")
            if any(f["name"] == name for f in found):
                raise rtn.Invalid(f"two triggers are called {name!r}")
            attempts = int(t.get("max_attempts") or 1)
            if not 1 <= attempts <= 10:
                raise rtn.Invalid(f"trigger {name!r}: attempts must be 1 to 10")
            found.append({
                "name": name,
                "schedule": rtn.check(str(t.get("schedule") or ""), timezone),
                "max_attempts": attempts,
                "enabled": t.get("enabled") is not False,
            })
        if not found:
            raise rtn.Invalid("a routine needs at least one trigger")
        if len(found) > 10:
            raise rtn.Invalid("at most 10 triggers per routine")
        return found

    async def _sync_routine(self, routine_id: uuid.UUID) -> None:
        """Keep routines.next_run_at (the soonest trigger) and routines.schedule (the first one) current."""
        await self.pool.execute(
            """update routines r set
                   next_run_at = case when r.enabled then (select min(t.next_run_at) from routine_triggers t
                                  where t.routine_id = r.id and t.enabled) end,
                   schedule = coalesce((select t.schedule from routine_triggers t where t.routine_id = r.id
                                        and t.kind = 'cron' order by t.position, t.created_at limit 1), r.schedule)
               where r.id = $1""",
            routine_id,
        )

    @staticmethod
    def _trigger_json(t: asyncpg.Record, parent_name: str | None = None) -> dict[str, Any]:
        return {
            "id": str(t["id"]),
            "name": t["name"],
            "kind": t["kind"],
            "schedule": t["schedule"],
            "schedule_text": rtn.describe(t["schedule"]) if t["schedule"] else None,
            "enabled": t["enabled"],
            "max_attempts": t["max_attempts"],
            "next_run_at": t["next_run_at"].isoformat() if t["next_run_at"] else None,
            "attempt": t["attempt"],
            "reason": t["reason"],
            "parent": parent_name,
            "skip_runs": t["skip_runs"],
        }

    async def _routine_full(self, row: asyncpg.Record, runs: int = 0) -> dict[str, Any]:
        routine = db.routine_json(row)
        triggers = await self._triggers(row["id"])
        names = {t["id"]: t["name"] for t in triggers}
        routine["triggers"] = [self._trigger_json(t, names.get(t["parent_id"])) for t in triggers]
        cron = [t for t in triggers if t["kind"] == "cron"]
        if len(cron) == 1 and cron[0]["name"] == "main":
            routine["schedule_text"] = rtn.describe(cron[0]["schedule"])
        else:
            routine["schedule_text"] = " · ".join(f"{t['name']}: {rtn.describe(t['schedule'])}" for t in cron)
        upcoming: list[dict[str, Any]] = []
        if row["enabled"]:
            now = datetime.now(UTC)
            for t in triggers:
                if not t["enabled"]:
                    continue
                if t["kind"] == "once":
                    if t["next_run_at"]:
                        upcoming.append({"at": t["next_run_at"], "trigger": t["name"], "attempt": t["attempt"]})
                else:
                    skip = t["skip_runs"]
                    for i, when in enumerate(rtn.next_runs(t["schedule"], row["timezone"], now, min(skip, 50) + 3)):
                        upcoming.append({"at": when, "trigger": t["name"], "attempt": None, "skipped": i < skip})
            upcoming.sort(key=lambda u: u["at"])
        # Skipped firings show too (marked), so the owner sees what will not run; the next real run is separate.
        live = [u for u in upcoming if not u.get("skipped")]
        shown = [u for u in upcoming if u.get("skipped")][:20] + live[:5]
        shown.sort(key=lambda u: u["at"])
        routine["upcoming"] = [{**u, "at": u["at"].isoformat(), "skipped": bool(u.get("skipped"))} for u in shown]
        routine["next_runs"] = [u["at"].isoformat() for u in live[:3]]
        routine["next_live_at"] = live[0]["at"].isoformat() if live else None
        last = await self.pool.fetchrow(
            """select r.*, m.event_seq from routine_runs r left join messages m on m.id = r.message_id
               where r.routine_id = $1 order by r.created_at desc limit 1""",
            row["id"],
        )
        routine["last_run"] = db.run_json(last) if last else None
        status = None
        if row["session_id"]:
            status = await self.pool.fetchval("select status from sessions where id = $1", row["session_id"])
        routine["session_status"] = status
        if runs:
            routine["runs"] = await self.routine_runs(row["id"], runs)
        return routine

    async def list_routines(self) -> list[dict[str, Any]]:
        rows = await self.pool.fetch("select * from routines order by enabled desc, next_run_at nulls last, title")
        return [await self._routine_full(r) for r in rows]

    async def get_routine(self, routine_id: uuid.UUID) -> dict[str, Any]:
        return await self._routine_full(await self._routine_row(routine_id), runs=50)

    async def routine_runs(self, routine_id: uuid.UUID, limit: int = 50) -> list[dict[str, Any]]:
        rows = await self.pool.fetch(
            """select r.*, m.event_seq from routine_runs r left join messages m on m.id = r.message_id
               where r.routine_id = $1 order by r.created_at desc limit $2""",
            routine_id,
            limit,
        )
        return [db.run_json(r) for r in rows]

    async def routine_versions(self, routine_id: uuid.UUID) -> list[dict[str, Any]]:
        await self._routine_row(routine_id)
        rows = await self.pool.fetch(
            "select * from routine_versions where routine_id = $1 order by version desc", routine_id
        )
        return [db.version_json(r) for r in rows]

    def preview_schedule(self, schedule: str, timezone: str | None = None) -> dict[str, Any]:
        timezone = timezone or self.default_timezone
        expr = rtn.check(schedule, timezone)
        return {
            "schedule": expr,
            "timezone": timezone,
            "schedule_text": rtn.describe(expr),
            "next_runs": [t.isoformat() for t in rtn.next_runs(expr, timezone, datetime.now(UTC), 5)],
        }

    async def create_routine(
        self,
        title: str,
        instructions: str,
        schedule: str | None = None,
        timezone: str | None = None,
        engine: str | None = None,
        mode: str | None = None,
        config: dict[str, str] | None = None,
        auto_approve: bool = False,
        enabled: bool = True,
        created_by: str = "owner",
        note: str | None = None,
        triggers: list[dict[str, Any]] | None = None,
        notes: str = "",
    ) -> dict[str, Any]:
        timezone = timezone or self.default_timezone
        rtn.zone(timezone)
        if not triggers:
            if not schedule:
                raise rtn.Invalid("give a schedule or triggers")
            triggers = [{"name": "main", "schedule": schedule}]
        found = self._norm_triggers(triggers, timezone)
        engine = engine or self.settings.default_engine
        if engine not in self.settings.engines:
            raise NotFound(f"unknown engine {engine}")
        title, instructions = title.strip(), instructions.strip()
        if not title or not instructions:
            raise rtn.Invalid("a routine needs a title and instructions")
        routine_id = uuid.uuid4()
        # A chat exists from the start, so the routine can be opened before its first run; that run uses it.
        session_id = await self._insert_session(title, engine, mode, auto_approve, config, title_locked=True,
                                                run_chat=True)
        now = datetime.now(UTC)
        async with self.pool.acquire() as conn, conn.transaction():
            await conn.execute(
                """insert into routines (id, title, instructions, schedule, timezone, session_id, engine, mode,
                       config, auto_approve, enabled, created_by, notes)
                   values ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)""",
                routine_id, title, instructions, found[0]["schedule"], timezone, session_id, engine, mode,
                config or {}, auto_approve, enabled, created_by, notes or "",
            )
            for position, t in enumerate(found):
                nxt = rtn.next_runs(t["schedule"], timezone, now)[0] if t["enabled"] else None
                await conn.execute(
                    """insert into routine_triggers (id, routine_id, name, kind, schedule, enabled, max_attempts,
                           next_run_at, position) values ($1, $2, $3, 'cron', $4, $5, $6, $7, $8)""",
                    uuid.uuid4(), routine_id, t["name"], t["schedule"], t["enabled"], t["max_attempts"], nxt, position,
                )
            await conn.execute(
                """insert into routine_versions (routine_id, version, title, instructions, schedule, timezone,
                       changed_by, note, triggers) values ($1, 1, $2, $3, $4, $5, $6, $7, $8)""",
                routine_id, title, instructions, found[0]["schedule"], timezone, created_by, note, found,
            )
        await self._sync_routine(routine_id)
        row = await self._routine_row(routine_id)
        text = (await self._routine_full(row))["schedule_text"]
        await self.pool.execute(
            "update sessions set last_text = $2 where id = $1",
            session_id, _first_line(f"Routine: {text}" + ("" if enabled else " (paused)"), PREVIEW_MAX),
        )
        return await self._routine_changed(routine_id)

    async def update_routine(
        self, routine_id: uuid.UUID, changes: dict[str, Any], changed_by: str = "owner", note: str | None = None
    ) -> dict[str, Any]:
        row = await self._routine_row(routine_id)
        if changes.get("alarm_on_fail") is not None:
            # The owner's own rule (from the phone only, see the API): a failed run rings as a Critical alarm.
            await self.pool.execute("update routines set alarm_on_fail = $2, updated_at = now() where id = $1",
                                    routine_id, bool(changes["alarm_on_fail"]))
            if set(changes) <= {"alarm_on_fail"}:
                return await self._routine_changed(routine_id)
            row = await self._routine_row(routine_id)
        existing = [t for t in await self._triggers(routine_id) if t["kind"] == "cron"]
        old_triggers = [{"name": t["name"], "schedule": t["schedule"], "max_attempts": t["max_attempts"],
                         "enabled": t["enabled"]} for t in existing]
        new = {k: row[k] for k in ("title", "instructions", "timezone", "engine", "mode", "auto_approve", "enabled",
                                   "notes")}
        new["config"] = row["config"] or {}
        for key, value in changes.items():
            if key in new and value is not None:
                new[key] = value.strip() if isinstance(value, str) and key in ("title", "instructions") else value
        if not new["title"] or not new["instructions"]:
            raise rtn.Invalid("a routine needs a title and instructions")
        if new["engine"] != row["engine"] and "config" not in changes:
            new["config"], new["mode"] = {}, None  # settings are per agent: the new agent starts from its own
        rtn.zone(new["timezone"])
        if changes.get("triggers") is not None:
            wanted = changes["triggers"]
        elif changes.get("schedule"):
            if len(existing) != 1:
                raise rtn.Invalid("this routine has several triggers: change them with triggers, not schedule")
            wanted = [{**old_triggers[0], "schedule": changes["schedule"]}]
        else:
            wanted = old_triggers
        found = self._norm_triggers(wanted, new["timezone"])
        if new["engine"] not in self.settings.engines:
            raise NotFound(f"unknown engine {new['engine']}")
        versioned = (any(new[k] != row[k] for k in ("title", "instructions", "timezone")) or found != old_triggers)
        version = row["version"] + 1 if versioned else row["version"]
        session_id = row["session_id"]
        now = datetime.now(UTC)
        by_name = {t["name"]: t for t in existing}
        resumed = new["enabled"] and not row["enabled"]
        async with self.pool.acquire() as conn, conn.transaction():
            await conn.execute(
                """update routines set title = $2, instructions = $3, timezone = $4, engine = $5, mode = $6,
                       config = $7, auto_approve = $8, enabled = $9, version = $10, session_id = $11, notes = $12,
                       updated_at = now() where id = $1""",
                routine_id, new["title"], new["instructions"], new["timezone"], new["engine"], new["mode"],
                new["config"], new["auto_approve"], new["enabled"], version, session_id, new["notes"],
            )
            for position, t in enumerate(found):
                old = by_name.get(t["name"])
                retime = (old is None or old["schedule"] != t["schedule"] or old["enabled"] != t["enabled"]
                          or new["timezone"] != row["timezone"] or resumed or old["next_run_at"] is None)
                nxt = (rtn.next_runs(t["schedule"], new["timezone"], now)[0] if t["enabled"] else None) if retime \
                    else old["next_run_at"]
                if old is None:
                    await conn.execute(
                        """insert into routine_triggers (id, routine_id, name, kind, schedule, enabled, max_attempts,
                               next_run_at, position) values ($1, $2, $3, 'cron', $4, $5, $6, $7, $8)""",
                        uuid.uuid4(), routine_id, t["name"], t["schedule"], t["enabled"], t["max_attempts"], nxt,
                        position,
                    )
                else:
                    await conn.execute(
                        """update routine_triggers set schedule = $2, enabled = $3, max_attempts = $4,
                               next_run_at = $5, position = $6 where id = $1""",
                        old["id"], t["schedule"], t["enabled"], t["max_attempts"], nxt, position,
                    )
            gone = [t["id"] for t in existing if t["name"] not in {f["name"] for f in found}]
            if gone:
                await conn.execute("delete from routine_triggers where id = any($1::uuid[])", gone)
            if not new["enabled"]:
                # Paused: pending follow-ups are dropped, so nothing fires late after a resume.
                await conn.execute("delete from routine_triggers where routine_id = $1 and kind = 'once'", routine_id)
            if versioned:
                await conn.execute(
                    """insert into routine_versions (routine_id, version, title, instructions, schedule, timezone,
                           changed_by, note, triggers) values ($1, $2, $3, $4, $5, $6, $7, $8, $9)""",
                    routine_id, version, new["title"], new["instructions"], found[0]["schedule"], new["timezone"],
                    changed_by, note, found,
                )
        await self._sync_routine(routine_id)
        # A run's chat takes the routine's agent and settings when the run starts; chats already made keep theirs.
        return await self._routine_changed(routine_id)

    async def set_routine_notes(
        self,
        routine_id: uuid.UUID,
        notes: str,
        append: bool = False,
        replace: str | None = None,
        changed_by: str = "agent",
    ) -> dict[str, Any]:
        """The routine's notes: what its agent learned and keeps between runs.

        `replace` swaps one exact passage for `notes` (empty `notes` removes it), so a correction edits the note it
        corrects instead of piling up beside it. Every change keeps the text it replaced in routine_notes_history
        (newest NOTES_HISTORY_KEEP per routine) for `routine_notes_history` and `restore_routine_notes`.
        """
        async with self.pool.acquire() as conn, conn.transaction():
            row = await conn.fetchrow("select notes from routines where id = $1 for update", routine_id)
            if row is None:
                raise NotFound("routine not found")
            before = row["notes"] or ""
            if replace is not None:
                old = replace.strip()
                if not old:
                    raise rtn.Invalid("say which passage to replace")
                found = before.count(old)
                if found != 1:
                    raise rtn.Invalid(
                        "that passage is not in the notes; copy it exactly (`krewd routines notes ID` shows them)"
                        if not found else
                        f"that passage is in the notes {found} times; give more of it so it matches once"
                    )
                text = _tidy_notes(_swap_passage(before, old, notes.strip()))
                change = "replace"
            elif append:
                text = ((before.rstrip() + "\n") if before.strip() else "") + notes.strip()
                change = "append"
            else:
                text, change = notes.strip(), "set"
            if len(text) > NOTES_MAX:
                raise rtn.Invalid(f"notes are limited to {NOTES_MAX} characters; tidy them up instead of appending")
            if text != before:
                await self._keep_notes(conn, routine_id, before, change, changed_by)
                await conn.execute("update routines set notes = $2, updated_at = now() where id = $1", routine_id, text)
        return await self._routine_changed(routine_id)

    async def _keep_notes(self, conn: Any, routine_id: uuid.UUID, before: str, change: str, by: str) -> None:
        await conn.execute(
            "insert into routine_notes_history (routine_id, notes, change, changed_by) values ($1, $2, $3, $4)",
            routine_id, before, change, by,
        )
        await conn.execute(
            """delete from routine_notes_history where routine_id = $1 and id not in
               (select id from routine_notes_history where routine_id = $1 order by id desc limit $2)""",
            routine_id, NOTES_HISTORY_KEEP,
        )

    async def routine_notes_history(self, routine_id: uuid.UUID) -> list[dict[str, Any]]:
        """Earlier texts of the notes, newest first: each is what the notes said before that change."""
        await self._routine_row(routine_id)
        rows = await self.pool.fetch(
            "select id, notes, change, changed_by, changed_at from routine_notes_history where routine_id = $1"
            " order by id desc", routine_id,
        )
        return [{"id": r["id"], "notes": r["notes"], "change": r["change"], "changed_by": r["changed_by"],
                 "changed_at": r["changed_at"].isoformat()} for r in rows]

    async def restore_routine_notes(self, routine_id: uuid.UUID, history_id: int, changed_by: str = "agent") -> dict[str, Any]:
        """Put back an earlier text of the notes; the current text is kept in the history too."""
        async with self.pool.acquire() as conn, conn.transaction():
            row = await conn.fetchrow("select notes from routines where id = $1 for update", routine_id)
            if row is None:
                raise NotFound("routine not found")
            old = await conn.fetchval(
                "select notes from routine_notes_history where id = $1 and routine_id = $2", history_id, routine_id
            )
            if old is None:
                raise NotFound("no such notes version for this routine")
            if old != (row["notes"] or ""):
                await self._keep_notes(conn, routine_id, row["notes"] or "", "restore", changed_by)
                await conn.execute("update routines set notes = $2, updated_at = now() where id = $1", routine_id, old)
        return await self._routine_changed(routine_id)

    async def delete_routine(self, routine_id: uuid.UUID) -> None:
        """Delete a routine and its run history. Its chat stays, as an ordinary task."""
        row = await self._routine_row(routine_id)
        await self.pool.execute("delete from routines where id = $1", routine_id)
        if row["session_id"]:
            await self.emit(row["session_id"], "routine", {"id": str(routine_id), "deleted": True})
            self.last_sent.pop(row["session_id"], None)
            await self.emit_session(row["session_id"])

    async def run_routine(self, routine_id: uuid.UUID, trigger: str | None = None) -> dict[str, Any]:
        """Run now, on top of the schedule, as one trigger (the first one by default)."""
        row = await self._routine_row(routine_id)
        cron = [t for t in await self._triggers(routine_id) if t["kind"] == "cron"]
        pick = next((t for t in cron if t["name"] == (trigger or "").strip().lower()), None) if trigger else cron[0]
        if pick is None:
            raise NotFound(f"no trigger called {trigger!r}; this routine has: {', '.join(t['name'] for t in cron)}")
        return await self._start_run(row, "manual", [{"trigger": pick, "attempt": 1, "max": pick["max_attempts"],
                                                       "reason": None}], None)

    async def follow_up(
        self, routine_id: uuid.UUID, minutes: float | None = None, at: datetime | None = None, reason: str = ""
    ) -> dict[str, Any]:
        """A run asks to be tried again later, as the next attempt of the trigger it runs for.

        Only during a run of the routine. Krewd counts the attempts and refuses past the trigger's limit, so an
        agent cannot keep retrying. A new follow-up replaces a pending one for the same trigger.
        """
        await self._routine_row(routine_id)
        run = await self.pool.fetchrow(
            "select * from routine_runs where routine_id = $1 and status = 'running' order by created_at desc limit 1",
            routine_id,
        )
        if run is None:
            raise Conflict("a follow-up can only be set during a run of this routine")
        names = run["trigger_names"] or []
        parent = await self.pool.fetchrow(
            "select * from routine_triggers where routine_id = $1 and kind = 'cron' and name = $2",
            routine_id, names[0] if names else "",
        )
        if parent is None:
            raise Conflict("this run's trigger no longer exists")
        attempt, limit = run["attempt"] + 1, run["max_attempts"]
        if attempt > limit:
            raise Conflict(f"no attempts left ({run['attempt']} of {limit}): stop and tell the owner it could not be done")
        now = datetime.now(UTC)
        if at is None:
            if minutes is None:
                raise rtn.Invalid("give minutes or a time")
            at = now + timedelta(minutes=minutes)
        if not now + timedelta(seconds=30) <= at <= now + timedelta(hours=12):
            raise rtn.Invalid("a follow-up must be between 1 minute and 12 hours from now")
        async with self.pool.acquire() as conn, conn.transaction():
            await conn.execute("delete from routine_triggers where parent_id = $1 and kind = 'once'", parent["id"])
            trigger_id = uuid.uuid4()
            await conn.execute(
                """insert into routine_triggers (id, routine_id, name, kind, enabled, max_attempts, next_run_at,
                       parent_id, attempt, reason) values ($1, $2, $3, 'once', true, $4, $5, $6, $7, $8)""",
                trigger_id, routine_id, parent["name"], limit, at, parent["id"], attempt, reason.strip()[:300] or None,
            )
        await self._sync_routine(routine_id)
        await self._routine_changed(routine_id)
        t = await self.pool.fetchrow("select * from routine_triggers where id = $1", trigger_id)
        return self._trigger_json(t, parent["name"])

    async def run_result(self, routine_id: uuid.UUID, result: str, reason: str) -> dict[str, Any]:
        """During a run: it did not do the job (failed) or waits for the owner's answer (waiting).

        The run ends as that status instead of done, and its chat is never deleted by a later run.
        """
        await self._routine_row(routine_id)
        run_id = await self.pool.fetchval(
            """update routine_runs set result = $2, result_reason = $3
               where id = (select id from routine_runs where routine_id = $1 and status = 'running'
                           order by created_at desc limit 1) returning id""",
            routine_id, result, reason.strip()[:300],
        )
        if run_id is None:
            raise Conflict("a result can only be given during a run of this routine")
        await self._routine_changed(routine_id)
        return await self._run_json(run_id)

    async def cancel_follow_up(self, routine_id: uuid.UUID, trigger_id: uuid.UUID) -> None:
        done = await self.pool.fetchval(
            "delete from routine_triggers where id = $1 and routine_id = $2 and kind = 'once' returning id",
            trigger_id, routine_id,
        )
        if not done:
            raise NotFound("no such follow-up")
        await self._sync_routine(routine_id)
        await self._routine_changed(routine_id)

    async def skip_runs(
        self, routine_id: uuid.UUID, trigger: str | None = None, runs: int | None = None, today: bool = False,
    ) -> dict[str, Any]:
        """Skip the next firings of one trigger (or every trigger): `runs` of them (0 clears the skip), or with
        `today` every firing left today in the routine's timezone, plus any retry still pending from today."""
        row = await self._routine_row(routine_id)
        cron = [t for t in await self._triggers(routine_id) if t["kind"] == "cron"]
        if trigger is not None:
            cron = [t for t in cron if t["name"] == trigger.strip().lower()]
            if not cron:
                raise NotFound(f"no trigger called {trigger!r}")
        if runs is None and not today:
            raise rtn.Invalid("give a number of runs to skip, or today")
        if runs is not None and not 0 <= runs <= 100:
            raise rtn.Invalid("skip 0 to 100 runs")
        tz = rtn.zone(row["timezone"])
        now = datetime.now(UTC)
        day = now.astimezone(tz).date()
        for t in cron:
            if today:
                count = sum(1 for w in rtn.next_runs(t["schedule"], row["timezone"], now, 200)
                            if w.astimezone(tz).date() == day)
                await self.pool.execute(
                    "delete from routine_triggers where parent_id = $1 and kind = 'once'", t["id"]
                )
            else:
                count = runs or 0
            await self.pool.execute("update routine_triggers set skip_runs = $2 where id = $1", t["id"], count)
        await self._sync_routine(routine_id)
        return await self._routine_changed(routine_id)

    async def _routine_changed(self, routine_id: uuid.UUID) -> dict[str, Any]:
        """Tell the apps: a `routine` event on the routine's chat, and the chat's own state."""
        routine = await self._routine_full(await self._routine_row(routine_id))
        if routine["session_id"]:
            sid = uuid.UUID(routine["session_id"])
            await self.emit(sid, "routine", routine)
            await self.emit_session(sid)
        return routine

    async def _run_chat(self, row: asyncpg.Record, lead: dict[str, Any], when: datetime) -> tuple[uuid.UUID, bool]:
        """The chat a run goes to, and whether it continues the chat of the attempt before it.

        Every run gets a new chat, like any task, named after the routine, the trigger and the day. A follow-up
        attempt continues in the chat (and agent session) of the attempt that asked for it. The chat made with
        the routine is used by its first run.
        """
        name = lead["trigger"]["name"]
        if lead["attempt"] > 1:
            prev = await self.pool.fetchval(
                """select rr.session_id from routine_runs rr join sessions s on s.id = rr.session_id
                   where rr.routine_id = $1 and rr.trigger_names[1] = $2 and rr.status <> 'skipped'
                   order by rr.created_at desc limit 1""",
                row["id"], name,
            )
            if prev:
                return prev, True
        if row["session_id"]:
            unused = await self.pool.fetchval(
                """select 1 from sessions s where s.id = $1 and s.run_chat and s.engine = $2
                   and not exists (select 1 from routine_runs rr where rr.session_id = s.id)
                   and not exists (select 1 from messages m where m.session_id = s.id)""",
                row["session_id"], row["engine"],
            )
            if unused:
                await self.pool.execute("update sessions set title = $2 where id = $1", row["session_id"],
                                        self._run_title(row, name, when))
                return row["session_id"], False
        session_id = await self._insert_session(
            self._run_title(row, name, when), row["engine"], row["mode"], row["auto_approve"], row["config"],
            title_locked=True, run_chat=True,
        )
        await self.pool.execute("update routines set session_id = $2 where id = $1", row["id"], session_id)
        return session_id, False

    @staticmethod
    def _run_title(row: asyncpg.Record, trigger: str, when: datetime) -> str:
        local = when.astimezone(rtn.zone(row["timezone"]))
        return f"{row['title']} · " + (f"{trigger} · " if trigger != "main" else "") + f"{local:%a %-d %b}"

    async def _clean_run_chats(self, routine_id: uuid.UUID, keep: uuid.UUID) -> None:
        """Delete the chats of this routine's earlier runs once a new run starts: their summaries stay in the runs.

        Kept: a run that failed, stopped, errored or waits for the owner (the owner deletes those), a chat the owner
        wrote in, pinned or archived, one that is busy, waits (waits.py) or has an approval waiting, and the chat a pending follow-up
        will continue. Chats from before run chats (one chat for every run) are never deleted here.
        """
        rows = await self.pool.fetch(
            """select s.id from sessions s
               where s.run_chat and s.id <> $2 and not s.pinned and not s.archived and s.status <> 'running'
                 and (exists (select 1 from routine_runs rr where rr.session_id = s.id and rr.routine_id = $1)
                      or exists (select 1 from routines r where r.id = $1 and r.session_id = s.id))
                 and not exists (select 1 from routine_runs rr where rr.session_id = s.id
                                 and (rr.status not in ('done', 'skipped') or rr.result is not null))
                 and not exists (select 1 from messages m where m.session_id = s.id and m.purpose is null)
                 and not exists (select 1 from approvals a where a.session_id = s.id and a.status = 'pending')
                 and not exists (select 1 from waits w where w.session_id = s.id and w.status in ('waiting', 'firing', 'woken', 'failed'))
                 and not exists (select 1 from routine_triggers t join routine_runs rr
                                   on rr.routine_id = t.routine_id and rr.trigger_names[1] = t.name
                                 where t.routine_id = $1 and t.kind = 'once' and rr.session_id = s.id)""",
            routine_id, keep,
        )
        for r in rows:
            try:
                await self.delete_session(r["id"])
                # Its own events went with it, so the apps hear it on the new run's chat.
                await self.emit(keep, "chat_deleted", {"id": str(r["id"])})
            except NotFound:
                pass
            except Exception:
                log.exception("could not delete run chat %s", r["id"])

    async def _start_run(
        self,
        row: asyncpg.Record,
        trigger: str,
        fired: list[dict[str, Any]],
        scheduled_for: datetime | None,
        skip_reason: str | None = None,
    ) -> dict[str, Any]:
        """One run for the triggers that fired together: [{trigger, attempt, max, reason}], the first leads."""
        run_id = uuid.uuid4()
        lead = fired[0]
        names = list(dict.fromkeys(f["trigger"]["name"] for f in fired))
        busy = await self.pool.fetchval(
            "select 1 from routine_runs where routine_id = $1 and status in ('queued', 'running') limit 1", row["id"]
        )
        if busy and trigger == "manual":
            raise Conflict("This routine's last run has not finished yet")
        if busy or skip_reason:
            await self.pool.execute(
                """insert into routine_runs (id, routine_id, session_id, trigger, version, scheduled_for, status,
                       summary, finished_at, trigger_names, attempt, max_attempts)
                   values ($1, $2, null, $3, $4, $5, 'skipped', $6, now(), $7, $8, $9)""",
                run_id, row["id"], trigger, row["version"], scheduled_for,
                skip_reason or "Skipped: the previous run had not finished.", names, lead["attempt"], lead["max"],
            )
            await self._routine_changed(row["id"])
            return await self._run_json(run_id)
        session_id, continued = await self._run_chat(row, lead, scheduled_for or datetime.now(UTC))
        message_id = uuid.uuid4()
        all_cron = [t for t in await self._triggers(row["id"]) if t["kind"] == "cron"]
        routine = db.routine_json(row)
        text = rtn.run_prompt(
            routine, str(run_id), trigger, datetime.now(UTC),
            triggers=[(f["trigger"]["name"], rtn.describe(f["trigger"]["schedule"] or "") if f["trigger"]["schedule"]
                       else None) for f in fired if f["trigger"]["name"] in names],
            attempt=lead["attempt"], max_attempts=lead["max"], reason=lead["reason"], notes=row["notes"],
            several=len(all_cron) > 1, continued=continued,
        )
        label = ", ".join(names) if names != ["main"] else ""
        dispatch = {
            "text": text,
            "meta": {"routine_id": str(row["id"]), "run_id": str(run_id), "title": row["title"], "trigger": trigger,
                     "version": row["version"], "triggers": names, "attempt": lead["attempt"], "max_attempts": lead["max"],
                     "continued": continued},
            "preview": ("Scheduled run" if trigger == "schedule" else "Run now")
                       + (f" ({label})" if label else "") + f": {row['title']}",
        }
        await self.pool.execute(
            """insert into routine_runs (id, routine_id, session_id, message_id, trigger, version, scheduled_for,
                   trigger_names, attempt, max_attempts, dispatch) values ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11)""",
            run_id, row["id"], session_id, message_id, trigger, row["version"], scheduled_for, names,
            lead["attempt"], lead["max"], dispatch,
        )
        await self.pool.execute("update routines set last_run_at = now() where id = $1", row["id"])
        await self._dispatch_job("routine", session_id, message_id, dispatch)
        await self._clean_run_chats(row["id"], session_id)
        await self._routine_changed(row["id"])
        return await self._run_json(run_id)

    async def _run_json(self, run_id: uuid.UUID) -> dict[str, Any]:
        row = await self.pool.fetchrow(
            """select r.*, m.event_seq from routine_runs r left join messages m on m.id = r.message_id
               where r.id = $1""",
            run_id,
        )
        return db.run_json(row)

    async def _run_started(self, message_id: uuid.UUID) -> None:
        routine_id = await self.pool.fetchval(
            """update routine_runs set status = 'running', started_at = now()
               where message_id = $1 and status = 'queued' returning routine_id""",
            message_id,
        )
        if routine_id:
            await self._routine_changed(routine_id)

    async def _run_finished(self, message_id: uuid.UUID, status: str, summary: str | None) -> None:
        routine_id = await self.pool.fetchval(
            """update routine_runs set status = case when $2 = 'done' then coalesce(result, 'done') else $2 end,
                   summary = coalesce($3, summary), finished_at = now()
               where message_id = $1 and status in ('queued', 'running') returning routine_id""",
            message_id,
            status,
            summary,
        )
        if routine_id:
            await self._routine_changed(routine_id)
            await self._run_alert(message_id)

    async def _run_alert(self, message_id: uuid.UUID) -> None:
        """A routine run ended: Action when it went well or waits for the owner, Urgent when it failed (Critical
        when the owner asked for an alarm on that routine). A failed or waiting run is also a Needs you card."""
        try:
            row = await self.pool.fetchrow(
                """select r.id, r.status, r.result_reason, r.summary, r.session_id, r.routine_id, t.title, t.alarm_on_fail
                   from routine_runs r join routines t on t.id = r.routine_id where r.message_id = $1""", message_id)
            if row is None:
                return
            level = run_level(row["status"], row["alarm_on_fail"])
            if level is None:
                return
            title = row["title"]
            reason = row["result_reason"] or _first_line(_plain(row["summary"] or ""), PREVIEW_MAX) or ""
            if row["status"] == "done":
                await self.alerts.close_routine_items(row["routine_id"])
                await self.alerts.notify("run_done", level, f"{title}: done", reason or "The run finished",
                                         session_id=row["session_id"], ref_id=str(row["id"]))
                return
            waiting = row["status"] == "waiting"
            link = f"krewd://chat/{row['session_id']}" if row["session_id"] else None
            await self.alerts.add_need(
                key=f"run:{row['id']}", title=f"{title}: {'waits for you' if waiting else 'run failed'}",
                source=reason or ("The run waits for your answer" if waiting else "The run did not do the job"),
                link=link, session_id=row["session_id"], routine_id=row["routine_id"], created_by="krewd",
                fixed_level=level,
            )
        except Exception:
            log.exception("alert for routine run message %s failed", message_id)

    async def _alert_chat(self, session_id: uuid.UUID, kind: str, level: str, title: str, body: str,
                          ref_id: str | None = None) -> None:
        """An alert about a chat; `{title}` in the title becomes the chat's title."""
        try:
            chat = await self.pool.fetchval("select title from sessions where id = $1", session_id) or "Krewd task"
            await self.alerts.notify(kind, level, title.replace("{title}", chat), body, session_id=session_id,
                                     ref_id=ref_id)
        except Exception:
            log.exception("%s alert for chat %s failed", kind, session_id)

    async def named_chats(self, text: str, exclude: uuid.UUID | None = None) -> list[dict[str, Any]]:
        """The Krewd chats a reply names by their full id (bare or as krewd://chat/<id>), with their titles, in
        order of first mention, so the app shows each as a link with its title."""
        ids: list[uuid.UUID] = []
        for match in CHAT_ID_RE.finditer(text or ""):
            try:
                found = uuid.UUID(match.group(1))
            except ValueError:
                continue
            if found != exclude and found not in ids:
                ids.append(found)
            if len(ids) >= 20:
                break
        if not ids:
            return []
        rows = await self.pool.fetch("select id, title, archived from sessions where id = any($1::uuid[])", ids)
        by_id = {r["id"]: r for r in rows}
        return [{"id": str(i), "title": by_id[i]["title"], "archived": by_id[i]["archived"]} for i in ids if i in by_id]

    async def _schedule_loop(self) -> None:
        while not self.closing:
            try:
                await self.run_due()
            except Exception:
                log.exception("scheduler pass failed")
            try:
                await self.fire_reminders()
            except Exception:
                log.exception("reminders pass failed")
            try:
                await self.alerts.tick()
            except Exception:
                log.exception("alerts pass failed")
            await asyncio.sleep(SCHEDULER_TICK)

    async def run_due(self, now: datetime | None = None) -> int:
        """Start every routine with a due trigger; triggers due together make one run.

        A cron trigger is claimed by moving its next_run_at first, so it fires once. A follow-up (once trigger)
        is deleted when it fires; while the routine's previous run is still going it waits a minute instead.
        """
        now = now or datetime.now(UTC)
        started = 0
        rows = await self.pool.fetch(
            """select t.* from routine_triggers t join routines r on r.id = t.routine_id
               where r.enabled and t.enabled and t.next_run_at <= $1 order by t.next_run_at""",
            now,
        )
        groups: dict[uuid.UUID, list[asyncpg.Record]] = {}
        for t in rows:
            groups.setdefault(t["routine_id"], []).append(t)
        for routine_id, due_triggers in groups.items():
            row = await self._routine_row(routine_id)
            busy = await self.pool.fetchval(
                "select 1 from routine_runs where routine_id = $1 and status in ('queued', 'running') limit 1",
                routine_id,
            )
            fired: list[dict[str, Any]] = []
            when: datetime | None = None
            for t in due_triggers:
                if t["kind"] == "once":
                    if busy:
                        await self.pool.execute(
                            "update routine_triggers set next_run_at = $2 where id = $1",
                            t["id"], now + timedelta(minutes=1),
                        )
                        continue
                    parent = await self.pool.fetchrow("select * from routine_triggers where id = $1", t["parent_id"])
                    claimed = await self.pool.fetchval(
                        "delete from routine_triggers where id = $1 returning id", t["id"]
                    )
                    if claimed and parent:
                        fired.append({"trigger": parent, "attempt": t["attempt"] or 2, "max": t["max_attempts"],
                                      "reason": t["reason"]})
                        when = when or t["next_run_at"]
                    continue
                due = rtn.latest_due(t["schedule"], row["timezone"], t["next_run_at"], now)
                following = rtn.next_runs(t["schedule"], row["timezone"], now)[0]
                claimed = await self.pool.fetchval(
                    "update routine_triggers set next_run_at = $3 where id = $1 and next_run_at = $2 returning id",
                    t["id"], t["next_run_at"], following,
                )
                if not claimed:
                    continue
                if t["skip_runs"] > 0:
                    left = await self.pool.fetchval(
                        """update routine_triggers set skip_runs = greatest(skip_runs - 1, 0) where id = $1
                           returning skip_runs""",
                        t["id"],
                    )
                    await self._start_run(
                        row, "schedule", [{"trigger": t, "attempt": 1, "max": t["max_attempts"], "reason": None}], due,
                        skip_reason="Skipped as you asked." + (f" {left} more to skip." if left else ""),
                    )
                    continue
                if now - due > rtn.CATCH_UP:
                    local = due.astimezone(rtn.zone(row["timezone"]))
                    await self._start_run(
                        row, "schedule", [{"trigger": t, "attempt": 1, "max": t["max_attempts"], "reason": None}], due,
                        skip_reason=f"Skipped: Krewd was not running at {local:%a %d %b %H:%M}.",
                    )
                    continue
                # A new firing of this trigger replaces a follow-up still pending from the last one.
                await self.pool.execute(
                    "delete from routine_triggers where parent_id = $1 and kind = 'once'", t["id"]
                )
                fired.append({"trigger": t, "attempt": 1, "max": t["max_attempts"], "reason": None})
                when = when or due
            await self._sync_routine(routine_id)
            if not fired:
                await self._routine_changed(routine_id)
                continue
            # Follow-ups lead (they carry the attempt count), then cron triggers in their order.
            fired.sort(key=lambda f: (f["attempt"] == 1, f["trigger"]["position"]))
            try:
                run = await self._start_run(row, "schedule", fired, when)
                started += 1 if run["status"] != "skipped" else 0
            except Exception:
                log.exception("could not start routine %s", routine_id)
        return started
