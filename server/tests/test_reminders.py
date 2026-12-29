"""Reminders: fired once, the owner notified at once, an agent in its own chat, late ones and their expired agent."""

from __future__ import annotations

import asyncio
import uuid
from datetime import UTC, datetime, timedelta

import httpx
import pytest

from krewd_server.api import create_app
from krewd_server.reminders import DEFAULT_INSTRUCTIONS
from krewd_server.routines import Invalid

from test_flow import DATABASE_URL, TOKEN, hub, wait_for  # noqa: F401 (fixtures)

pytestmark = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")


async def wait_agent(hub, rid, status: str, timeout: float = 10.0) -> dict:
    deadline = asyncio.get_running_loop().time() + timeout
    r = None
    while asyncio.get_running_loop().time() < deadline:
        r = await hub.get_reminder(rid)
        if r["agent_status"] == status:
            return r
        await asyncio.sleep(0.05)
    raise AssertionError(f"agent never reached {status}: {r}")


async def due_now(hub, rid, ago: timedelta = timedelta(seconds=1)) -> datetime:
    now = datetime.now(UTC)
    await hub.pool.execute("update reminders set due_at = $2 where id = $1", rid, now - ago)
    return now


async def test_a_reminder_notifies_at_once_then_its_agent_follows_up(hub):
    source = {"id": str(await hub._insert_session("Flat deposit", None, None, False, None, title_locked=True))}
    other = {"id": str(await hub._insert_session("Landlord numbers", None, None, False, None, title_locked=True))}
    r = await hub.create_reminder("Call the landlord about the deposit", datetime.now(UTC) + timedelta(hours=1),
                                  chats=[other["id"]], timezone="Asia/Kolkata",
                                  source_session_id=uuid.UUID(source["id"]), created_by="agent")
    rid = uuid.UUID(r["id"])
    assert r["status"] == "pending" and r["agent"] and r["instructions"] == DEFAULT_INSTRUCTIONS
    assert r["chats"] == [{"id": other["id"], "title": "Landlord numbers"}]
    assert await hub.fire_reminders() == 0  # not due yet

    now = await due_now(hub, rid)
    assert await hub.fire_reminders(now) == 1
    assert await hub.fire_reminders(now) == 0  # fired once
    card = await hub.pool.fetchrow("select * from needs_items where key = $1", f"reminder:{rid}")
    assert card["title"] == "Call the landlord about the deposit" and card["status"] == "open"
    assert await hub.pool.fetchval("select count(*) from alerts where needs_id = $1", card["id"]) == 1

    done = await wait_agent(hub, rid, "done")
    assert done["status"] == "fired" and not done["late"]
    assert done["summary"].startswith("Call the landlord: deposit is due.")
    chat = uuid.UUID(done["session_id"])
    assert chat not in (uuid.UUID(source["id"]), uuid.UUID(other["id"]))
    prompt = await hub.pool.fetchval("select text from messages where session_id = $1 and purpose = 'reminder'", chat)
    assert "Call the landlord about the deposit" in prompt and DEFAULT_INSTRUCTIONS in prompt
    assert "Flat deposit" in prompt and source["id"] in prompt
    user = await wait_for(hub, chat, "user", lambda p: p.get("purpose") == "reminder")
    assert {c["id"] for c in user["chats"]} == {source["id"], other["id"]}
    follow = await hub.pool.fetchrow("select * from alerts where kind = 'reminder'")
    assert follow["body"].startswith("Call the landlord: deposit is due.") and follow["session_id"] == chat
    # The agent's own turn does not also send the usual "finished" alert.
    assert await hub.pool.fetchval("select count(*) from alerts where kind = 'finished'") == 0


async def test_a_plain_reminder_runs_no_agent_and_late_ones_expire_their_agent(hub):
    plain = await hub.create_reminder("Water the plants", datetime.now(UTC) + timedelta(minutes=5), agent=False)
    late = await hub.create_reminder("Pay the rent", datetime.now(UTC) + timedelta(minutes=5))
    now = datetime.now(UTC)
    await hub.pool.execute("update reminders set due_at = $2 where id = $1", uuid.UUID(plain["id"]), now)
    await hub.pool.execute("update reminders set due_at = $2 where id = $1", uuid.UUID(late["id"]),
                           now - timedelta(hours=7))
    assert await hub.fire_reminders(now) == 2

    p = await hub.get_reminder(uuid.UUID(plain["id"]))
    assert p["status"] == "fired" and p["agent_status"] is None and p["session_id"] is None
    l = await hub.get_reminder(uuid.UUID(late["id"]))
    assert l["late"] and l["agent_status"] == "expired" and l["session_id"] is None
    source = await hub.pool.fetchval("select source from needs_items where key = $1", f"reminder:{late['id']}")
    assert "late" in source and "Run agent" in source

    # The owner still wants it: Run agent starts it now, in a new chat.
    started = await hub.run_reminder_agent(uuid.UUID(late["id"]))
    assert started["session_id"]
    done = await wait_agent(hub, uuid.UUID(late["id"]), "done")
    prompt = await hub.pool.fetchval("select text from messages where id = (select message_id from reminders where id = $1)",
                                     uuid.UUID(late["id"]))
    assert "fires late" in prompt
    assert done["summary"]


