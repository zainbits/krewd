"""Durable delivery for routines and reminder agents. Each attempt has one stable message ID."""
import logging

log = logging.getLogger("krewd.dispatch")


class DispatchMixin:
    async def _dispatch_job(self, kind, session_id, message_id, payload):
        if kind == "routine":
            table, settle = "routine_runs", self._run_finished
        else:
            table, settle = "reminders", self._reminder_finished
        try:
            if not payload or not session_id:
                raise ValueError("missing queued work")
            await self.send(session_id, delivery="queue", purpose=kind, client_id=f"{kind}:{message_id}",
                            message_id=message_id, **payload)
        except Exception:
            log.exception("dispatch failed for %s %s", kind, message_id)
            if not await self.pool.fetchval("select 1 from messages where id=$1", message_id):
                await settle(message_id, "error", "Could not deliver the request. Try again.")
                return
            self._kick(await self._runtime(session_id))
        await self.pool.execute(f"update {table} set dispatch=null where message_id=$1", message_id)

    async def _recover_dispatches(self):
        # A queued message will be picked up by the ordinary startup worker. A delivered one
        # might already have performed side effects, so do not replay it automatically.
        for kind, table, field in (("routine", "routine_runs", "status"), ("reminder", "reminders", "agent_status")):
            for r in await self.pool.fetch(
                f"""select j.session_id,j.message_id,j.dispatch,m.state from {table} j
                    left join messages m on m.id=j.message_id where j.{field}='queued'"""):
                if r["state"] is None:
                    await self._dispatch_job(kind, r["session_id"], r["message_id"], r["dispatch"])
                elif r["state"] not in ("queued", "steering"):
                    if (rt := self.runtimes.get(r["session_id"])) and rt.worker and not rt.worker.done():
                        continue  # A live worker has already claimed it.
                    settle = self._run_finished if kind == "routine" else self._reminder_finished
                    await settle(r["message_id"], "error", "Delivery interrupted. Check the chat before retrying.")
                else:
                    await self.pool.execute(f"update {table} set dispatch=null where message_id=$1", r["message_id"])
        # A crash between claiming a reminder and queuing its agent must leave a visible action.
        for row in await self.pool.fetch(
                """update reminders set agent_status='error',updated_at=now()
                   where status='fired' and agent and agent_status is null returning *"""):
            await self._reminder_card(row, row["session_id"])
