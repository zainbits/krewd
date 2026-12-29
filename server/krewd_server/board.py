"""The task board: cards the owner adds, a manager agent that plans them, and the rules for what runs when.

A card goes through Backlog, Assigned, In progress (with a state: starting, running, background, needs, stopping),
Paused, Review and Done. Each card has its own chat, whose id is the card's id. Chats started elsewhere never become
cards; what they use of the machine is counted (resources.py), and they can be stopped to make room.

- One agent, model and effort for the whole board (`board.engine`, `board.picks`), picked by the owner only.
- The manager is an ordinary chat with `krewd board` commands (board_prompts.py). It is not always on: it runs when the
  owner sweeps, replies on a card or opens the list of what could stop, and, unless that is off, when a card finishes
  or fails. The board in the database is its memory; every prompt it gets starts with the board as it is.
- `_fill` starts planned Assigned cards by themselves, in their order: at most one heavy card with one light one beside
  it, only when they fit in the free memory, and nothing while a card needs the owner. It never stops anything. The
  owner may start any card by hand; when it does not fit they pick what stops.
- A card goes to Review only when its agent says it is done (`krewd card done`); any other end of a turn needs the owner.
- Stopping a card ends its turn, closes the programs its chat started and the agent's process for that chat, and
  keeps the chat, so it goes on later in the same place.

The Hub mixes this class in (`class Hub(RemindersMixin, BoardMixin)`), so `self` here is the hub.
"""

from __future__ import annotations

import asyncio
import logging
import os
import re
import shlex
import time
import uuid
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from typing import TYPE_CHECKING, Any

from . import board_prompts as say
from . import context, refs, resources
from . import routines as rtn
from .acp import AcpError
from .projects import squash
from .routines import Invalid

if TYPE_CHECKING:
    import asyncpg

    from .hub import Runtime

log = logging.getLogger("krewd.board")

STAGES = ("backlog", "assigned", "progress", "paused", "review", "done")
FINISHED = ("review", "done")
NEWS = ("ask", "check", "answer")  # what the manager can have for the owner on a card, the most pressing first
GB = 1024**3
MB = 1024**2
RAM_MARGIN = 1 * GB  # left free next to what a card needs: the machine itself, and a wrong estimate
VRAM_MARGIN = 300 * MB
HEAVY_RAM, HEAVY_VRAM = 3 * GB, 1536 * MB  # from here on a card is heavy when nobody said
TOGETHER = 2  # cards the board starts by itself beside each other, one of them heavy at most
TICK = 15.0
RETRY = 60.0  # seconds between looks whether a waiting card fits now, while nothing runs
QUIET = 45.0  # seconds without any program before a card waiting for one is woken
STOP_WAIT = 15.0  # how long a stopped turn gets to end
DECIDE_MAX = 600.0  # the manager's time to pick the next card before the board follows its order
KEEP_DONE = timedelta(days=30)
KEEP_HISTORY = 200
SHOWN_USE = 200 * MB  # an idle chat outside the board that uses less is not worth a line
TITLE_MAX = 120
TEXT_MAX = 100_000
LINE_MAX = 200
THREAD_MAX = 60
FILES_MAX = 20

CARD_SQL = """select c.*, s.engine as chat_engine, s.status as chat_status, p.name as project, f.title as from_title,
       (select a.id from approvals a where a.session_id=c.session_id and a.status='pending'
        order by a.created_at limit 1) as approval_id,
       exists(select 1 from messages m where m.session_id = c.session_id and m.state = 'parked') as parked
   from board_cards c left join sessions s on s.id = c.session_id
        left join projects p on p.id = c.project_id and p.deleted_at is null
        left join sessions f on f.id = c.from_session"""


@dataclass
class Back:
    """Where a finished card was before the owner wrote in its chat again."""

    stage: str
    line: str
    since: int = 0  # when the turn that answers began, in clock ticks after boot (as `resources.Proc.start`)


@dataclass
class CardChat:
    """What a chat's runtime knows about its card, for the running turn."""

    id: uuid.UUID
    title: str
    done: str | None = None  # the agent said it is finished, with this line
    keep: bool = False  # ... and that its programs stay
    question: str | None = None  # what only the owner can answer
    waits: str | None = None  # the program it left working in the background
    back: Back | None = None  # it was finished: a turn that only answers takes it back there

    def new_turn(self) -> None:
        self.done = self.question = self.waits = None
        self.keep = False


@dataclass
class Taken:
    ram: int = 0
    vram: int = 0
    pids: set[int] = field(default_factory=set)  # its programs, without the agent's own process


@dataclass
class Use:
    """The machine's memory and what each chat takes of it."""

    ram_total: int
    ram_free: int
    gpu_total: int
    gpu_free: int
    chats: dict[uuid.UUID, Taken]
    snap: resources.Snapshot | None = None
    agents: set[int] = field(default_factory=set)
    others: list[dict[str, Any]] = field(default_factory=list)  # big programs of no chat: shown, never closed


def measure(chats: dict[str, uuid.UUID], roots: list[int]) -> Use:
    """Runs in a thread: about 0.3 s."""
    snap = resources.snapshot()
    agents = resources.family(snap, roots)
    taken: dict[uuid.UUID, Taken] = {}
    programs = resources.owners(snap, chats, agents)
    own = resources.cli_processes(snap, chats, agents)
    for pid, chat in {**programs, **own}.items():
        t = taken.setdefault(chat, Taken())
        t.ram += snap.procs[pid].mem
        t.vram += snap.procs[pid].vram
        if pid in programs:
            t.pids.add(pid)
    loose: dict[str, dict[str, Any]] = {}
    for p in snap.procs.values():
        if p.pid not in programs and p.pid not in own and p.pid not in agents:
            name = snap.tmux.sessions.get(p.pid) or p.comm
            entry = loose.setdefault(name, {"name": name, "ram": 0, "vram": 0})
            entry["ram"] += p.mem
            entry["vram"] += p.vram
    others = sorted((o for o in loose.values() if o["ram"] >= 700 * MB or o["vram"] >= 300 * MB),
                    key=lambda o: -(o["ram"] + o["vram"]))[:4]
    return Use(snap.ram_total, snap.ram_free, snap.gpu_total, max(snap.gpu_total - snap.gpu_used, 0), taken, snap,
               agents, others)


def one_line(text: str | None, limit: int = LINE_MAX) -> str:
    line = " ".join((text or "").split())
    return line if len(line) <= limit else line[: limit - 1].rstrip() + "…"


def with_cards(body: str, made: list[dict[str, Any]] | None) -> str:
    """An alert's words with the cards the turn put on the board."""
    if not made:
        return body
    if len(made) == 1:
        return f"{body}\n+ 1 card in Backlog: {one_line(made[0]['title'])}"
    return f"{body}\n+ {len(made)} cards in Backlog: {one_line(', '.join(c['title'] for c in made))}"


def match_project(text: str, projects: list[str]) -> str | None:
    """The known project a card's words name ("little pine house" is LittlePineHouse); the longest match wins."""
    words = [squash(w) for w in text.split()]
    found = None
    for name in projects:
        key = squash(name)
        if len(key) < 3 or (found and len(key) <= len(squash(found))):
            continue
        for start in range(len(words)):
            joined = ""
            for word in words[start:start + 5]:
                joined += word
                if joined == key:
                    found = name
                if len(joined) >= len(key):
                    break
    return found


def title_of(text: str) -> str:
    """A card's first title, from its words, until the manager or the owner gives it a better one."""
    first = next((line.strip(" #*-\t") for line in refs.strip(text).splitlines() if line.strip(" #*-\t")), "")
    first = one_line(first, 400)
    if len(first) > 70:
        cut = first[:70]
        first = (cut[: cut.rfind(" ")] if " " in cut[30:] else cut).rstrip(" ,.;:") + "…"
    return first[:1].upper() + first[1:]


def merge_order(now: list[Any], wanted: list[Any], fixed: set[Any]) -> list[Any]:
    """The manager's order with the owner's places kept: a fixed card stays where it is, the others fill the places
    around it, first the ones the manager named, then the rest as they were."""
    movable = [c for c in wanted if c in now and c not in fixed]
    movable += [c for c in now if c not in fixed and c not in movable]
    rest = iter(movable)
    return [c if c in fixed else next(rest) for c in now]


def krewd_command(command: Any) -> bool:
    """A single `krewd board ...` or `krewd card ...` call and nothing else: the board's own agents may always run it."""
    if isinstance(command, list):
        # Codex: ["bash", "-lc", "krewd card done ..."]
        command = command[-1] if len(command) == 3 and command[1] in ("-lc", "-c") else None
    if not isinstance(command, str) or re.search(r"[`\n\r]|\$[({]", command):
        return False
    try:
        lexer = shlex.shlex(command, posix=True, punctuation_chars=True)
        lexer.whitespace_split = True
        words = list(lexer)
    except ValueError:
        return False
    if any(w and set(w) <= set("();<>|&") for w in words):
        return False
    return len(words) >= 3 and words[0] == "krewd" and words[1] in ("board", "card")


def heavy(c: Any) -> bool:
    if c["heavy"] is not None:
        return c["heavy"]
    return need(c)[0] >= HEAVY_RAM or need(c)[1] >= HEAVY_VRAM


def need(c: Any) -> tuple[int, int]:
    """What a card is expected to take at most: the plan, else what it took before."""
    return (c["need_ram"] if c["need_ram"] is not None else c["peak_ram"],
            c["need_vram"] if c["need_vram"] is not None else c["peak_vram"])


def ready(c: Any) -> bool:
    """The board may start it by itself: planned, nothing to ask, and its prompt is the owner's or has their OK."""
    return bool(c["planned_at"]) and not c["asks"] and (c["session_id"] is not None or c["prompt_state"] in ("own", "ok"))