async def test_reminders_are_checked_changed_only_while_pending_and_cleaned_up(hub):
    with pytest.raises(Invalid):
        await hub.create_reminder("Too late", datetime.now(UTC) - timedelta(hours=1))
    with pytest.raises(Invalid):
        await hub.create_reminder("No zone", datetime.now() + timedelta(hours=1))
    r = await hub.create_reminder("Renew passport", datetime.now(UTC) + timedelta(days=2), instructions="")
    rid = uuid.UUID(r["id"])
    assert r["instructions"] == ""
    changed = await hub.update_reminder(rid, {"text": "Renew the passport", "agent": False})
    assert changed["text"] == "Renew the passport" and not changed["agent"]
    now = await due_now(hub, rid)
    await hub.fire_reminders(now)
    from krewd_server.hub import Conflict
    with pytest.raises(Conflict):
        await hub.update_reminder(rid, {"text": "again"})

    # Fired more than 30 days ago: deleted by the hourly clean-up.
    await hub.pool.execute("update reminders set fired_at = $2 where id = $1", rid, now - timedelta(days=31))
    hub._reminders_cleaned = datetime.min.replace(tzinfo=UTC)
    await hub.fire_reminders(now)
    assert await hub.pool.fetchval("select count(*) from reminders where id = $1", rid) == 0


async def test_reminders_api(hub):
    app = create_app(hub, TOKEN, lifespan_hub=False)
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
        h = {"Authorization": f"Bearer {TOKEN}"}
        t = (await client.get("/api/reminders/template", headers=h)).json()
        assert t["instructions"] == DEFAULT_INSTRUCTIONS
        when = (datetime.now(UTC) + timedelta(hours=2)).isoformat()
        r = await client.post("/api/reminders", headers=h, json={"text": "Book the cab", "due_at": when})
        assert r.status_code == 201 and r.json()["created_by"] == "owner"
        rid = r.json()["id"]
        assert (await client.post("/api/reminders", headers=h, json={
            "text": "x", "due_at": "2020-01-01T10:00:00+00:00"})).status_code == 422
        assert (await client.post(f"/api/reminders/{rid}/run", headers=h)).status_code == 409  # not fired yet
        r = await client.patch(f"/api/reminders/{rid}", headers=h, json={"instructions": "Find the cheapest cab."})
        assert r.json()["instructions"] == "Find the cheapest cab."
        assert [x["id"] for x in (await client.get("/api/reminders", headers=h)).json()] == [rid]
        assert (await client.delete(f"/api/reminders/{rid}", headers=h)).status_code == 200
        assert (await client.get(f"/api/reminders/{rid}", headers=h)).status_code == 404


async def test_clear_fired_reminders(hub):
    """Clear done forgets fired reminders, never pending ones or one whose agent still works."""
    soon = datetime.now(UTC) + timedelta(days=1)
    pending = await hub.create_reminder("Still to come", soon + timedelta(days=5), agent=False)
    done = await hub.create_reminder("Done one", soon, agent=False)
    busy = await hub.create_reminder("Agent working", soon, agent=False)
    await hub.pool.execute(
        "update reminders set status = 'fired', fired_at = now() where id = any($1::uuid[])",
        [uuid.UUID(done["id"]), uuid.UUID(busy["id"])],
    )
    await hub.pool.execute("update reminders set agent_status = 'running' where id = $1", uuid.UUID(busy["id"]))
    app = create_app(hub, TOKEN, lifespan_hub=False)
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
        h = {"Authorization": f"Bearer {TOKEN}"}
        r = await client.post("/api/reminders/clear", headers=h)
        assert r.status_code == 200 and r.json() == {"deleted": 1}
    left = {x["id"] for x in await hub.list_reminders()}
    assert left == {pending["id"], busy["id"]}


async def test_recover_queued_reminder_before_message_is_stored(hub, monkeypatch):
    from unittest.mock import AsyncMock
    rid = uuid.UUID((await hub.create_reminder("Check the queue", datetime.now(UTC) + timedelta(hours=2)))["id"])
    with monkeypatch.context() as m:
        m.setattr(hub, "_dispatch_job", AsyncMock())
        await hub.fire_reminders(await due_now(hub, rid))
    row = await hub._reminder_row(rid)
    assert row["dispatch"] and row["agent_status"] == "queued"
    await hub._recover_dispatches()
    await hub._recover_dispatches()
    await wait_agent(hub, rid, "done")
    assert await hub.pool.fetchval("select count(*) from messages where session_id=$1", row["session_id"]) == 1
