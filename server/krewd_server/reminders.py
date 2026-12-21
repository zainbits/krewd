"""Reminders: a text and a time, fired once.

When a reminder is due, Krewd tells the owner at once: a Needs you card with the reminder's text, which notifies
the phone. Unless its agent is turned off, Krewd also starts an agent in a new chat (purpose `reminder`). The agent
gets the reminder, where and when it was set, the chats attached to it and the owner's instructions (by default:
use memory to make the reminder useful). When the agent's turn ends, the first line of its reply reaches the owner as
a second notification. A reminder that fires more than AGENT_EXPIRY late (Krewd was not running) still notifies,
but its agent does not start by itself; the owner can start it from the reminder (`run_agent`). Fired reminders are
deleted after KEEP_FIRED; their chats stay as ordinary chats.

The Hub mixes this class in (`class Hub(RemindersMixin)`), so `self` here is the hub.
"""

from __future__ import annotations

import logging
import uuid
from datetime import UTC, datetime, timedelta
from typing import TYPE_CHECKING, Any

from . import routines as rtn
from .routines import Invalid

if TYPE_CHECKING:
    import asyncpg

log = logging.getLogger("krewd.reminders")

AGENT_EXPIRY = timedelta(hours=6)  # fired later than this after its time: the agent waits for the owner's Run
LATE_AFTER = timedelta(minutes=5)  # fired later than this: the reminder says it is late
KEEP_FIRED = timedelta(days=30)
CLEAN_EVERY = timedelta(hours=1)
TEXT_MAX = 2000
INSTRUCTIONS_MAX = 8000
CHATS_MAX = 10
SUMMARY_MAX = 2000

DEFAULT_INSTRUCTIONS = (
    "Use your memory and the attached chats to make this reminder useful: what it is about, the details I will "
    "need (names, numbers, links, where things are) and the next step. If it asks for something you can prepare, "
    "prepare it, then ask me before anything is sent, submitted or paid. Keep it short."
)

AGENT_STATUSES = ("queued", "running", "done", "error", "cancelled", "expired")


def reminder_json(row: asyncpg.Record) -> dict[str, Any]:
    def iso(value: datetime | None) -> str | None:
        return value.isoformat() if value else None

    return {
        "id": str(row["id"]),
        "text": row["text"],
        "due_at": iso(row["due_at"]),
        "timezone": row["timezone"],
        "agent": row["agent"],
        "instructions": row["instructions"],
        "chats": row["chats"] or [],
        "engine": row["engine"],
        "source_session_id": str(row["source_session_id"]) if row["source_session_id"] else None,
        "created_by": row["created_by"],
        "status": row["status"],
        "fired_at": iso(row["fired_at"]),
        "late": row["late"],
        "agent_status": row["agent_status"],
        "session_id": str(row["session_id"]) if row["session_id"] else None,
        "summary": row["summary"],
        "created_at": iso(row["created_at"]),
        "updated_at": iso(row["updated_at"]),
    }


def _local(when: datetime, timezone: str) -> str:
    local = when.astimezone(rtn.zone(timezone))
    return f"{rtn.DAYS[(local.weekday() + 1) % 7]} {local.day} {local:%B %Y}, {local:%H:%M} {local.tzname()}"


def _short(text: str, limit: int) -> str:
    line = " ".join(text.split())
    return line if len(line) <= limit else line[: limit - 1].rstrip() + "…"


def reminder_prompt(row: asyncpg.Record, now: datetime, source_title: str | None) -> str:
    """The message the reminder's agent gets: Krewd's own preamble, the reminder, then the owner's instructions."""
    tz = row["timezone"]
    who = "An agent set it for the owner" if row["created_by"] == "agent" else "The owner set it"
    where = (f" in the Krewd chat \"{source_title or 'Untitled'}\" (chat id {row['source_session_id']})"
             if row["source_session_id"] else " in the Krewd app")
    lines = [
        f"Krewd reminder, due now (reminder {str(row['id'])[:8]}). {who} on {_local(row['created_at'], tz)}{where}.",
        f"It was due {_local(row['due_at'], tz)}; now it is {_local(now, tz)} ({tz}).",
    ]
    if now - row["due_at"] > LATE_AFTER:
        lines.append("It fires late: Krewd was not running at its time, or the owner started this agent later.")
    lines += [
        "Krewd has already notified the owner with the reminder's text. Your reply is the follow-up they open: "
        "when this turn ends, its first line reaches them as a second notification.",
        "",
        "Reminder:",
        row["text"].strip(),
        "",
        "The owner's instructions for this reminder:",
        row["instructions"].strip() or "(none: work out from the reminder and the memory what would help)",
        "",
        "Start your reply with the reminder itself, made useful, in one or two short lines (it becomes the "
        "notification), then the details. Use the memory and the chats named below where they help, reading a chat "
        "only as far as you need. Prepare anything consequential (a message, a form, a payment) and ask the owner "
        "before it goes out, as always. If you could not do what was asked, say so in the first line.",
    ]
    return "\n".join(lines)


