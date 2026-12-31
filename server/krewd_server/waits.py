"""Waits: a chat ends its turn, and Krewd wakes it when a program ends, a file appears or a time comes (`krewd wait`).

Claude Code can wait by itself (a background command that ends starts a turn), but that wait lives in its process and
dies with it. These live in the database.

One wait wakes its chat once, also over a crash at any point: `waiting` -> `firing` (reason and message id are stored
first, in one statement) -> `woken` (the message is stored; its client_id makes a repeat harmless) -> `done` when the
turn that got it ends. A turn cut off by a restart is told again (MAX_TRIES). A chat that is working gets the news
steered into its running turn, so it hears of it once, whatever else it was doing.

The apps show what waits (docs/api.md, Waits): the open waits, and the ones an agent keeps itself (`own`), which end
with Krewd. One `waits` event carries the whole list each time it changes.
"""

from __future__ import annotations

import asyncio
import logging
import os
import re
import time
import uuid
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import asyncpg

from . import resources
from .outcomes import classify
from .routines import Invalid

log = logging.getLogger("krewd.waits")

TICK = 2.0  # seconds between looks; only while something waits
IDLE_TICK = 5.0
MAX_WAIT = timedelta(days=7)
DEFAULT_WAIT = timedelta(hours=12)
MAX_TRIES = 3
KEEP = timedelta(days=7)
MAX_OPEN = 20  # per chat
OWN_TICK = 10.0  # seconds between looks at the waits agents keep themselves, while there are any
OWN_AFTER = 1.5  # after a turn: the shells it left are its background commands
SHELLS = {"bash", "zsh", "sh", "fish", "dash"}


def boot_id() -> str:
    return Path("/proc/sys/kernel/random/boot_id").read_text().strip()


def alive(p: dict[str, Any]) -> bool:
    now = resources._proc(p["pid"])
    return now is not None and now.start == p["start"]


def file_ready(path: str) -> bool:
    """There, and not written to in the last moment."""
    try:
        st = os.stat(path)
    except OSError:
        return False
    return datetime.now().timestamp() - st.st_mtime >= 2


def due(w: Any, now: datetime, boot: str) -> str | None:
    """Why this wait is over, in words; None: it is not."""
    if w.get("reason") == "reset":
        return "the chosen reset time arrived" if w["at"] and w["at"] <= now else None
    if w["file"] and file_ready(w["file"]):
        return f"{w['file']} is there"
    if w["programs"]:
        missing = f", but {w['file']} is not there, so it may have failed" if w["file"] and not os.path.exists(w["file"]) else ""
        if w["boot"] != boot:
            return "the computer restarted, so the program is gone" + missing
        if not any(alive(p) for p in w["programs"]):
            if w["file"] and not missing:
                return None  # just written: the next look sees it
            return "the program ended" + missing
    if w["at"] and w["at"] <= now:
        return "it is time"
    if w["until"] <= now:
        return "it is still not over after the longest time you gave it"
    return None


def programs_of(pids: list[int], tmux: str | None, agents: set[int]) -> list[dict[str, Any]]:
    """The programs to wait for, pinned by pid and start time. `inside`: a restart of Krewd would end it."""
    procs = resources.processes()
    pids = list(pids)
    if tmux:
        state = resources.tmux_state(procs)
        panes = [p for p, name in state.sessions.items() if name == tmux and p in procs]
        if not panes:
            raise Invalid(f"no tmux session {tmux!r}: did it end already? Check its result now")
        for pane in panes:
            p = procs[pane]
            children = [c.pid for c in procs.values() if c.ppid == pane]
            if p.comm in SHELLS and not re.search(r"\s", p.cmd.strip()):
                pids += children  # a shell that stays open after its command: wait for the command
            else:
                pids.append(pane)
        if not pids:
            raise Invalid(f"nothing runs in tmux session {tmux!r}: did it end already? Check its result now")
    out = []
    for pid in dict.fromkeys(pids):
        p = procs.get(pid)
        if p is None:
            raise Invalid(f"no program with pid {pid}: did it end already? Check its result now")
        inside = bool(agents & {pid, *resources.ancestors(procs, pid)})
        out.append({"pid": pid, "start": p.start, "cmd": p.cmd[:200], "inside": inside})
    return out