class BoardMixin:
    """Board methods of the Hub (see the module's docstring)."""

    def _board_init(self) -> None:
        self.board: dict[str, Any] = {"engine": None, "picks": {}, "context_limit": context.DEFAULT, "wakes": True,
                                      "session_id": None, "swept_at": None, "summary": ""}
        self.board_tasks: set[asyncio.Task] = set()
        self.board_lock = asyncio.Lock()  # one start or order change at a time
        self.board_poke = asyncio.Event()  # something changed: see what can start
        self.measure_use = measure  # tests put their own numbers here
        self.board_tidying: dict[uuid.UUID, asyncio.Task] = {}
        self.board_needing: set[uuid.UUID] = set()  # cards last shown as needing the owner
        self.board_sent: dict[str, Any] | None = None  # the board's last `board` event, to skip repeats
        self.board_suggest: dict[str, dict[str, Any]] = {}  # card id -> what the manager would stop for it
        self.board_thinking: set[str] = set()  # cards the manager looks for something to stop for
        self.board_deciding: float | None = None  # since when the manager picks the next card
        self.board_stopping = 0  # tasks the owner is stopping to make room: nothing else takes it meanwhile
        self.board_hold = False  # the manager said nothing should start now
        self.board_problem: str | None = None  # why the manager could not run last time
        self.board_news: dict[uuid.UUID, tuple[str, str]] = {}  # what the manager's turn has for the owner, by card
        self.board_limit_due = False  # a new context limit waits for the manager's turn to end
        self.board_quiet: dict[uuid.UUID, float] = {}
        self._board_filled = 0.0
        self._board_cleaned = 0.0

    # reading

    async def _board_load(self) -> None:
        row = await self.pool.fetchrow("select * from board where id = 1")
        self.board = {k: row[k] for k in self.board}
        self.board["picks"] = self.board["picks"] or {}
        if self.board["engine"] not in self.settings.engines:
            self.board["engine"] = self.settings.default_engine

    async def _board_save(self, **changes: Any) -> None:
        self.board.update(changes)
        sets = ", ".join(f"{k} = ${i}" for i, k in enumerate(changes, 1))
        await self.pool.execute(f"update board set {sets}, updated_at = now() where id = 1", *changes.values())

    async def _card_row(self, card_id: uuid.UUID) -> asyncpg.Record:
        from .hub import NotFound

        row = await self.pool.fetchrow(f"{CARD_SQL} where c.id = $1", card_id)
        if row is None:
            raise NotFound("card not found")
        return row

    async def _rows(self, *stages: str) -> list[asyncpg.Record]:
        return await self.pool.fetch(
            f"{CARD_SQL} where c.stage = any($1::text[]) order by c.position, c.stage_at", list(stages))

    def _state(self, c: Any) -> str | None:
        """A running card whose chat waits for the owner (an OK, a question, a sign-in) needs them too."""
        if c["state"] in ("running", "background") and c["session_id"] and (
                c["chat_status"] == "waiting" or self.owner_waits(c["session_id"])):
            return "needs"
        return c["state"]

    def _blocker(self, c):
        if self._state(c) != "needs":
            return None
        if c["approval_id"]:
            return {"kind": "approval", "id": str(c["approval_id"]), "text": "Review the pending approval"}
        if c["session_id"] and (actions := self.owner_actions(c["session_id"])):
            return actions[0]
        return c["blocker"] or {"kind": "review", "text": c["line"] or "Check the last reply"}

    def card_json(self, c: Any) -> dict[str, Any]:
        def iso(value: datetime | None) -> str | None:
            return value.isoformat() if value else None

        return {
            "id": str(c["id"]), "title": c["title"], "idea": c["idea"], "files": c["files"] or [], "prompt": c["prompt"],
            "prompt_state": c["prompt_state"], "guessed": c["guessed"], "project": c["project"],
            "project_id": str(c["project_id"]) if c["project"] else None, "project_locked": c["project_locked"],
            "stage": c["stage"], "ready": ready(c), "blocker": self._blocker(c),
            "state": self._state(c), "line": c["line"], "position": c["position"], "by_owner": c["by_owner"],
            "urgent": c["urgent"], "need_ram": c["need_ram"], "need_vram": c["need_vram"], "minutes": c["minutes"],
            "heavy": heavy(c) if c["heavy"] is not None or c["planned_at"] else None,
            "planned_at": iso(c["planned_at"]), "thread": c["thread"] or [], "asks": c["asks"],
            "progress": c["progress"], "session_id": str(c["session_id"]) if c["session_id"] else None,
            "engine": c["chat_engine"], "parked": c["parked"], "came_from": c["came_from"],
            "peak_ram": c["peak_ram"], "peak_vram": c["peak_vram"], "seconds": c["seconds"],
            "running_at": iso(c["running_at"]), "created_by": c["created_by"], "stage_at": iso(c["stage_at"]),
            # The chat whose agent added it, while that chat is there.
            "from_chat": {"id": str(c["from_session"]), "title": c["from_title"]} if c["from_session"] else None,
            "created_at": iso(c["created_at"]), "updated_at": iso(c["updated_at"]),
        }

    async def board_view(self) -> dict[str, Any]:
        """The board and its cards, as the apps load it."""
        rows = await self._rows(*STAGES)
        return {"board": await self._board_json(rows), "cards": [self.card_json(c) for c in rows]}

    async def _board_json(self, rows: list[Any]) -> dict[str, Any]:
        engine = self.settings.engines[self.board["engine"]]
        manager = await self._manager_session()
        running = [c for c in rows if c["stage"] == "progress"]
        blocked = next((c for c in running if self._state(c) == "needs"), None)
        big = next((c for c in running if heavy(c)), None)
        times = self._times(rows, blocked is not None)
        working = bool(manager and manager["status"] in ("running", "waiting"))
        midnight = datetime.now(rtn.zone(self.default_timezone)).replace(hour=0, minute=0, second=0, microsecond=0)
        wakes_today = await self.pool.fetchval(
            """select count(*) from messages where session_id = $1 and purpose = 'manager' and created_at >= $2
               and meta->>'kind' in ('finished', 'failed')""", self.board["session_id"], midnight) if manager else 0
        return {
            "engine": engine.id, "engine_name": engine.name,
            "picks": {e: await self._board_picks(e) for e in self.settings.engines},
            "context_limit": {"value": self.board["context_limit"], "default": context.DEFAULT, "min": context.LEAST,
                              "max": context.MOST, "supported": self._manager_window(engine.id) is not None},
            "wakes": self.board["wakes"], "wakes_today": wakes_today,
            "session_id": str(self.board["session_id"]) if manager else None,
            "status": "working" if working else "failed" if manager and manager["status"] == "error" else "asleep", "sweeping": working and await self._sweeping(),
            "usage": manager["usage"] if manager else None,
            "swept_at": self.board["swept_at"].isoformat() if self.board["swept_at"] else None,
            "note": self._board_note(rows, blocked, working), "problem": self.board_problem,
            "blocked": {"id": str(blocked["id"]), "title": blocked["title"]} if blocked else None,
            # A heavy card that runs: changes to a finished card wait for it, unless the owner sends them now.
            "heavy": {"id": str(big["id"]), "title": big["title"]} if big else None,
            "times": {str(k): v.isoformat() for k, v in times.items()},
            "projects": [p["name"] for p in await self.list_projects()],  # for apps before 0.68
            "suggest": self.board_suggest, "thinking": sorted(self.board_thinking),
        }

    async def _manager_session(self) -> dict[str, Any] | None:
        from .hub import NotFound

        if not self.board["session_id"]:
            return None
        try:
            return await self.get_session(self.board["session_id"])
        except NotFound:
            self.board["session_id"] = None  # its chat was deleted: the next sweep starts a new one
            return None

    async def _sweeping(self) -> bool:
        return bool(await self.pool.fetchval(
            """select 1 from messages m where m.session_id = $1 and m.purpose = 'manager' and m.meta->>'kind' = 'sweep'
               and m.meta->>'over' is null and m.state in ('queued', 'delivered') limit 1""", self.board["session_id"]))

    def _board_note(self, rows: list[Any], blocked: Any, working: bool) -> str:
        """The one line at the top of the board."""
        if blocked:
            kind = self._blocker(blocked)["kind"]
            action = {"question": "needs your answer", "approval": "needs your approval", "failure": "stopped",
                      "interrupted": "was interrupted", "review": "needs you to review its last reply"}.get(kind, "needs your attention")
            return f"“{blocked['title']}” {action}. Automatic starts are on hold."
        new = [c for c in rows if c["stage"] == "assigned" and not c["planned_at"] and not c["asks"]]
        asks = [c for c in rows if c["stage"] == "assigned" and (c["asks"] or c["prompt_state"] == "check")]
        parts = []
        if self.board_problem and not working:
            parts.append(self.board_problem)
        elif self.board["swept_at"]:
            at = self.board["swept_at"].astimezone(rtn.zone(self.default_timezone))
            day = "" if at.date() == datetime.now(at.tzinfo).date() else f" on {at.day} {at:%b}"
            parts.append(f"Swept at {at:%H:%M}{day}." + (f" {self.board['summary']}" if self.board["summary"] else ""))
        if new:
            parts.append(("One card is" if len(new) == 1 else f"{len(new)} cards are")
                         + (" new since: tap Sweep to plan " if self.board["swept_at"] else " waiting: tap Sweep to plan ")
                         + ("it." if len(new) == 1 else "them."))
        if asks:
            parts.append(("One card waits" if len(asks) == 1 else f"{len(asks)} cards wait") + " for your OK or answer.")
        return " ".join(parts) or "Assign a card, then tap Sweep: the manager plans it and puts it in order."

    def _times(self, rows: list[Any], blocked: bool) -> dict[uuid.UUID, datetime]:
        """When each running card should end and each planned one start, as far as the plans tell."""
        now = datetime.now(UTC)
        out: dict[uuid.UUID, datetime] = {}
        heavy_free: datetime | None = now
        for c in rows:
            if c["stage"] != "progress":
                continue
            end = None
            spent = (now - c["running_at"]).total_seconds() if c["running_at"] else 0
            if c["progress"] and c["progress"] >= 5 and spent > 30:
                end = now + timedelta(seconds=min(spent * (100 - c["progress"]) / c["progress"], 48 * 3600))
            elif c["minutes"]:
                end = c["running_at"] + timedelta(minutes=c["minutes"]) - timedelta(seconds=c["seconds"]) if c["running_at"] else None
                end = end if end and end > now else None  # it takes longer than planned: no one knows
            if end and self._state(c) != "needs":
                out[c["id"]] = end
            if heavy(c):
                heavy_free = end
        if blocked:
            return out
        for c in sorted((c for c in rows if c["stage"] == "assigned"), key=lambda c: c["position"]):
            if not ready(c) or not heavy(c):
                continue
            if heavy_free is None:
                break
            out[c["id"]] = heavy_free
            heavy_free = heavy_free + timedelta(minutes=c["minutes"]) if c["minutes"] else None
        return out

    async def board_changed(self) -> None:
        """Send the board's state (not the cards), unless it is the same as the last one sent."""
        state = await self._board_json(await self._rows(*STAGES))
        # Times move a little with every look: only a change of over a minute is news.
        still = {k: v for k, v in state.items() if k != "times"}
        old = self.board_sent
        if old and {k: v for k, v in old.items() if k != "times"} == still and old["times"].keys() == state["times"].keys() \
                and all(abs((datetime.fromisoformat(old["times"][k]) - datetime.fromisoformat(v)).total_seconds()) < 60
                        for k, v in state["times"].items()):
            return
        self.board_sent = state
        seq = await self.emit(None, "board", state)
        await self.pool.execute("delete from events where session_id is null and kind = 'board' and seq < $1", seq)

    async def card_changed(self, card_id: uuid.UUID) -> None:
        row = await self.pool.fetchrow(f"{CARD_SQL} where c.id = $1", card_id)
        card = self.card_json(row) if row else {"id": str(card_id), "deleted": True}
        seq = await self.emit(None, "card", card)
        await self.pool.execute(
            "delete from events where session_id is null and kind = 'card' and seq < $1 and payload->>'id' = $2",
            seq, str(card_id))
        needs = card.get("state") == "needs"
        if needs:
            self.board_needing.add(card_id)
        elif card_id in self.board_needing:
            self.board_needing.discard(card_id)
            self._look()  # answered or paused: others may start again
        await self.board_changed()

    async def owner_question(self, session_id: uuid.UUID) -> None:
        """A chat asks the owner something, or was answered (api.py): its card needs them, or goes on."""
        await self.emit_session(session_id)
        rt = self.runtimes.get(session_id)
        if rt and rt.card:
            await self.card_changed(rt.card.id)

    def _look(self) -> None:
        """See soon what can start."""
        self.board_hold = False
        self.board_poke.set()

    def _board_task(self, coro: Any) -> asyncio.Task:
        async def run() -> None:
            try:
                await coro
            except asyncio.CancelledError:
                raise
            except Exception:
                log.exception("board task failed")

        task = asyncio.create_task(run())
        self.board_tasks.add(task)
        task.add_done_callback(self.board_tasks.discard)
        return task

    # what the machine has free

    async def board_use(self) -> Use:
        rows = await self.pool.fetch(
            """select agent_session, id from sessions where agent_session is not null
               union select agent_session, session_id from session_agents where agent_session is not null""")
        roots = [os.getpid(), *(p.pid for p in self.procs.values() if p.pid)]
        return await asyncio.to_thread(self.measure_use, {r["agent_session"]: r["id"] for r in rows}, roots)

    def _room(self, use: Use, running: list[Any]) -> tuple[int, int]:
        """RAM and GPU memory free for one more card, with what the running cards are still expected to take."""
        ram, vram = use.ram_free - RAM_MARGIN, use.gpu_free - VRAM_MARGIN
        for c in running:
            taken = use.chats.get(c["session_id"], Taken())
            ram -= max(0, need(c)[0] - taken.ram)
            vram -= max(0, need(c)[1] - taken.vram)
        return max(ram, 0), max(vram, 0)

    async def board_resources(self) -> dict[str, Any]:
        """The numbers at the top of the board. Measured when asked, only while the board is on a screen."""
        use = await self.board_use()
        mine = {r["session_id"] for r in await self._rows("progress") if r["session_id"]} | {self.board["session_id"]}
        outside = [t for chat, t in use.chats.items() if chat not in mine
                   and (t.ram >= SHOWN_USE or t.vram >= SHOWN_USE or self._busy(chat))]
        return {
            "ram_total": use.ram_total, "ram_used": use.ram_total - use.ram_free, "gpu_total": use.gpu_total,
            "gpu_used": use.gpu_total - use.gpu_free,
            "outside": {"chats": len(outside), "ram": sum(t.ram for t in outside), "vram": sum(t.vram for t in outside)},
        }

    def _automatic_block(self, running: list[Any]) -> str | None:
        """Shared by automatic fill and manager choices. Manual starts have their own explicit override."""
        for card in running:
            state = self._state(card)
            if state == "needs":
                return f"Nothing starts while “{card['title']}” needs attention"
            if state == "stopping":
                return f"Wait for “{card['title']}” to stop"
        if self.board_stopping or len(running) >= TOGETHER:
            return "A card is stopping" if self.board_stopping else f"{len(running)} cards run already"
        return None

    def _misfit(self, c: Any, use: Use, running: list[Any]) -> tuple[str, str] | None:
        """Why a card does not fit now, in words; None: it does."""
        ram, vram = need(c)
        room = self._room(use, running)
        if ram and ram > room[0]:
            return "memory", f"It needs about {say.size(ram)} of RAM and only {say.size(room[0])} is free."
        if vram and use.gpu_total and vram > room[1]:
            return "memory", f"It needs about {say.size(vram)} on the GPU and only {say.size(room[1])} is free."
        big = next((r for r in running if heavy(r)), None)
        if big and heavy(c):
            return "heavy", f"“{big['title']}” is heavy too, and one heavy card runs at a time."
        return None

    async def _check(self, c: Any) -> dict[str, Any] | None:
        """The start check, from the server's own numbers; None: the card can start now."""
        running = [r for r in await self._rows("progress") if r["id"] != c["id"]]
        use = await self.board_use()
        times = self._times(running, False)
        ends = [times[r["id"]] for r in running if r["id"] in times and (heavy(r) or not any(heavy(x) for x in running))]
        wait = max(1, round((min(ends) - datetime.now(UTC)).total_seconds() / 60)) if ends else None
        if c["need_ram"] is None and not c["peak_ram"]:
            if not running:
                return None
            others = running[0]["title"] if len(running) == 1 else f"{len(running)} cards"
            reason, text = "unplanned", f"It is not planned yet, so I can't tell whether it fits beside “{others}”."
        else:
            fit = self._misfit(c, use, running)
            if fit is None:
                return None
            reason, text = fit
        first = next((r for r in await self._rows("assigned") if r["id"] != c["id"]), None)
        room = self._room(use, running)
        return {"reason": reason, "text": text, "minutes": wait, "need_ram": need(c)[0], "need_vram": need(c)[1],
                "free_ram": room[0], "free_vram": room[1], "ahead_of": first["title"] if first else None,
                "can_wait": bool(running)}

    # adding and changing cards (the owner, or an agent that adds an idea)

    async def board_add(
        self, idea: str, *, title: str | None = None, project: str | None = None, urgent: bool = False,
        assign: bool = False, attachments: list[str] | None = None, client_id: str | None = None, by: str = "owner",
        from_session: uuid.UUID | None = None,
    ) -> dict[str, Any]:
        if client_id:
            row = await self.pool.fetchrow(f"{CARD_SQL} where c.client_id = $1", client_id)
            if row:
                # Sent again after its answer got lost. Words the owner changed meanwhile are the ones that count.
                if idea.strip() != row["idea"] and not (attachments or row["files"] or row["session_id"]):
                    return await self.board_edit(row["id"], {"idea": idea})
                return self.card_json(row)
        idea = idea.strip()[:TEXT_MAX]
        if len(attachments or []) > FILES_MAX:
            raise Invalid(f"at most {FILES_MAX} files on a card")
        card_id = uuid.uuid4()
        # Files are saved under the card's id, which is its chat's id too.
        text, files, *_ = await self._content(card_id, idea, attachments, None, None, None)
        if not text and not files:
            raise Invalid("a card needs some words or a file")
        given = one_line(title, TITLE_MAX)
        name = given or title_of(text) or f"File: {files[0]['name']}"
        picked = one_line(project)
        if picked:
            project_id = await (self._project_named(picked) if by == "owner" else self._project_meant(picked))
        else:
            known = {p["name"]: uuid.UUID(p["id"]) for p in await self.list_projects()}
            project_id = known.get(match_project(f"{given} {refs.strip(text)}", list(known)))
        stage = "assigned" if assign else "backlog"
        row = await self.pool.fetchrow(
            """insert into board_cards (id, client_id, title, title_locked, idea, files, project_id, project_locked, stage,
                   urgent, created_by, position, from_session) values ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)
               on conflict (client_id) do nothing returning id""",
            card_id, client_id, name, bool(given), text, files, project_id, bool(picked) and by == "owner", stage, urgent, by,
            await self._place(stage, first=urgent or stage == "backlog"), from_session,
        )
        if row is None:  # the same card sent twice at once
            return self.card_json(await self.pool.fetchrow(f"{CARD_SQL} where c.client_id = $1", client_id))
        await self.projects_changed()
        await self.card_changed(card_id)
        return self.card_json(await self._card_row(card_id))

    async def _cards_made(self, session_id: uuid.UUID) -> list[dict[str, Any]]:
        """The cards this chat's agent added since its last turn ended, for `turn_end`. Each is told once."""
        rows = await self.pool.fetch(
            """update board_cards set from_shown = true where from_session = $1 and not from_shown
               returning id, title, created_at""", session_id)
        return [{"id": str(r["id"]), "title": r["title"]} for r in sorted(rows, key=lambda r: r["created_at"])]

    async def _place(self, stage: str, first: bool) -> float:
        edge = await self.pool.fetchval(
            f"select {'min' if first else 'max'}(position) from board_cards where stage = $1", stage)
        return 0.0 if edge is None else edge - 1 if first else edge + 1

    async def board_get(self, card_id: uuid.UUID) -> dict[str, Any]:
        return self.card_json(await self._card_row(card_id))

    async def board_edit(self, card_id: uuid.UUID, changes: dict[str, Any]) -> dict[str, Any]:
        """The owner's edits: title, project, urgent, idea (with `attachments`), prompt, and what it needs."""
        from .hub import Conflict

        c = await self._card_row(card_id)
        sets: dict[str, Any] = {}
        if "title" in changes:
            sets["title"], sets["title_locked"] = one_line(changes["title"], TITLE_MAX) or c["title"], True
        if "urgent" in changes:
            sets["urgent"] = changes["urgent"]
            if changes["urgent"] and c["stage"] == "assigned":
                sets["position"] = await self._place("assigned", first=True)
        if "idea" in changes or "attachments" in changes:
            if c["session_id"]:
                raise Conflict("Its agent has the idea already: write in its chat instead")
            text, files, *_ = await self._content(
                card_id, changes.get("idea", c["idea"]).strip()[:TEXT_MAX],
                changes.get("attachments", [f["path"] for f in c["files"]]), None, None, None, has=c["files"])
            if not text and not files:
                raise Invalid("a card needs some words or a file")
            # Another idea needs another plan.
            sets |= {"idea": text, "files": files, "prompt": None, "prompt_state": "none", "guessed": "", "planned_at": None,
                     "line": ""}
            if not c["title_locked"] and "title" not in sets:
                sets["title"] = title_of(text) or c["title"]
        if "prompt" in changes:
            if c["session_id"]:
                raise Conflict("Its agent has its prompt already: write in its chat instead")
            if not changes["prompt"].strip():
                raise Invalid("the prompt is empty")
            sets["prompt"] = changes["prompt"].strip()[:TEXT_MAX]
            if c["prompt_state"] in ("none", "own"):
                sets["prompt_state"] = "ok"
        await self._card_set(card_id, **sets)
        if "project" in changes:
            name = one_line(changes["project"])
            await self._give_project(await self._project_named(name) if name else None, card_id=card_id, by_owner=True)
        if c["session_id"] and "title" in sets:
            await self.update_session(c["session_id"], {"title": sets["title"]})
            rt = self.runtimes.get(c["session_id"])
            if rt and rt.card:
                rt.card.title = sets["title"]
        await self.card_changed(card_id)
        if c["stage"] == "assigned":
            self._look()
        return await self.board_get(card_id)

    async def _card_set(self, card_id: uuid.UUID, **sets: Any) -> None:
        if sets.get("state") in ("stopping", "running", "background"):
            sets["blocker"] = None
        if not sets:
            return
        names = ", ".join(f"{k} = ${i}" for i, k in enumerate(sets, 2))
        await self.pool.execute(f"update board_cards set {names}, updated_at = now() where id = $1", card_id, *sets.values())

    async def board_delete(self, card_id: uuid.UUID) -> None:
        """The card goes; its chat stays an ordinary chat."""
        c = await self._card_row(card_id)
        if c["stage"] == "progress":
            await self._stop_card(card_id, "paused", "")
            c = await self._card_row(card_id)
        if c["session_id"]:
            # Changes that waited for their turn: nothing will start them any more, so they are taken back.
            await self.pool.execute("update messages set state = 'withdrawn' where session_id = $1 and state = 'parked'",
                                    c["session_id"])
        await self.pool.execute("delete from board_cards where id = $1", card_id)
        rt = self.runtimes.get(c["session_id"]) if c["session_id"] else None
        if rt:
            rt.card = None
        await self.card_changed(card_id)
        if c["session_id"]:
            await self.emit_session(c["session_id"])
        self._look()

    async def board_move(self, card_id: uuid.UUID, stage: str, before: uuid.UUID | None = None,
                         placed: bool = False) -> dict[str, Any]:
        """The owner moves a card to a stage, or to a place in it (`placed`; `before`: the card it goes in front of,
        None: the end). To In progress is `board_start`."""
        from .hub import Conflict

        if stage not in STAGES or stage == "progress":
            raise Invalid("start a card to put it in progress")
        c = await self._card_row(card_id)
        if stage in ("paused", "review") and not c["session_id"]:
            raise Conflict("It has not started yet")
        if c["stage"] == "progress":
            await self._stop_card(card_id, stage, "Paused by you" if stage == "paused" else "")
        elif stage != c["stage"]:
            await self._to_stage(card_id, stage, first=stage in ("backlog", "review", "done", "paused") or c["urgent"])
        if stage == "done" and c["session_id"]:
            await self.pool.execute("update messages set state = 'withdrawn' where session_id = $1 and state = 'parked'",
                                    c["session_id"])
        if placed:
            async with self.board_lock:
                order = [r["id"] for r in await self._rows(stage) if r["id"] != card_id]
                order.insert(order.index(before) if before in order else len(order), card_id)
                await self._save_order(order)
                if stage == "assigned":
                    await self._card_set(card_id, by_owner=True)
        await self.card_changed(card_id)
        if stage == "assigned":
            self._look()
        return await self.board_get(card_id)

    async def _save_order(self, order: list[uuid.UUID]) -> None:
        await self.pool.executemany("update board_cards set position = $2 where id = $1",
                                    [(card, float(i)) for i, card in enumerate(order)])
        for card in order:
            await self.card_changed(card)

    async def _to_stage(self, card_id: uuid.UUID, stage: str, *, first: bool = False, state: str | None = None,
                        **sets: Any) -> None:
        """Move a card, with other changes in the same step; the time it was in progress is added up, and its place and
        marks start over."""
        sets.setdefault("blocker", None)
        sets.setdefault("by_owner", False)
        if stage != "assigned":
            sets.setdefault("came_from", None)
        more = "".join(f", {k} = ${i}" for i, k in enumerate(sets, 5))
        await self.pool.execute(
            f"""update board_cards set stage = $2, state = $3, position = $4, stage_at = now(), updated_at = now(),
                   progress = case when $2 in ('progress', 'paused') then progress end,
                   seconds = seconds + case when running_at is null then 0
                                            else extract(epoch from now() - running_at)::int end,
                   running_at = case when $2 = 'progress' then now() end{more} where id = $1""",
            card_id, stage, state, await self._place(stage, first), *sets.values())

    async def board_approve(self, card_id: uuid.UUID) -> dict[str, Any]:
        """The owner's OK on the manager's prompt: it starts when its turn comes."""
        from .hub import Conflict

        c = await self._card_row(card_id)
        if not c["prompt"]:
            raise Conflict("There is no prompt to OK yet")
        await self._card_set(card_id, prompt_state="ok", asks=False)
        if c["stage"] == "backlog":
            await self._to_stage(card_id, "assigned", first=c["urgent"])
        await self.card_changed(card_id)
        self._look()
        return await self.board_get(card_id)

    async def board_reply(self, card_id: uuid.UUID, text: str) -> dict[str, Any]:
        """The owner writes to the manager on a card: the manager wakes and acts on it."""
        c = await self._card_row(card_id)
        text = text.strip()[:TEXT_MAX]
        if not text:
            raise Invalid("write something first")
        await self._thread(c, "owner", text)
        await self._card_set(card_id, asks=False)
        await self.card_changed(card_id)
        await self._ask_manager("reply", say.REPLY.format(title=c["title"], id=str(card_id)[:8], text=text), card_id)
        return await self.board_get(card_id)

    async def _thread(self, c: Any, by: str, text: str) -> None:
        entry = {"by": by, "text": text, "at": datetime.now(UTC).isoformat()}
        await self._card_set(c["id"], thread=[*(c["thread"] or []), entry][-THREAD_MAX:])

    # starting

    async def board_start(self, card_id: uuid.UUID, how: str | None = None) -> dict[str, Any]:
        """The owner starts a card. When it does not fit, nothing happens yet and the check comes back; then `how` is
        "wait" (first in line, the board starts it) or "now" (start it anyway)."""
        from .hub import Conflict

        async with self.board_lock:
            c = await self._card_row(card_id)
            if c["stage"] == "progress":
                if self._state(c) != "needs" or c["state"] == "stopping":
                    return {"started": True, "card": self.card_json(c)}
                raise Conflict("It needs your answer: write in its chat")
            check = None if how == "now" else await self._check(c)
            if check is None:
                await self._start_card(c)
                return {"started": True, "card": await self.board_get(card_id)}
            if how == "wait":
                await self._to_stage(card_id, "assigned", first=True)
                # Waiting is an OK to start: only a card nobody planned still needs a sweep.
                await self._card_set(card_id, by_owner=True, **({"prompt_state": "ok"} if c["prompt_state"] == "check" else {}))
            elif c["stage"] == "backlog":
                await self._to_stage(card_id, "assigned")
        await self.card_changed(card_id)
        if how == "wait":
            self._look()
        return {"started": False, "check": check, "card": await self.board_get(card_id)}

    async def _start_card(self, c: Any, why: str = "") -> None:
        """Put a card in progress and its agent to work (board_lock is held)."""
        card_id = c["id"]
        await self._tidied(card_id)
        self._note_back(c)
        await self._to_stage(card_id, "progress", state="starting", line="Starting", said_done=False, keep_running=False,
                             asks=False)
        self.board_suggest.pop(str(card_id), None)
        self.board_quiet.pop(card_id, None)
        await self.card_changed(card_id)
        try:
            if c["session_id"] is None:
                await self._first_prompt(c)
            else:
                await self._carry_on(c["session_id"], say.CARRY_ON.format(why=why))
        except Exception as exc:
            log.exception("card %s did not start", card_id)
            await self._to_stage(card_id, "progress", state="needs", line=one_line(f"Could not start: {exc}"))
            await self.card_changed(card_id)

    async def _first_prompt(self, c: Any) -> None:
        picks = await self._board_picks(self.board["engine"])
        files = c["files"] or []
        written = c["prompt"] is not None and c["prompt_state"] in ("check", "ok")
        await self._insert_session(c["title"], self.board["engine"], picks["mode"], picks["auto_approve"], picks["config"],
                                   title_locked=True, session_id=c["id"])
        # The chat takes the card's project as it is in this moment: the owner may be changing it.
        await self.pool.execute(
            """with card as (update board_cards set session_id = id, updated_at = now() where id = $1 returning id, project_id)
               update sessions s set project_id = card.project_id from card where s.id = card.id""", c["id"])
        await self.emit_session(c["id"])
        self.runtimes.pop(c["id"], None)  # made before the chat had its card
        await self.send(c["id"], c["prompt"] if written else c["idea"], [f["path"] for f in files], files=files,
                        client_id=f"card-{c['id']}")

    async def _carry_on(self, session_id: uuid.UUID, text: str) -> None:
        """Work again in a card's chat: on the board's agent, with the messages that waited, else with [text]."""
        rt = await self._to_board_agent(session_id)
        waited = await self.pool.fetch(
            "update messages set state = 'queued' where session_id = $1 and state = 'parked' returning id", session_id)
        if waited:
            self._kick(rt)
        else:
            await self.send(session_id, text, delivery="queue", purpose="board", preview="Going on with the card")

    async def _to_board_agent(self, session_id: uuid.UUID) -> Runtime:
        rt = await self._runtime(session_id)
        if rt.engine != self.board["engine"]:
            picks = await self._board_picks(self.board["engine"])
            await self.switch_engine(session_id, self.board["engine"], picks["config"], picks["mode"], first=True)
            await self.pool.execute("update sessions set auto_approve = $2 where id = $1", session_id, picks["auto_approve"])
        return rt

    async def _fill(self) -> None:
        """Start what can start by itself: planned Assigned cards, in order, as long as they fit. Never stops anything."""
        self._board_filled = time.monotonic()
        async with self.board_lock:
            if self.board_hold or self.board_stopping or self.board_deciding is not None:
                return
            skipped: set[uuid.UUID] = set()
            while True:
                running = await self._rows("progress")
                if self._automatic_block(running):
                    return
                waiting = [c for c in await self._rows("assigned") if ready(c) and c["id"] not in skipped]
                if not waiting:
                    return
                use = await self.board_use()
                pick = next((c for c in waiting if self._misfit(c, use, running) is None), None)
                if pick is None:
                    return
                skipped.add(pick["id"])
                await self._start_card(pick)

    async def _card_message(self, rt: Runtime, when: str | None, resend: bool = False) -> bool:
        """The owner writes in the chat of a card that is not in progress. Returns whether the message waits: while a
        heavy card runs, changes go first in line, unless the owner sends them now. Else the card goes on at once."""
        if rt.card is None:
            return False
        c = await self._card_row(rt.card.id)
        if c["stage"] == "progress":
            return False
        if resend and c["stage"] == "paused":
            return True  # an edited or restored message of a paused card goes when the card goes on
        async with self.board_lock:
            busy = any(heavy(r) for r in await self._rows("progress"))
            if busy and when != "now" and c["heavy"] is not False:
                if c["stage"] != "assigned":
                    self._note_back(c)
                    await self._to_stage(c["id"], "assigned", first=True, by_owner=True, came_from=c["stage"],
                                         line="Your changes go first in line")
                    await self.pool.execute("update board_cards set planned_at = coalesce(planned_at, now()) where id = $1", c["id"])
                    await self.card_changed(c["id"])
                return True
            await self._tidied(c["id"])
            await self._to_board_agent(rt.id)
            self._note_back(c)
            await self._to_stage(c["id"], "progress", state="starting", line="Working on your message")
            await self.pool.execute("update messages set state = 'queued' where session_id = $1 and state = 'parked'", rt.id)
            await self.card_changed(c["id"])
        return False

    async def _card_message_gone(self, session_id: uuid.UUID) -> None:
        """The owner took back the changes that waited: the card returns to where it was."""
        rt = self.runtimes.get(session_id)
        if rt is None or rt.card is None:
            return
        c = await self._card_row(rt.card.id)
        left = await self.pool.fetchval(
            "select 1 from messages where session_id = $1 and state in ('parked', 'editing') limit 1", session_id)
        if c["stage"] == "assigned" and c["came_from"] and not left:
            await self._to_stage(c["id"], c["came_from"], first=True, line="", came_from=None)
            await self.card_changed(c["id"])

    def _note_back(self, c: Any) -> None:
        """A card goes in progress: remember where it was if it was finished (also while its message waited in line)."""
        rt = self.runtimes.get(c["session_id"])
        if rt is None or rt.card is None:
            return
        if c["stage"] in FINISHED:
            rt.card.back = Back(c["stage"], c["line"])
        elif c["came_from"] not in FINISHED:
            rt.card.back = None

    async def _only_answered(self, rt: Runtime) -> bool | None:
        """Whether the turn of a finished card that ends now, without a word to the board, was only an answer: None if
        not, else whether programs from before it still run. A program the turn itself left working makes it more than
        an answer: the owner should look."""
        card = rt.card
        if card is None or card.back is None or not (card.done is card.question is card.waits is None):
            return None
        since = card.back.since
        try:
            use = await self.board_use()
            mine = await self._working(use.chats.get(rt.id, Taken()).pids, use)
        except Exception:
            log.exception("could not see what chat %s left running", rt.id)
            return None
        if use.snap and any(use.snap.procs[p].start >= since for p in mine):
            return None
        return bool(mine)

    async def _working(self, mine: set[int], use: Use) -> set[int]:
        """Of a chat's programs, those that do its work: no services, and no build daemon, which idles for hours."""
        if not mine or not use.snap:
            return mine
        services = await asyncio.to_thread(resources.load_services, self.settings.services_file)
        mine = resources.split(use.snap, mine, services, use.agents)[0]
        return {p for p in mine if not resources.shared_name(use.snap.procs[p])}

    # stopping, and closing what a card left running

    async def _stop_card(self, card_id: uuid.UUID, to: str, line: str) -> None:
        """End a card's work for now: its turn, its programs and its agent's process; then move it to `to`."""
        c = await self._card_row(card_id)
        if c["stage"] != "progress":
            return
        await self._card_set(card_id, state="stopping", line="Stopping")
        await self.card_changed(card_id)
        kept: list[str] = []
        try:
            if c["session_id"]:
                # What the owner had queued is not lost: it goes when the card goes on.
                await self.pool.execute(
                    "update messages set state = 'parked' where session_id = $1 and state = 'queued' and purpose is null",
                    c["session_id"])
                kept = await self._stop_chat(c["session_id"])
        except Exception:
            log.exception("stopping card %s", card_id)
            line = line or "Stopped, but Krewd could not close everything it had started"
        if kept:
            line = one_line(f"{line}. Still running: {', '.join(kept)}".lstrip(". "))
        await self._to_stage(card_id, to, first=to != "assigned", line=line)
        await self.card_changed(card_id)
        self._look()

    async def _stop_chat(self, session_id: uuid.UUID) -> list[str]:
        """Stop a chat's turn and close what it started. Returns the names of what stays running, and why it may."""
        rt = await self._runtime(session_id)
        await self.cancel_waits_of(session_id)
        await self._stop_turn(rt)
        deadline = time.monotonic() + STOP_WAIT
        while rt.running and time.monotonic() < deadline:
            await asyncio.sleep(0.1)
        kept = await self._close_programs(session_id)
        await self._rest_agent(rt)
        return kept

    async def _close_programs(self, session_id: uuid.UUID) -> list[str]:
        kept: dict[int, str] = {}
        try:
            services = await asyncio.to_thread(resources.load_services, self.settings.services_file)
        except Exception as exc:
            # Without the list Krewd cannot tell a service from a leftover: closing nothing is the safe side.
            log.warning("could not read %s: %s", self.settings.services_file, exc)
            return ["everything it started (the services file could not be read)"]
        for _ in range(2):  # again: something may have started while the rest ended
            use = await self.board_use()
            mine = use.chats.get(session_id, Taken()).pids
            if use.snap is None or not mine:
                break
            gone, kept = await asyncio.to_thread(resources.split, use.snap, mine, services, use.agents)
            if not gone:
                break
            log.info("closing %d programs of chat %s: %s", len(gone), session_id,
                     ", ".join(sorted({use.snap.procs[p].comm for p in gone})))
            left = await resources.close([use.snap.procs[p] for p in gone])
            for p in left:
                kept[p.pid] = p.comm
        return sorted({name for name in kept.values() if name not in ("browser helper", "adb", "Krewd's own")})

    async def _rest_agent(self, rt: Runtime) -> None:
        """Let the agent end its own process for this chat; its session opens again with the next message."""
        proc = self.procs.get(rt.slot)
        if rt.running or not rt.agent_session or not proc or not proc.alive or rt.generation != proc.generation:
            return
        if "close" not in (proc.capabilities.get("sessionCapabilities") or {}):
            return
        try:
            await proc.request("session/close", {"sessionId": rt.agent_session}, timeout=30)
        except AcpError as exc:
            log.info("session/close for %s: %s", rt.id, exc)
        rt.generation = 0
        rt.forget_tools()

    async def _tidied(self, card_id: uuid.UUID) -> None:
        task = self.board_tidying.get(card_id)
        if task and task is not asyncio.current_task():
            await asyncio.gather(task, return_exceptions=True)

    def _tidy_later(self, card_id: uuid.UUID, session_id: uuid.UUID, keep: bool, finished: bool = True) -> None:
        """After a finished card's last turn: close what it left, note what it used, then see what is next. The manager
        is asked for that only when work was `finished`, not after an answer."""
        async def tidy() -> None:
            try:
                if not keep:
                    kept = await self._close_programs(session_id)
                    if kept:
                        await self._thread(await self._card_row(card_id), "krewd", f"Still running: {', '.join(kept)}")
                    await self._rest_agent(await self._runtime(session_id))
            finally:
                self.board_tidying.pop(card_id, None)
            await self.card_changed(card_id)
            if finished:
                await self._card_ended(card_id)
            else:
                self._look()

        self.board_tidying[card_id] = self._board_task(tidy())

    async def board_pause(self, card_id: uuid.UUID) -> dict[str, Any]:
        from .hub import Conflict

        c = await self._card_row(card_id)
        if c["stage"] != "progress":
            raise Conflict("It is not in progress")
        await self._stop_card(card_id, "paused", "Paused by you")
        return await self.board_get(card_id)

    # the list of what could stop

    async def board_stops(self, card_id: uuid.UUID, ask: bool = False) -> dict[str, Any]:
        """What could stop so that a card fits: the cards in progress and chats outside the board, the most freed
        first. `ask`: the owner just opened the list, so the manager says what it would stop."""
        c = await self._card_row(card_id)
        running = [r for r in await self._rows("progress") if r["id"] != card_id]
        use = await self.board_use()
        items = []
        cards = {r["session_id"]: r for r in running if r["session_id"]}
        for chat in {*cards, *use.chats}:
            if chat in (card_id, self.board["session_id"]):
                continue
            taken = use.chats.get(chat, Taken())
            card = cards.get(chat)
            busy = self._busy(chat)
            if not card and not busy and taken.ram < SHOWN_USE and taken.vram < SHOWN_USE:
                continue
            session = await self.pool.fetchrow("select title, engine, status from sessions where id = $1", chat)
            if session is None:
                continue
            rest = [r for r in running if r["session_id"] != chat]
            after = Use(use.ram_total, use.ram_free + taken.ram, use.gpu_total, use.gpu_free + taken.vram, use.chats)
            waits = session["status"] == "waiting" or self.owner_waits(chat) or bool(card and card["state"] == "needs")
            items.append({
                "session_id": str(chat), "card_id": str(card["id"]) if card else None, "title": session["title"],
                "engine": session["engine"], "ram": taken.ram, "vram": taken.vram,
                "status": "needs" if waits else "running" if busy or card else "idle",
                "line": card["line"] if card else "", "enough": self._misfit(c, after, rest) is None,
            })
        items.sort(key=lambda i: (not i["enough"], -(i["ram"] + i["vram"]) if not i["enough"] else i["ram"] + i["vram"]))
        issue = self._misfit(c, use, running)
        fits = issue[1] if issue else None
        key = str(card_id)
        if ask and fits and items and key not in self.board_thinking:
            self.board_suggest.pop(key, None)
            targets = "\n".join(
                f"[{i['session_id'][:8]}] {i['title']}: {say.size(i['ram'])} RAM, {say.size(i['vram'])} GPU; "
                f"{'on the board' if i['card_id'] else 'not on the board'}, {i['status']}"
                f"{'; ' + i['line'] if i['line'] else ''}; {'enough by itself' if i['enough'] else 'not enough by itself'}"
                for i in items)
            needs = f"{say.size(need(c)[0])} of RAM and {say.size(need(c)[1])} on the GPU"
            if await self._ask_manager("stop", say.STOP.format(title=c["title"], id=key[:8], needs=needs, room=fits,
                                                               targets=targets), card_id):
                self.board_thinking.add(key)
                await self.board_changed()
        return {"card": self.card_json(c), "fits": fits is None, "text": fits, "items": items, "others": use.others,
                "suggest": self.board_suggest.get(key), "thinking": key in self.board_thinking}

    async def board_stop_for(self, card_id: uuid.UUID, session_id: uuid.UUID) -> dict[str, Any]:
        """The owner picked what stops: stop it, close what it left, and start the card if it fits now."""
        c = await self._card_row(card_id)
        if session_id in (card_id, self.board["session_id"]):
            raise Invalid("that cannot stop for it")
        await self.get_session(session_id)
        other = await self.pool.fetchrow("select id from board_cards where session_id = $1 and stage = 'progress'", session_id)
        self.board_stopping += 1
        try:
            if other:
                await self._stop_card(other["id"], "paused", f"Stopped for “{one_line(c['title'], 60)}”")
            else:
                await self.cancel(session_id)
                await self._stop_chat(session_id)
            started = await self.board_start(card_id)
        finally:
            self.board_stopping -= 1
        self._look()
        return started

    # turns (called by the hub)

    async def _board_runtime(self, rt: Runtime) -> None:
        rt.manager = rt.id == self.board["session_id"]
        rt.own_process = rt.manager and self.settings.engines[rt.engine].gateway == "codex"
        row = await self.pool.fetchrow("select id, title from board_cards where session_id = $1", rt.id)
        rt.card = CardChat(row["id"], row["title"]) if row else None

    def _session_meta(self, rt: Runtime) -> dict[str, Any]:
        """The manager's own context limit, where the agent takes one per session (Claude Code; checked with
        claude-agent-acp 0.119). Codex has one per process only: see Runtime.own_process."""
        if not rt.manager or not context.has_limit(self.settings.engines[rt.engine]):
            return {}
        return {"_meta": {"claudeCode": {"options": {"env": {context.VARIABLE: str(self.board["context_limit"])}}}}}

    def _manager_window(self, engine_id: str) -> int | None:
        """The window the manager's context ring shows; None: its agent has no limit Krewd can set."""
        engine = self.settings.engines.get(engine_id)
        return self.board["context_limit"] if engine and (context.has_limit(engine) or engine.gateway == "codex") else None

    async def _board_preface(self, rt: Runtime, fresh: bool) -> str | None:
        """What Krewd puts in front of a prompt: the manager gets its rules and the board as it is now, every time;
        a card's agent gets the card rules when its session starts."""
        if rt.manager:
            return f"{say.MANAGER_RULES}\n\n---\n\n{await self.board_text()}"
        if rt.card and fresh:
            return say.CARD_RULES.format(title=rt.card.title)
        return None

    def _board_reminder(self, rt: Runtime) -> str:
        return say.CARD_REMINDER if rt.card else ""

    async def board_text(self, card_id: uuid.UUID | None = None) -> str:
        if card_id:
            return say.card_text(self.card_json(await self._card_row(card_id)), whole=True)
        rows = await self._rows(*STAGES)
        running = [c for c in rows if c["stage"] == "progress"]
        use = await self.board_use()
        ram, vram = self._room(use, running)
        room = (f"Free for one more card: {say.size(ram)} of {say.size(use.ram_total)} RAM, {say.size(vram)} of "
                f"{say.size(use.gpu_total)} GPU (what running cards still need is taken off).")
        history = await self.pool.fetch(
            """select h.*, p.name as project from board_history h
               left join projects p on p.id = h.project_id and p.deleted_at is null order by h.at desc limit 25""")
        now = datetime.now(rtn.zone(self.default_timezone))
        return say.board_text([self.card_json(c) for c in rows if c["stage"] != "done"], [dict(h) for h in history],
                              room, [p["name"] for p in await self.list_projects()], now)

    async def _board_turn_started(self, rt: Runtime, purpose: str | None) -> None:
        if rt.manager:
            self.board_news = {}
            await self.board_changed()
        if rt.card is None or purpose == "compact":
            return
        rt.card.new_turn()
        c = await self._card_row(rt.card.id)
        if c["state"] == "stopping":
            return
        if c["stage"] != "progress":  # its agent woke by itself, or another chat wrote to it
            self._note_back(c)
            await self._to_stage(c["id"], "progress", state="running", line="Working")
        else:
            line = {"starting": "Working", "needs": "Resuming"}.get(c["state"])
            await self._card_set(c["id"], state="running", **({"line": line} if line else {}))
        if rt.card.back and not rt.card.back.since:
            rt.card.back.since = int(time.clock_gettime(time.CLOCK_BOOTTIME) * os.sysconf("SC_CLK_TCK"))
        self.board_quiet.pop(c["id"], None)
        await self.card_changed(c["id"])

    async def _board_turn_ended(self, rt: Runtime, stop_reason: str, purpose: str | None, preview: str | None,
                                made: list[dict[str, Any]] | None = None) -> bool:
        """After a turn of the manager or a card, which [made] these cards. True: the board tells the owner itself, no
        ordinary alert."""
        if rt.manager:
            await self._manager_done(rt, stop_reason)
            return purpose == "manager"
        if purpose == "compact":
            return False
        # Measured first: it takes a moment, in which the owner can write again, pause the card or delete it.
        answered = await self._only_answered(rt) if stop_reason not in ("error", "cancelled") else None
        if rt.card is None:
            return False
        c = await self.pool.fetchrow(f"{CARD_SQL} where c.id = $1", rt.card.id)
        if c is None or c["stage"] != "progress":
            return False
        if c["state"] == "stopping":
            return True
        if stop_reason != "error" and await self.pool.fetchval(
                "select 1 from messages where session_id = $1 and state = 'queued' limit 1", rt.id):
            return True  # the next message goes on with it at once
        back, rt.card.back = rt.card.back, None
        if stop_reason == "cancelled":
            self._board_task(self._stop_card(c["id"], "paused", "You stopped it"))
            return True
        if stop_reason == "error":
            error = one_line(rt.last_error or "It stopped with an error")
            await self._card_set(c["id"], state="needs", line=error, blocker={"kind": "failure", "text": error})
            await self.card_changed(c["id"])
            await self._alert_chat(rt.id, "error", "action", "Stopped: {title}", with_cards(error, made))
            if self.board["wakes"] and not self.board_problem:
                await self._ask_manager("failed", say.FAILED.format(title=c["title"], id=str(c["id"])[:8], error=error), c["id"])
            return True
        if rt.card.done is not None:
            line = one_line(rt.card.done or preview or "Finished")
            await self._to_stage(c["id"], "review", first=True, line=line, said_done=True)
            await self._note_use(c["id"])
            self._tidy_later(c["id"], rt.id, rt.card.keep)
            await self.card_changed(c["id"])
            await self._alert_chat(rt.id, "finished", "action", "Ready for review: {title}", with_cards(line, made))
            return True
        if rt.card.waits is None and rt.card.question is None:
            rt.card.waits = await self.has_waits(rt.id)  # `krewd wait`
        if rt.card.waits is not None and rt.card.question is None:
            await self._card_set(c["id"], state="background", line=one_line(rt.card.waits))
            await self.card_changed(c["id"])
            return True
        if back and answered is not None:
            await self._to_stage(c["id"], back.stage, first=True, line=back.line)
            # What ran before the question stays: the agent had left it for the owner.
            self._tidy_later(c["id"], rt.id, keep=answered, finished=False)
            await self.card_changed(c["id"])
            return False  # the ordinary alert of a reply
        line = one_line(rt.card.question or preview or "It stopped without saying it is done")
        kind = "question" if rt.card.question else "review"
        await self._card_set(c["id"], state="needs", line=line,
                             blocker={"kind": kind, "text": rt.card.question or line})
        await self.card_changed(c["id"])
        title = "Needs you: {title}" if rt.card.question else "Check progress: {title}"
        await self._alert_chat(rt.id, "finished", "action", title, with_cards(line, made))
        return True

    async def _note_use(self, card_id: uuid.UUID) -> None:
        """What a finished card really used, for the next estimates."""
        await self.pool.execute(
            """insert into board_history (card_id, title, project_id, ram, vram, seconds, est_ram, est_vram, minutes)
               select id, title, project_id, peak_ram, peak_vram, seconds, need_ram, need_vram, minutes from board_cards where id = $1
               on conflict (card_id) do update set title = excluded.title, project_id = excluded.project_id, ram = excluded.ram,
                   vram = excluded.vram, seconds = excluded.seconds, at = now()""", card_id)
        await self.pool.execute(
            "delete from board_history where id not in (select id from board_history order by at desc limit $1)", KEEP_HISTORY)

    async def _card_ended(self, card_id: uuid.UUID) -> None:
        """A card finished: the manager picks what is next; without it, the board follows its order."""
        c = await self._card_row(card_id)
        running = await self._rows("progress")
        waiting = [r for r in await self._rows("assigned") if ready(r)]
        blocked = self._automatic_block(running)
        if self.board["wakes"] and waiting and not blocked and not self.board_problem and c["stage"] == "review":
            self.board_deciding = time.monotonic()
            if await self._ask_manager("finished", say.FINISHED.format(title=c["title"], id=str(card_id)[:8]), card_id):
                return
            self.board_deciding = None
        self._look()

    # the manager

    async def _board_picks(self, engine_id: str) -> dict[str, Any]:
        """The board's settings for an agent: its last ones here, else what the owner uses for new tasks."""
        picks = self.board["picks"].get(engine_id)
        if picks is None:
            picks = await self.pool.fetchval("select value from app_prefs where key = $1", f"engine.{engine_id}") or {}
        return {"config": {k: str(v) for k, v in (picks.get("config") or {}).items()}, "mode": picks.get("mode"),
                "auto_approve": bool(picks.get("auto_approve"))}

    async def _manager_chat(self) -> uuid.UUID:
        if await self._manager_session():
            return self.board["session_id"]
        picks = await self._board_picks(self.board["engine"])
        chat = await self._insert_session("Board manager", self.board["engine"], picks["mode"], picks["auto_approve"],
                                          picks["config"], title_locked=True)
        await self._board_save(session_id=chat)
        return chat

    async def _ask_manager(self, kind: str, text: str, card_id: uuid.UUID | None = None) -> bool:
        """Give the manager something to do. False: it cannot run now (signed out, say), and the board says so."""
        problem = self._problem(self.settings.engines[self.board["engine"]])
        if problem:
            before, self.board_problem = self.board_problem, one_line(f"The manager cannot run: {problem}")
            await self.board_changed()
            # A sweep or a stop list says so on the screen it was asked from.
            if kind not in ("sweep", "stop") and self.board_problem != before:
                await self._tell_owner("board", "The manager cannot run", problem, card_id)
            return False
        if kind in ("failed", "finished") and self.board["session_id"] and await self.pool.fetchval(
                "select 1 from waits where session_id=$1 and recovery is not null and status in ('failed','waiting','firing','woken')",
                self.board["session_id"]):
            return False
        chat = await self._manager_chat()
        await self.send(chat, text, delivery="queue", purpose="manager",
                        meta={"kind": kind, **({"card": str(card_id)} if card_id else {})},
                        preview={"sweep": "Sweeping the board", "stop": "Looking for what could stop"}.get(kind, "Looking at a card"))
        await self.board_changed()
        return True

    async def board_sweep(self) -> dict[str, Any]:
        from .hub import Conflict

        if not self.board["session_id"] or not await self._sweeping():
            if not await self._ask_manager("sweep", say.SWEEP):
                raise Conflict(self.board_problem or "The manager cannot run now")
        return await self._board_json(await self._rows(*STAGES))

    async def _manager_done(self, rt: Runtime, stop_reason: str) -> None:
        """A turn of the manager ended: what it was asked is over, also when it failed."""
        kinds = {}
        for m in await self.pool.fetch(
                "update messages set meta = meta || '{\"over\": true}' where id = any($1::uuid[]) and purpose = 'manager' "
                "returning meta", rt.turn_messages):
            kinds[m["meta"]["kind"]] = m["meta"].get("card")
        failed = stop_reason == "error"
        self.board_problem = one_line(f"The manager stopped: {rt.last_error or 'an error'}") if failed else None
        if "sweep" in kinds and stop_reason not in ("error", "cancelled"):
            await self._board_save(swept_at=datetime.now(UTC))
        if "stop" in kinds:
            self.board_thinking.discard(kinds["stop"])
        if "finished" in kinds:
            self.board_deciding = None
        if self.board_limit_due:
            await self._limit_changed()
        self.board_poke.set()  # not _look: "none" from the manager holds until something else changes
        await self.board_changed()
        news, self.board_news = self.board_news, {}
        if stop_reason != "cancelled":
            await self._manager_news(kinds, news, rt.last_error or "an error" if failed else None)

    def _news(self, card_id: uuid.UUID, what: str, text: str) -> None:
        """One thing per card for the owner: a question before a prompt to check, that before an answer."""
        had = self.board_news.get(card_id)
        if had is None or NEWS.index(what) <= NEWS.index(had[0]):
            self.board_news[card_id] = (what, text)

    async def _manager_news(self, kinds: dict[str, str | None], news: dict[uuid.UUID, tuple[str, str]],
                            error: str | None) -> None:
        """One alert for a whole turn of the manager. After a sweep: everything that waits for the owner. When it woke
        by itself: only what is new and needs them. Nothing for a stop list: the owner is looking at it."""
        asked = kinds.keys() & {"sweep", "reply"}  # the owner started it, so they hear when it is over
        if not kinds.keys() - {"stop"}:
            return
        cards = {c["id"]: c for c in await self._rows("assigned", "paused", "progress", "review", "done")}
        waits = {i: "ask" if c["asks"] else "check" for i, c in cards.items()
                 if c["asks"] or (c["stage"] == "assigned" and c["prompt_state"] == "check")}
        items = {i: (waits[i], text) for i, (what, text) in news.items() if what != "answer" and i in waits}
        if "sweep" in kinds:
            items |= {i: (what, cards[i]["line"]) for i, what in waits.items() if i not in items}
        if asked:
            items |= {i: n for i, n in news.items() if n[0] == "answer" and i in cards and i not in items}
        one = next(iter(items)) if len(items) == 1 else None
        counts = "; ".join(
            f"{len(names)} {word if len(names) == 1 else words}: {', '.join(names)}"
            for what, word, words in (("ask", "question for you", "questions for you"), ("check", "prompt to check", "prompts to check"),
                                      ("answer", "answer", "answers"))
            if (names := [f"“{cards[i]['title']}”" for i, n in items.items() if n[0] == what]))
        if error:
            await self._tell_owner("board", "The manager stopped", f"{one_line(error)}\n{counts}".strip(), one)
        elif one:
            title = {"ask": "The manager asks", "check": "Prompt to check", "answer": "The manager answered"}[items[one][0]]
            await self._tell_owner("board", f"{title}: {cards[one]['title']}", items[one][1], one)
        elif items:
            await self._tell_owner("board", "The board needs you", counts)
        elif "sweep" in kinds:
            await self._tell_owner("board_done", "Sweep done", self.board["summary"] or "Nothing needs you.")
        elif "reply" in kinds:
            card = cards.get(uuid.UUID(kinds["reply"])) if kinds["reply"] else None
            await self._tell_owner("board_done", "The manager read your reply", card["title"] if card else "", card and card["id"])

    async def _tell_owner(self, kind: str, title: str, body: str, card_id: uuid.UUID | None = None) -> None:
        """An alert about the board itself; a tap opens the card, or the board. `board_done` makes no sound."""
        try:
            await self.alerts.notify(kind, "action", title, body, ref_id=str(card_id) if card_id else None)
        except Exception:
            log.exception("alert about the board failed")

    async def board_compact(self) -> None:
        from .hub import Conflict

        if not await self._manager_session():
            raise Conflict("The manager has no context yet")
        await self.compact(self.board["session_id"])

    async def board_fresh(self) -> None:
        """The manager forgets its chat; it keeps the board."""
        from .hub import Conflict

        if not await self._manager_session():
            return
        rt = await self._runtime(self.board["session_id"])
        if rt.running:
            raise Conflict("The manager is working: try again when it is done")
        await self._drop_agent_session(rt)
        await self.emit_session(rt.id)
        await self.board_changed()

    async def board_settings(self, changes: dict[str, Any]) -> dict[str, Any]:
        """The owner's settings: `wakes`, `context_limit`, and `config`/`mode`/`auto_approve` of the board's agent."""
        if "wakes" in changes:
            await self._board_save(wakes=changes["wakes"])
            if not changes["wakes"] and self.board_deciding is not None:
                self.board_deciding = None  # the board follows its order from here
                self._look()
        if "context_limit" in changes:
            limit = changes["context_limit"] or context.DEFAULT
            if not context.LEAST <= limit <= context.MOST:
                raise Invalid(f"The context limit is between {context.LEAST:,} and {context.MOST:,} tokens")
            await self._board_save(context_limit=limit)
            await self._limit_changed()
        mine = {k: changes[k] for k in ("config", "mode", "auto_approve") if k in changes}
        if mine:
            await self._new_picks(mine)
        await self.board_changed()
        return await self._board_json(await self._rows(*STAGES))

    async def _new_picks(self, changes: dict[str, Any]) -> None:
        engine = self.board["engine"]
        old = await self._board_picks(engine)
        new = {**old, **changes, "config": {**old["config"], **(changes.get("config") or {})}}
        await self._board_save(picks={**self.board["picks"], engine: new})
        chats = [c["session_id"] for c in await self._rows("assigned", "progress", "paused", "review") if c["session_id"]]
        for chat in [*chats, *([self.board["session_id"]] if self.board["session_id"] else [])]:
            row = await self.pool.fetchrow("select engine, config_wanted from sessions where id = $1", chat)
            if row is None or row["engine"] != engine:
                continue
            # A chat whose own model or effort the owner changed keeps that; the others follow the board.
            own = row["config_wanted"] or {}
            config = {k: v for k, v in new["config"].items() if own.get(k) in (None, old["config"].get(k))}
            follow = {k: v for k, v in (("config", config), ("mode", new["mode"])) if v}
            try:
                await self.update_session(chat, {**follow, "auto_approve": new["auto_approve"]})
            except AcpError as exc:
                log.warning("could not change the settings of chat %s: %s", chat, exc)

    async def _limit_changed(self) -> None:
        """The manager runs with its new context limit from its next turn on."""
        self.board_limit_due = False
        if not await self._manager_session():
            return
        rt = await self._runtime(self.board["session_id"])
        if rt.running:
            self.board_limit_due = True
            return
        if rt.own_process:
            proc = self.procs.get(rt.slot)
            if proc and proc.alive:
                await proc.stop()
        else:
            await self._rest_agent(rt)
        await self.emit_session(rt.id)

    async def board_engine(self, engine: str, running: str = "switch") -> dict[str, Any]:
        """The owner moves the whole board to another agent. Cards in progress go on with it in the same chat
        ("switch"), or finish on the agent they have ("finish"); all others start or go on with the new one."""
        from .hub import NotFound

        if engine not in self.settings.engines:
            raise NotFound(f"unknown agent {engine}")
        if engine == self.board["engine"]:
            return await self._board_json(await self._rows(*STAGES))
        async with self.board_lock:
            self.board_problem, self.board_deciding = None, None
            self.board_thinking.clear()
            await self._board_save(engine=engine, picks={**self.board["picks"], engine: await self._board_picks(engine)})
            if await self._manager_session():
                picks = await self._board_picks(engine)
                await self.switch_engine(self.board["session_id"], engine, picks["config"], picks["mode"], first=True, fresh=True)
                await self.pool.execute("update sessions set auto_approve = $2 where id = $1", self.board["session_id"],
                                        picks["auto_approve"])
            if running == "switch":
                for c in await self._rows("progress"):
                    if c["session_id"] and c["state"] != "stopping":
                        queued = await self.pool.fetchval(
                            "select 1 from messages where session_id = $1 and state = 'queued' and purpose is null", c["session_id"])
                        await self._to_board_agent(c["session_id"])
                        if c["state"] != "needs" and not queued:
                            await self.send(c["session_id"], say.SWITCHED, delivery="queue", purpose="board",
                                            preview=f"Going on with {self._engine_name(engine)}")
        self._look()
        await self.board_changed()
        return await self._board_json(await self._rows(*STAGES))

    # what the agents say (`krewd board`, `krewd card`)

    async def _named_card(self, prefix: str) -> asyncpg.Record:
        key = (prefix or "").strip().strip("[]").lower()
        if not re.fullmatch(r"[0-9a-f-]{4,36}", key):
            raise Invalid(f"{prefix!r} is not a card id")
        rows = await self.pool.fetch(f"{CARD_SQL} where c.id::text like $1", key + "%")
        if len(rows) != 1:
            raise Invalid(f"{prefix!r} matches {len(rows)} cards")
        return rows[0]

    async def board_agent(self, session_id: uuid.UUID | None, action: str, a: dict[str, Any]) -> dict[str, Any]:
        """One `krewd board` or `krewd card` command, from the chat it runs in."""
        from .hub import Conflict

        rt = await self._runtime(session_id) if session_id else None
        if action == "show":
            card = (await self._named_card(a["card"]))["id"] if a.get("card") else None
            return {"text": await self.board_text(card)}
        if action == "add":
            card = await self.board_add(a.get("text") or "", title=a.get("title"), project=a.get("project"), by="agent",
                                        from_session=rt.id if rt else None)
            shown = "\nThe owner sees the card under your reply when this turn ends." if rt else ""
            return {"text": f"Added to the Backlog: {card['title']} ({card['id'][:8]}){shown}", "card": card}
        if action in ("done", "needs", "wait", "progress"):
            if rt is None or rt.card is None:
                raise Conflict("This chat does not work on a card of the board")
            return await self._card_says(rt, action, a)
        if rt is None or not rt.manager:
            raise Conflict("Only the board's manager can do that")
        return await getattr(self, f"_say_{action.replace('-', '_')}")(a)

    async def _card_says(self, rt: Runtime, action: str, a: dict[str, Any]) -> dict[str, Any]:
        text = one_line(a.get("text"))
        card = rt.card
        assert card is not None
        if action == "done":
            card.done, card.keep, card.question, card.waits = text, bool(a.get("keep")), None, None
            return {"text": "Noted. The card moves to Review when this turn ends."}
        if not text:
            raise Invalid("say it in one line")
        if action == "needs":
            card.question, card.done = a["text"].strip()[:4000], None
            return {"text": "Noted. Ask it in your reply too, then end your turn."}
        if action == "wait":
            card.waits, card.done = text, None
            return {"text": "Noted. End your turn; Krewd wakes you when your programs end."}
        sets: dict[str, Any] = {"line": text}
        if a.get("of"):
            sets["progress"] = max(0, min(100, round(100 * (a.get("n") or 0) / a["of"])))
        await self._card_set(card.id, **sets)
        await self.card_changed(card.id)
        return {"text": "Noted."}

    async def _say_plan(self, a: dict[str, Any]) -> dict[str, Any]:
        c = await self._named_card(a["card"])
        if c["stage"] not in ("assigned", "paused"):
            raise Invalid(f"“{c['title']}” is in {c['stage']}: only Assigned and Paused cards are planned")
        sets: dict[str, Any] = {}
        if a.get("title") and not c["title_locked"]:
            sets["title"] = one_line(a["title"], TITLE_MAX)
        if a.get("why"):
            sets["line"] = one_line(a["why"])
        if a.get("ask"):
            await self._thread(c, "manager", a["ask"].strip()[:4000])
            sets |= {"asks": True, "line": one_line(a["ask"])}
            self._news(c["id"], "ask", a["ask"].strip())
        numbers = {"need_ram": a.get("ram"), "need_vram": a.get("gpu")}
        sets |= {k: round(v * GB) for k, v in numbers.items() if v is not None}
        if a.get("minutes"):
            sets["minutes"] = a["minutes"]
        if a.get("heavy") is not None:
            sets["heavy"] = a["heavy"]
        if a.get("full") and a.get("prompt"):
            raise Invalid("either --full or a prompt, not both")
        if c["session_id"] is None:
            if a.get("full"):
                sets |= {"prompt": None, "prompt_state": "own", "guessed": ""}
            elif a.get("prompt"):
                # The same prompt again keeps the owner's OK.
                same = (c["prompt"] or "").strip() == a["prompt"].strip()
                if not (same and c["prompt_state"] == "ok"):
                    sets |= {"prompt": a["prompt"].strip()[:TEXT_MAX], "prompt_state": "check", "guessed": (a.get("guessed") or "").strip()[:2000]}
        state = sets.get("prompt_state", c["prompt_state"])
        ram = sets.get("need_ram", c["need_ram"])
        if not a.get("ask"):
            if ram is None or sets.get("need_vram", c["need_vram"]) is None:
                raise Invalid("say what it needs: --ram GB --gpu GB")
            if c["session_id"] is None and state == "none":
                raise Invalid("say --full (the idea is a full prompt) or give your prompt with --prompt-file")
            sets["planned_at"] = datetime.now(UTC)
        await self._card_set(c["id"], **sets)
        if sets.get("prompt") and sets["prompt"] != c["prompt"]:  # the same prompt again is no news
            self._news(c["id"], "check", c["line"] if "line" not in sets else sets["line"])
        kept = ""
        if name := one_line(a.get("project")):
            meant = None if c["project_locked"] else await self._project_meant(name)
            # Checked again as it is written: the owner may pick one in this moment.
            if meant is None or not await self._give_project(meant, card_id=c["id"]):
                kept = " Its project stays as it is: the owner picked it."
        await self.card_changed(c["id"])
        c = await self._card_row(c["id"])
        told = "it waits for the owner's answer" if c["asks"] else "it waits for the owner's OK" if state == "check" else "it can start"
        return {"text": f"Planned “{c['title']}”: {told}.{kept}"}

    async def _say_order(self, a: dict[str, Any]) -> dict[str, Any]:
        wanted = [(await self._named_card(p))["id"] for p in a.get("cards") or []]
        async with self.board_lock:
            rows = await self._rows("assigned")
            order = merge_order([c["id"] for c in rows], wanted, {c["id"] for c in rows if c["by_owner"] or c["urgent"]})
            await self._save_order(order)
        titles = {c["id"]: c["title"] for c in rows}
        return {"text": "The order now:\n" + "\n".join(f"{i}. {titles[card]}" for i, card in enumerate(order, 1))}

    async def _say_next(self, a: dict[str, Any]) -> dict[str, Any]:
        from .hub import Conflict

        if (a.get("card") or "").lower() == "none":
            self.board_hold = True
            if a.get("why"):
                await self._board_save(summary=one_line(a["why"]))
                await self.board_changed()
            return {"text": "Nothing starts now."}
        async with self.board_lock:
            c = await self._named_card(a["card"])
            running = await self._rows("progress")
            if c["stage"] != "assigned" or not ready(c):
                raise Conflict(f"“{c['title']}” cannot start by itself: it is not planned, or waits for the owner")
            if blocked := self._automatic_block(running):
                raise Conflict(blocked)
            if misfit := self._misfit(c, await self.board_use(), running):
                raise Conflict(f"“{c['title']}” does not fit now. {misfit[1]} Pick another, or none.")
            await self._start_card(c)
        return {"text": f"Started “{c['title']}”."}

    async def _say_suggest_stop(self, a: dict[str, Any]) -> dict[str, Any]:
        c = await self._named_card(a["card"])
        key = (a.get("target") or "").strip().strip("[]").lower()
        rows = await self.pool.fetch("select id, title from sessions where id::text like $1", key + "%") if len(key) >= 4 else []
        if len(rows) != 1:
            raise Invalid(f"{key!r} matches {len(rows)} tasks")
        self.board_suggest[str(c["id"])] = {"session_id": str(rows[0]["id"]), "why": one_line(a.get("why"), 300)}
        self.board_thinking.discard(str(c["id"]))
        await self.board_changed()
        return {"text": f"The owner sees it: stop “{rows[0]['title']}”."}

    async def _say_answer(self, a: dict[str, Any]) -> dict[str, Any]:
        c = await self._named_card(a["card"])
        if not (a.get("text") or "").strip():
            raise Invalid("write the answer")
        await self._thread(c, "manager", a["text"].strip()[:4000])
        self._news(c["id"], "answer", a["text"].strip())
        await self.card_changed(c["id"])
        return {"text": "The owner sees it on the card."}

    async def _say_say(self, a: dict[str, Any]) -> dict[str, Any]:
        await self._board_save(summary=one_line(a.get("text")))
        await self.board_changed()
        return {"text": "It is at the top of the board."}

    # over time

    async def _board_loop(self) -> None:
        """Starts what can start when something changed; every TICK looks at what the running cards use."""
        while not self.closing:
            try:
                await asyncio.wait_for(self.board_poke.wait(), TICK)
                poked = True
            except TimeoutError:
                poked = False
            self.board_poke.clear()
            try:
                if poked:
                    await self._fill()
                else:
                    await self._board_tick()
            except Exception:
                log.exception("board pass failed")

    async def _board_tick(self) -> None:
        if self.board_deciding is not None and time.monotonic() - self.board_deciding > DECIDE_MAX:
            log.warning("the board's manager took too long: following its last order")
            self.board_deciding = None
            self._look()
        running = await self._rows("progress")
        if running:
            use = await self.board_use()
            for c in running:
                await self._sample(c, use)
            await self.board_changed()
        elif not self.board_hold and time.monotonic() - self._board_filled > RETRY \
                and any(ready(c) for c in await self._rows("assigned")):
            self.board_poke.set()  # it did not fit before; memory may be free now
        if time.monotonic() - self._board_cleaned > 3600 or not self._board_cleaned:
            self._board_cleaned = time.monotonic()
            await self._projects_clean()
            for r in await self.pool.fetch("delete from board_cards where stage = 'done' and stage_at < $1 returning id, session_id",
                                           datetime.now(UTC) - KEEP_DONE):
                rt = self.runtimes.get(r["session_id"])
                if rt:
                    rt.card = None
                await self.card_changed(r["id"])

    async def _sample(self, c: Any, use: Use) -> None:
        """A running card's highest use, and whether the program it waits for has ended."""
        taken = use.chats.get(c["session_id"], Taken())
        if taken.ram > c["peak_ram"] or taken.vram > c["peak_vram"]:
            await self.pool.execute(
                """update board_cards set peak_ram = greatest(peak_ram, $2), peak_vram = greatest(peak_vram, $3)
                   where id = $1""", c["id"], taken.ram, taken.vram)
        if c["state"] != "background" or not c["session_id"] or await self.has_waits(c["session_id"]):
            return  # a `krewd wait` wakes the chat itself
        if await self._working(taken.pids, use):
            self.board_quiet.pop(c["id"], None)
        elif time.monotonic() - self.board_quiet.setdefault(c["id"], time.monotonic()) >= QUIET:
            self.board_quiet.pop(c["id"], None)
            rt = await self._runtime(c["session_id"])
            if not rt.running:
                await self.send(rt.id, say.BACKGROUND_OVER.format(what=c["line"]), delivery="queue", purpose="board",
                                preview="What it waited for has ended")

    async def _board_recover(self, interrupted: set[uuid.UUID]) -> None:
        """After a restart: turns are gone, chats and detached programs are not."""
        for c in await self._rows("progress"):
            queued = c["session_id"] and await self.pool.fetchval(
                "select 1 from messages where session_id = $1 and state in ('queued', 'steering')", c["session_id"])
            if c["session_id"] is None:
                await self._to_stage(c["id"], "assigned", first=True, line="Krewd restarted before it started")
            elif c["state"] == "stopping":
                await self._to_stage(c["id"], "paused", first=True, line="Stopped; Krewd restarted meanwhile")
            elif c["session_id"] in interrupted or (c["state"] in ("starting", "running") and not queued):
                await self._card_set(c["id"], state="needs", line="Krewd restarted while it worked.",
                                     blocker={"kind": "interrupted", "text": "Check progress before resuming."})
        await self.pool.execute(
            """update messages set meta = meta || '{"over": true}' where purpose = 'manager' and state = 'delivered'
               and meta->>'over' is null""")
        for c in await self._rows("progress"):
            if self._state(c) == "needs":
                self.board_needing.add(c["id"])
        self.board_poke.set()

    # a card's chat is deleted

    async def _card_chat_going(self, session_id: uuid.UUID) -> uuid.UUID | None:
        return await self.pool.fetchval("select id from board_cards where session_id = $1", session_id)

    async def _card_chat_gone(self, card_id: uuid.UUID | None, session_id: uuid.UUID) -> None:
        """Without its chat a card that was not finished is an idea again; a finished one keeps its place."""
        if self.board["session_id"] == session_id:
            self.board["session_id"] = None
            await self.board_changed()
        if card_id is None:
            return
        c = await self._card_row(card_id)
        if c["stage"] in ("assigned", "progress", "paused"):
            await self._to_stage(card_id, "backlog", first=True, line="Its chat was deleted")
        await self.card_changed(card_id)
        self._look()
