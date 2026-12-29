"""Manual recovery uses the durable wait queue. A retry never changes account or board policy."""
from __future__ import annotations

import uuid
from datetime import UTC, datetime, timedelta

from .outcomes import Outcome, classify


class RecoveryMixin:
    async def remember_failure(self, rt, outcome: Outcome, purpose: str | None, message_id):
        if outcome.stop != "error" or outcome.kind == "refusal" or self.closing or self.restarting:
            return
        if purpose in ("compact", "routine", "reminder", "wait"):
            return  # own retry surfaces; an existing wait will be settled by its message ID
        if await self.pool.fetchval("select 1 from waits where message_id=any($1::uuid[]) and status in ('woken','firing')",
                                    rt.turn_messages):
            return
        await self.offer_recovery(rt.id, outcome.kind, outcome.detail, message_id, rt.manager)

    async def offer_recovery(self, sid, kind, detail, origin=None, manager=False):
        title = {"quota": "Usage limit reached", "login": "Sign in before retrying",
                 "max_tokens": "Token limit reached", "max_turn_requests": "Request limit reached",
                 "interrupted": "Work interrupted"}.get(kind, "Work stopped")
        if manager:
            title = "Manager · " + title
        info = {"kind": kind, "detail": " ".join(detail.split())[:320], "manager": manager,
                "origin": str(origin) if origin else None}
        await self.pool.execute(
            """insert into waits (id,session_id,what,boot,until,status,recovery)
               values ($1,$2,$3,'',now()+interval '7 days','failed',$4)
               on conflict (session_id) where recovery is not null and status in ('waiting','firing','woken','failed')
               do update set what=excluded.what, recovery=excluded.recovery, status='failed', at=null, failure=null,
                             updated_at=now() where waits.status in ('failed','waiting')""", uuid.uuid4(), sid, title, info)
        await self.waits_changed()

    async def schedule_recovery(self, wid):
        """Explicit opt-in for one retry. A missing reset never turns into a guessed wake-up."""
        from .hub import Conflict
        w = await self._wait_row(wid)
        if (w["failure"] or w["recovery"] or {}).get("kind") not in (None, "quota"):
            raise Conflict("This failure has no usage reset. Check the chat before retrying.")
        if w["status"] != "failed":
            raise Conflict("That failure is no longer pending")
        engine = await self.pool.fetchval("select engine from sessions where id=$1", w["session_id"])
        meter = await self.plan_meter(engine)
        now = datetime.now(UTC)
        exhausted = [x for x in meter["windows"] if x["used_percent"] >= 100]
        if not exhausted or not all(x["resets_at"] for x in exhausted):
            raise Conflict("No confirmed reset time. Use Wake now when ready.")
        at = max(datetime.fromisoformat(x["resets_at"]) for x in exhausted) + timedelta(seconds=5)
        if at <= now:
            raise Conflict("The reset has passed. Use Wake now.")
        row = await self.pool.fetchrow(
            """update waits set at=$2,expect_at=null,until=$2::timestamptz+interval '1 minute',
                   status='waiting', reason='reset',updated_at=now()
               where id=$1 and status='failed' and updated_at=$3 returning id""", wid, at, w["updated_at"])
        if not row:
            raise Conflict("This retry has already changed")
        self.waits_poke.set()
        await self.waits_changed()
        return {"at": at.isoformat()}

    async def retry_prompt(self, sid, info):
        """Restore the manager operation with its original card, including a failed sweep or reply."""
        from .hub import Conflict
        if info.get("manager") and self.board["session_id"] != sid:
            raise Conflict("This is no longer the manager")
        source = await self.pool.fetchrow("select purpose,text,meta from messages where session_id=$1 and id=$2",
                                          sid, uuid.UUID(info["origin"])) if info.get("origin") else None
        if source and source["purpose"] == "manager":
            meta = dict(source["meta"] or {})
            meta.pop("over", None)
            if meta.get("card") and not await self.pool.fetchval(
                    "select 1 from board_cards where id=$1", uuid.UUID(meta["card"])):
                raise Conflict("The original card was removed")
            return "manager", source["text"], meta
        return ("wait", "Continue the interrupted task in this chat. Check what already succeeded before resuming. "
                "Do not repeat completed actions. Read the preceding request from chat history if needed.", {})

    async def restore_failures(self):
        # Cover recent failures on upgrade and interrupted turns. Never reopen a dismissed retry.
        rows = await self.pool.fetch(
            """select s.id, b.session_id is not null as manager, m.id as origin,
                   (select payload->>'message' from events where session_id=s.id and kind='error'
                    order by seq desc limit 1) as detail
               from sessions s left join board b on b.session_id=s.id
               left join board_cards c on c.session_id=s.id
               left join lateral (select id,purpose from messages where session_id=s.id and state='delivered'
                                  order by delivered_at desc limit 1) m on true
               where s.status='error' and not s.archived and not s.run_chat
               and (b.session_id is not null or c.state='needs' or
                    (c.id is null and s.updated_at > now()-interval '7 days' and m.purpose is null))
               and not exists(select 1 from messages where session_id=s.id and state in ('queued','steering'))
               and not exists(select 1 from waits where session_id=s.id and
                              ((recovery is not null and updated_at>=s.updated_at) or status in ('failed','firing','woken','waiting')))""")
        for r in rows:
            detail = r["detail"] or "Check the chat before resuming."
            outcome = classify("error", detail)
            await self.offer_recovery(r["id"], outcome.kind if r["detail"] else "interrupted", detail, r["origin"], r["manager"])