def wait_json(w: Any) -> dict[str, Any]:
    iso = lambda v: v.isoformat() if v else None  # noqa: E731
    return {"id": str(w["id"]), "session_id": str(w["session_id"]), "title": w["title"] if "title" in w.keys() else None,
            "recovery": (w["failure"] or w["recovery"] or {}).get("kind"),
            "detail": (w["failure"] or w["recovery"] or {}).get("detail"),
            "manager": bool((w["recovery"] or {}).get("manager")), "waking": w["status"] in ("firing", "woken"),
            "what": w["what"], "programs": w["programs"], "file": w["file"], "at": iso(w["at"]), "expect_at": iso(w["expect_at"]),
            "until": iso(w["until"]), "status": w["status"], "reason": w["reason"], "tries": w["tries"],
            "created_at": iso(w["created_at"]), "updated_at": iso(w["updated_at"]), "own": False}


class WaitsMixin:
    def _waits_init(self) -> None:
        self.waits_poke = asyncio.Event()
        self.fire_lock = asyncio.Lock()
        self.wait_publish_lock = asyncio.Lock()
        self.waits_loop: asyncio.Task | None = None
        self.waits_own: list[dict[str, Any]] = []  # what agents wait for by themselves
        self.waits_look_at: float | None = None  # when to look at those again (loop time)
        self.waits_sent: list[dict[str, Any]] | None = None

    async def add_wait(self, session_id: uuid.UUID, what: str, *, pids: list[int] | None = None, tmux: str | None = None,
                       file: str | None = None, at: datetime | None = None, expect_at: datetime | None = None,
                       until: datetime | None = None) -> dict[str, Any]:
        now = datetime.now(UTC)
        what = " ".join(what.split())[:300]
        if not what:
            raise Invalid("say what you wait for, in a few words")
        if not (pids or tmux or file or at):
            raise Invalid("name what ends the wait: a program, a tmux session, a file or a time")
        if at and at <= now:
            raise Invalid("that time has passed")
        if file and not file.startswith("/"):
            raise Invalid("the file needs its full path")
        if file and os.path.exists(file):
            raise Invalid(f"{file} is already there: use it now")
        until = min(until or max(now + DEFAULT_WAIT, (at or now) + timedelta(minutes=1)), now + MAX_WAIT)
        if at and at > until:
            raise Invalid("a wait is at most 7 days: use a reminder")
        agents = {p.pid for p in self.procs.values() if p.pid}
        programs = await asyncio.to_thread(programs_of, pids or [], tmux, agents) if pids or tmux else []
        for w in await self.pool.fetch("select * from waits where session_id = $1 and status = 'waiting'", session_id):
            if (w["programs"], w["file"], w["at"]) == (programs, file, at):
                await self.pool.execute("update waits set what = $2, expect_at = $3, until = $4, updated_at = now() where id = $1",
                                        w["id"], what, expect_at, until)
                await self.waits_changed()
                return wait_json(await self._wait_row(w["id"]))
        if await self.pool.fetchval("select count(*) from waits where session_id = $1 and status = 'waiting'", session_id) >= MAX_OPEN:
            raise Invalid(f"this chat already has {MAX_OPEN} waits")
        wid = uuid.uuid4()
        await self.pool.execute(
            """insert into waits (id, session_id, what, programs, boot, file, at, expect_at, until)
               values ($1, $2, $3, $4, $5, $6, $7, $8, $9)""", wid, session_id, what, programs, boot_id(), file, at, expect_at, until)
        self.waits_poke.set()
        await self.waits_changed()
        return wait_json(await self._wait_row(wid))

    async def _wait_row(self, wid: uuid.UUID) -> asyncpg.Record:
        from .hub import NotFound

        row = await self.pool.fetchrow("select w.*, s.title from waits w join sessions s on s.id = w.session_id where w.id = $1", wid)
        if row is None:
            raise NotFound("no such wait")
        return row

    async def list_waits(self) -> list[dict[str, Any]]:
        """What the owner sees: open waits and failed ones, the soonest first, then what agents wait for themselves."""
        rows = await self.pool.fetch(
            """select w.*, s.title from waits w join sessions s on s.id = w.session_id
               where w.status in ('waiting', 'failed') or
                     (w.status in ('firing','woken') and (w.recovery is not null or w.reason in ('reset','the owner woke you'))
                      and not exists (select 1 from messages m where m.id=w.message_id and m.state='delivered'))
               order by w.status = 'waiting', coalesce(w.expect_at, w.at) nulls last, w.created_at""")
        return [*(wait_json(r) for r in rows), *self.waits_own]

    async def waits_changed(self) -> None:
        """Tell the apps, when the list is another one."""
        async with self.wait_publish_lock:
            await self._publish_waits()

    async def _publish_waits(self) -> None:
        waits = await self.list_waits()
        if waits == self.waits_sent:
            return
        seq = await self.emit(None, "waits", {"waits": waits})
        self.waits_sent = waits
        await self.pool.execute("delete from events where session_id is null and kind = 'waits' and seq < $1", seq)

    async def has_waits(self, session_id: uuid.UUID) -> str | None:
        """What this chat waits for through Krewd (or is being woken for)."""
        return await self.pool.fetchval(
            """select what from waits where session_id = $1 and status in ('waiting', 'firing') and reason is distinct from 'reset'
               and recovery is null order by created_at limit 1""", session_id)

    async def cancel_waits_of(self, session_id: uuid.UUID) -> None:
        """The chat was stopped with everything it had started (a paused card): nothing may start it again."""
        await self.pool.execute("""update waits set status = 'cancelled', updated_at = now()
                                   where session_id = $1 and (status in ('waiting', 'firing') or (status='failed' and recovery is not null))""", session_id)
        await self.waits_changed()

    def look_at_own_waits(self, soon: float = OWN_AFTER) -> None:
        self.waits_look_at = asyncio.get_running_loop().time() + soon
        self.waits_poke.set()

    async def cancel_wait(self, wid: uuid.UUID) -> dict[str, Any]:
        await self.pool.execute("""update waits set status = 'cancelled', updated_at = now()
                                   where id = $1 and status in ('waiting', 'failed')""", wid)
        await self.waits_changed()
        return wait_json(await self._wait_row(wid))

    async def wake_now(self, wid: uuid.UUID) -> dict[str, Any]:
        """The owner's Wake now, also for one whose turn failed (a usage limit, a sign-in)."""
        await self.pool.execute(
            """update waits set status = 'firing', message_id = $2, reason = 'the owner woke you', updated_at = now()
               where id = $1 and status in ('waiting', 'failed')""", wid, uuid.uuid4())
        await self.waits_changed()
        await self.fire_waits()
        return wait_json(await self._wait_row(wid))

    async def own_waits(self) -> list[dict[str, Any]]:
        """Background commands an idle chat's agent still waits for by itself (Claude Code's, also its Monitor). They end
        with Krewd. Its timers (ScheduleWakeup, CronCreate) are no programs, so they cannot be seen here."""
        rows = await self.pool.fetch("select id, title, agent_session from sessions where agent_session is not null and status = 'idle'")
        chats = {r["agent_session"]: r for r in rows}
        agents = {p.pid for p in self.procs.values() if p.pid}

        def look() -> list[dict[str, Any]]:
            procs = resources.processes()
            boot = time.time() - time.clock_gettime(time.CLOCK_BOOTTIME)
            snap = resources.Snapshot(0, 0, 0, 0, None, procs, resources.Tmux())
            cli = resources.cli_processes(snap, chats, agents)
            out = []
            for p in procs.values():
                if p.ppid in cli and p.mark in chats:
                    chat = cli[p.ppid]
                    since = datetime.fromtimestamp(boot + p.start / os.sysconf("SC_CLK_TCK"), UTC).replace(microsecond=0)
                    out.append({"id": f"own-{p.pid}-{p.start}", "session_id": str(chat["id"]), "title": chat["title"], "what": "",
                                "programs": [], "file": None, "at": None, "expect_at": None, "until": None, "status": "waiting",
                                "reason": None, "tries": 0, "created_at": since.isoformat(), "updated_at": since.isoformat(), "own": True})
            return sorted(out, key=lambda w: w["created_at"])

        return await asyncio.to_thread(look)

    # waking

    async def fire_waits(self, now: datetime | None = None) -> int:
        """Look at every wait once and wake the chats whose wait is over."""
        async with self.fire_lock:
            return await self._fire_claimed(now or datetime.now(UTC))

    async def _fire_claimed(self, now: datetime) -> int:
        boot = boot_id()
        over: dict[uuid.UUID, list[tuple[uuid.UUID, str]]] = {}
        for w in await self.pool.fetch("select * from waits where status = 'waiting'"):
            if w["reason"] == "reset" and w["at"] and w["at"] <= now:
                await self.pool.execute("""update waits set status='firing', message_id=$2, updated_at=now()
                                          where id=$1 and status='waiting'""", w["id"], uuid.uuid4())
            elif reason := due(w, now, boot):
                over.setdefault(w["session_id"], []).append((w["id"], reason))
        for ends in over.values():
            message_id = uuid.uuid4()
            await self.pool.executemany(
                """update waits set status = 'firing', reason = $2, message_id = $3, updated_at = now()
                   where id = $1 and status = 'waiting'""", [(wid, reason, message_id) for wid, reason in ends])
        woken = 0
        groups: dict[tuple[uuid.UUID, uuid.UUID], list[asyncpg.Record]] = {}
        for w in await self.pool.fetch("select * from waits where status = 'firing' order by created_at"):
            groups.setdefault((w["session_id"], w["message_id"]), []).append(w)
        for (session_id, message_id), ws in groups.items():
            try:
                recovery = ws[0]["recovery"]
                purpose, text, meta = await self.retry_prompt(session_id, recovery) if recovery else ("wait", wake_text(ws), {})
                await self.send(session_id, text, purpose=purpose, client_id=f"wait:{message_id}", message_id=message_id,
                                delivery="queue" if recovery else None,
                                meta={**meta, "waits": [str(w["id"]) for w in ws]},
                                preview=("Resuming: " if recovery else "Done waiting: ") + ws[0]["what"])
                # A crash after insert but before the worker was kicked must still lead to delivery.
                if await self.pool.fetchval("select 1 from messages where id=$1 and state='queued'", message_id):
                    self._kick(await self._runtime(session_id))
            except Exception:
                log.exception("could not wake chat %s", session_id)
                # A failed acknowledgement after insertion is not a failed delivery. Reuse the saved ID.
                state = await self.pool.fetchval("select state from messages where id=$1", message_id)
                if state in ("queued", "steering", "delivered"):
                    if state == "queued":
                        self._kick(await self._runtime(session_id))
                    await self.pool.execute("""update waits set status='woken',tries=tries+1,updated_at=now()
                                               where message_id=$1 and status='firing'""", message_id)
                    woken += 1
                    continue
                await self.pool.execute("""update waits set status='failed',reason='Could not deliver the wake-up',
                                           failure='{"kind":"failure","detail":"Could not deliver the wake-up. Check the chat and try again."}',
                                           updated_at=now() where message_id=$1 and status='firing'""", message_id)
                continue
            await self.pool.execute("""update waits set status = 'woken', tries = tries + 1, updated_at = now()
                                       where message_id = $1 and status = 'firing'""", message_id)
            woken += 1
        # Settled here, not only when the turn ends: a turn may be over before its waits were marked woken.
        cancelled = await self.pool.fetch(
            """update waits w set status = 'cancelled', updated_at = now() from messages m
               where m.id = w.message_id and w.status = 'woken' and m.state in ('cancelled', 'withdrawn') returning w.id""")
        if groups or cancelled:
            await self.waits_changed()
        await self.pool.execute("delete from waits where status in ('done', 'cancelled', 'failed') and updated_at < $1", now - KEEP)
        return woken

    async def _waits_settled(self, session_id: uuid.UUID, message_ids: list[uuid.UUID], stop_reason: str, stopped: bool,
                             purpose: str | None = None, error: str | None = None) -> None:
        """The turn that got these messages ended. `stopped`: the owner stopped it."""
        if (self.restarting or self.closing) and stop_reason != "end_turn":
            return  # Krewd's own restart ended the agent (Claude Code then says "cancelled"): told again after it
        outcome = classify(stop_reason, error, stopped=stopped)
        failed = outcome.stop == "error"
        failure = {"kind": outcome.kind, "detail": " ".join(outcome.detail.split())[:320]} if failed else None
        # Only an owner message delivered after this failure may settle it implicitly. An earlier
        # turn may still be finishing its bookkeeping when a new recovery is created.
        changed = await self.pool.fetch(
            """update waits set status = $3, failure=$5, updated_at = now() where session_id = $1 and
                   (message_id = any($2::uuid[]) and status in ('firing','woken') or
                    $4 and coalesce(recovery->>'manager','false') != 'true' and
                    exists (select 1 from messages m where m.id=any($2::uuid[]) and m.purpose is null
                            and m.delivered_at >= waits.updated_at) and
                    (status='failed' or (status='waiting' and reason='reset'))) returning id""",
            session_id, message_ids, "failed" if failed else "done", outcome.stop == "end_turn" and purpose is None, failure)
        if changed:
            await self.waits_changed()

    async def _waits_recover(self) -> None:
        """After a restart: a turn that was handling a wake-up was cut off, so its chat is told again."""
        cut = await self.pool.fetch(
            """select w.* from waits w join messages m on m.id = w.message_id
               where w.status in ('firing', 'woken') and m.state = 'delivered'""")
        fresh: dict[uuid.UUID, uuid.UUID] = {}
        for w in cut:
            if w["recovery"] or w["reason"] in ("reset", "the owner woke you") or w["tries"] >= MAX_TRIES:
                await self.pool.execute("update waits set status = 'failed', updated_at = now() where id = $1", w["id"])
                continue
            await self.pool.execute(
                "update waits set status = 'firing', message_id = $2, updated_at = now() where id = $1",
                w["id"], fresh.setdefault(w["session_id"], uuid.uuid4()))
        # What agents waited for by themselves went with the restart: say so before an app connects, if it changes the list.
        told = await self.pool.fetchval("select payload from events where session_id is null and kind = 'waits' order by seq desc limit 1")
        self.waits_sent = told["waits"] if told else []
        await self.waits_changed()

    async def _waits_loop(self) -> None:
        while not self.closing:
            self.waits_poke.clear()
            try:
                await self.fire_waits()
                now = asyncio.get_running_loop().time()
                if self.waits_look_at is not None and self.waits_look_at <= now:
                    self.waits_own = await self.own_waits()
                    self.waits_look_at = now + OWN_TICK if self.waits_own else None
                    await self.waits_changed()
                busy = await self.pool.fetchval("select exists(select 1 from waits where status in ('waiting', 'firing'))")
            except Exception:
                log.exception("looking at the waits failed")
                busy = False
            try:
                await asyncio.wait_for(self.waits_poke.wait(), TICK if busy or self.waits_look_at else IDLE_TICK)
            except TimeoutError:
                pass


def wake_text(ws: list[Any]) -> str:
    lines = "\n".join(f"- \"{w['what']}\": {w['reason']}." for w in ws)
    again = "\nKrewd restarted while you were on this, so you are told again: see what is already done." if any(w["tries"] for w in ws) else ""
    return (f"Krewd: a wait of this chat is over.\n{lines}{again}\nCheck the real result (it may have failed) and go on with "
            "the task. If you have already dealt with this, do nothing more and say so in one short line.")