class RemindersMixin:
    """Reminder methods of the Hub (see the module's docstring)."""

    _reminders_cleaned: datetime = datetime.min.replace(tzinfo=UTC)

    # reading

    async def _reminder_row(self, reminder_id: uuid.UUID) -> asyncpg.Record:
        from .hub import NotFound

        row = await self.pool.fetchrow("select * from reminders where id = $1", reminder_id)
        if row is None:
            raise NotFound("reminder not found")
        return row

    async def list_reminders(self) -> list[dict[str, Any]]:
        """Pending ones by their time, then fired ones, newest first."""
        rows = await self.pool.fetch(
            """select * from reminders order by status = 'fired', case when status = 'pending' then due_at end,
                   fired_at desc""")
        return [reminder_json(r) for r in rows]

    async def get_reminder(self, reminder_id: uuid.UUID) -> dict[str, Any]:
        return reminder_json(await self._reminder_row(reminder_id))

    def reminder_template(self) -> dict[str, Any]:
        return {"instructions": DEFAULT_INSTRUCTIONS, "timezone": self.default_timezone,
                "engine": self.settings.default_engine}

    # changing

    async def _reminder_chats(self, ids: list[str] | None) -> list[dict[str, str]]:
        found: list[uuid.UUID] = []
        for value in ids or []:
            try:
                cid = uuid.UUID(str(value.get("id") if isinstance(value, dict) else value))
            except ValueError:
                raise Invalid(f"not a chat id: {value!r}") from None
            if cid not in found:
                found.append(cid)
        if len(found) > CHATS_MAX:
            raise Invalid(f"attach at most {CHATS_MAX} chats")
        if not found:
            return []
        rows = await self.pool.fetch("select id, title from sessions where id = any($1::uuid[])", found)
        titles = {r["id"]: r["title"] for r in rows}
        missing = [str(c) for c in found if c not in titles]
        if missing:
            raise Invalid(f"no such chat: {missing[0]}")
        return [{"id": str(c), "title": titles[c] or "Untitled"} for c in found]

    def _reminder_due(self, due_at: datetime) -> datetime:
        if due_at.tzinfo is None:
            raise Invalid("the reminder's time needs its timezone")
        now = datetime.now(UTC)
        if due_at < now - timedelta(minutes=1):
            raise Invalid("that time has passed; pick a time in the future")
        if due_at > now + timedelta(days=3660):
            raise Invalid("pick a time within ten years")
        return due_at

    def _reminder_engine(self, engine: str | None) -> str:
        from .hub import NotFound

        engine = engine or self.settings.default_engine
        if engine not in self.settings.engines:
            raise NotFound(f"unknown engine {engine}")
        return engine

    async def create_reminder(
        self,
        text: str,
        due_at: datetime,
        agent: bool = True,
        instructions: str | None = None,
        chats: list[str] | None = None,
        engine: str | None = None,
        timezone: str | None = None,
        source_session_id: uuid.UUID | None = None,
        created_by: str = "owner",
    ) -> dict[str, Any]:
        text = text.strip()
        if not 1 <= len(text) <= TEXT_MAX:
            raise Invalid(f"a reminder needs a text of 1 to {TEXT_MAX} characters")
        due_at = self._reminder_due(due_at)
        timezone = timezone or self.default_timezone
        rtn.zone(timezone)
        instructions = (DEFAULT_INSTRUCTIONS if instructions is None else instructions).strip()
        if len(instructions) > INSTRUCTIONS_MAX:
            raise Invalid(f"instructions are limited to {INSTRUCTIONS_MAX} characters")
        if source_session_id is not None:
            source = await self.pool.fetchrow("select engine from sessions where id = $1", source_session_id)
            if source is None:
                raise Invalid("the chat the reminder is set from does not exist")
            if engine is None and source["engine"] in self.settings.engines:
                engine = source["engine"]  # the agent of the chat it was set in, while that agent exists
        engine = self._reminder_engine(engine)
        attached = await self._reminder_chats(chats)
        row = await self.pool.fetchrow(
            """insert into reminders (id, text, due_at, timezone, agent, instructions, chats, engine,
                   source_session_id, created_by) values ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10) returning *""",
            uuid.uuid4(), text, due_at, timezone, agent, instructions, attached, engine, source_session_id,
            created_by,
        )
        return await self._reminder_changed(row)

    async def update_reminder(self, reminder_id: uuid.UUID, changes: dict[str, Any]) -> dict[str, Any]:
        """Change a reminder that has not fired yet."""
        from .hub import Conflict

        row = await self._reminder_row(reminder_id)
        if row["status"] != "pending":
            raise Conflict("this reminder has already fired; set a new one")
        new = {k: row[k] for k in ("text", "due_at", "agent", "instructions", "engine", "timezone")}
        new["chats"] = row["chats"] or []
        if changes.get("text") is not None:
            new["text"] = changes["text"].strip()
            if not 1 <= len(new["text"]) <= TEXT_MAX:
                raise Invalid(f"a reminder needs a text of 1 to {TEXT_MAX} characters")
        if changes.get("due_at") is not None:
            new["due_at"] = self._reminder_due(changes["due_at"])
        if changes.get("agent") is not None:
            new["agent"] = bool(changes["agent"])
        if changes.get("instructions") is not None:
            new["instructions"] = changes["instructions"].strip()
            if len(new["instructions"]) > INSTRUCTIONS_MAX:
                raise Invalid(f"instructions are limited to {INSTRUCTIONS_MAX} characters")
        if changes.get("engine") is not None:
            new["engine"] = self._reminder_engine(changes["engine"])
        if changes.get("timezone") is not None:
            rtn.zone(changes["timezone"])
            new["timezone"] = changes["timezone"]
        if changes.get("chats") is not None:
            new["chats"] = await self._reminder_chats(changes["chats"])
        updated = await self.pool.fetchrow(
            """update reminders set text = $2, due_at = $3, agent = $4, instructions = $5, engine = $6,
                   timezone = $7, chats = $8, updated_at = now()
               where id = $1 and status = 'pending' returning *""",
            reminder_id, new["text"], new["due_at"], new["agent"], new["instructions"], new["engine"],
            new["timezone"], new["chats"],
        )
        if updated is None:
            raise Conflict("this reminder has just fired; set a new one")
        return await self._reminder_changed(updated)

    async def delete_reminder(self, reminder_id: uuid.UUID) -> None:
        """Cancel a pending reminder, or forget a fired one. Its agent's chat stays, as an ordinary chat."""
        row = await self._reminder_row(reminder_id)
        await self.pool.execute("delete from reminders where id = $1", reminder_id)
        await self.emit(None, "reminder", {"id": str(row["id"]), "deleted": True})

    async def clear_fired_reminders(self) -> int:
        """Forget every fired reminder whose agent is not still starting or working. Their chats stay."""
        rows = await self.pool.fetch(
            """delete from reminders where status = 'fired'
               and coalesce(agent_status, '') not in ('queued', 'running') returning id"""
        )
        for row in rows:
            await self.emit(None, "reminder", {"id": str(row["id"]), "deleted": True})
        return len(rows)

    async def _reminder_changed(self, row: asyncpg.Record) -> dict[str, Any]:
        item = reminder_json(row)
        await self.emit(None, "reminder", item)
        return item

    # firing

    async def fire_reminders(self, now: datetime | None = None) -> int:
        """Fire every due reminder: claimed by moving it to fired first, so each fires once."""
        now = now or datetime.now(UTC)
        rows = await self.pool.fetch(
            """update reminders set status = 'fired', fired_at = $1, late = $1 - due_at > $2::interval,
                   updated_at = now()
               where status = 'pending' and due_at <= $1 returning *""",
            now, LATE_AFTER,
        )
        for row in sorted(rows, key=lambda r: r["due_at"]):
            try:
                await self._fire_reminder(row, now)
            except Exception:
                log.exception("firing reminder %s failed", row["id"])
        if now - self._reminders_cleaned > CLEAN_EVERY:
            self._reminders_cleaned = now
            await self.pool.execute("delete from reminders where status = 'fired' and fired_at < $1", now - KEEP_FIRED)
        return len(rows)

    async def _fire_reminder(self, row: asyncpg.Record, now: datetime) -> None:
        expired = row["agent"] and now - row["due_at"] > AGENT_EXPIRY
        session_id = None
        if row["agent"] and not expired:
            try:
                session_id = await self._reminder_chat(row)
            except Exception:
                log.exception("could not make the chat for reminder %s", row["id"])
        if row["agent"] and session_id is None:
            row = await self.pool.fetchrow(
                "update reminders set agent_status = $2, updated_at = now() where id = $1 returning *",
                row["id"], "expired" if expired else "error",
            )
        # The owner hears of it first; the agent's work follows.
        await self._reminder_card(row, session_id)
        if session_id is not None:
            await self._start_reminder_agent(row, session_id, now)
        else:
            await self._reminder_changed(row)

    def _reminder_source(self, row: asyncpg.Record, session_id: uuid.UUID | None) -> str:
        parts = ["Reminder"]
        if row["late"]:
            parts.append("late: Krewd was not running at its time")
        status = row["agent_status"]
        if session_id is not None and status not in ("done", "error", "cancelled"):
            parts.append("the agent is on it")
        elif status == "done":
            parts.append("the agent's answer is in its chat")
        elif status == "expired":
            parts.append("over 6 h late, so the agent did not start: Run agent in Reminders")
        elif status in ("error", "cancelled"):
            parts.append("the agent stopped: Run agent in Reminders")
        return " · ".join(parts)

    async def _reminder_card(self, row: asyncpg.Record, session_id: uuid.UUID | None) -> None:
        """The reminder as a Needs you card (one per reminder): added at once, it notifies the phone."""
        try:
            await self.alerts.add_need(
                key=f"reminder:{row['id']}", title=_short(row["text"], 300), source=self._reminder_source(row, session_id)[:200],
                link=f"krewd://chat/{session_id}" if session_id else None, session_id=session_id, created_by="krewd",
                fixed_level="action",
            )
        except Exception:
            log.exception("Needs you card for reminder %s failed", row["id"])

    async def _reminder_chat(self, row: asyncpg.Record) -> uuid.UUID:
        engine = row["engine"] if row["engine"] in self.settings.engines else self.settings.default_engine
        return await self._insert_session(f"Reminder: {_short(row['text'], 80)}", engine, None, False, None,
                                          title_locked=True)

    async def _start_reminder_agent(self, row: asyncpg.Record, session_id: uuid.UUID, now: datetime) -> None:
        source_title = None
        if row["source_session_id"]:
            source_title = await self.pool.fetchval("select title from sessions where id = $1", row["source_session_id"])
        chats = [c["id"] for c in row["chats"] or []]
        if row["source_session_id"] and str(row["source_session_id"]) not in chats:
            chats.insert(0, str(row["source_session_id"]))
        message_id = uuid.uuid4()
        row = await self.pool.fetchrow(
            """update reminders set session_id = $2, message_id = $3, agent_status = 'queued', summary = null,
                   updated_at = now() where id = $1 returning *""",
            row["id"], session_id, message_id,
        )
        await self._reminder_changed(row)
        try:
            await self.send(
                session_id, reminder_prompt(row, now, source_title), delivery="queue", purpose="reminder",
                message_id=message_id, chats=[{"id": c} for c in chats],
                meta={"reminder_id": str(row["id"]), "text": row["text"], "late": now - row["due_at"] > LATE_AFTER},
                preview=f"Reminder: {_short(row['text'], 120)}",
            )
        except Exception:
            log.exception("could not start the agent of reminder %s", row["id"])
            await self._reminder_finished(message_id, "error", None)

    async def run_reminder_agent(self, reminder_id: uuid.UUID) -> dict[str, Any]:
        """The owner starts a fired reminder's agent now (it expired, stopped, or they want it again): a new chat."""
        from .hub import Conflict

        row = await self._reminder_row(reminder_id)
        if row["status"] != "fired":
            raise Conflict("this reminder has not fired yet")
        if row["agent_status"] in ("queued", "running"):
            raise Conflict("its agent is already working")
        session_id = await self._reminder_chat(row)
        await self._start_reminder_agent(row, session_id, datetime.now(UTC))
        row = await self._reminder_row(reminder_id)
        await self._reminder_card(row, session_id)
        return reminder_json(row)

    # the agent's turn (called by the hub)

    async def _reminder_started(self, message_id: uuid.UUID) -> None:
        row = await self.pool.fetchrow(
            """update reminders set agent_status = 'running', updated_at = now()
               where message_id = $1 and agent_status = 'queued' returning *""", message_id)
        if row is not None:
            await self._reminder_changed(row)

    async def _reminder_finished(self, message_id: uuid.UUID, status: str, reply: str | None) -> None:
        """The agent's turn ended: done, error or cancelled. Done sends its first line as the second notification."""
        from .hub import _first_line, _plain

        row = await self.pool.fetchrow(
            """update reminders set agent_status = $2, summary = coalesce($3, summary), updated_at = now()
               where message_id = $1 and agent_status in ('queued', 'running') returning *""",
            message_id, status, (reply or "")[:SUMMARY_MAX] or None,
        )
        if row is None:
            return
        await self._reminder_changed(row)
        try:
            title = _short(row["text"], 120)
            if status == "done":
                body = _first_line(_plain(reply or ""), 280) or "The agent finished; its answer is in the chat."
                await self.alerts.notify("reminder", "action", f"Reminder: {title}", body,
                                         session_id=row["session_id"], ref_id=str(row["id"]))
            else:
                await self.alerts.notify("reminder", "action", f"Reminder agent stopped: {title}",
                                         "Open the reminder to run the agent again.",
                                         session_id=row["session_id"], ref_id=str(row["id"]))
            await self._reminder_card(row, row["session_id"])
        except Exception:
            log.exception("alert for reminder %s failed", row["id"])
