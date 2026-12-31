"""Waits: a chat is woken once when a program ends, a file appears or a time comes, also over crashes and restarts."""
from __future__ import annotations

import asyncio
import os
import subprocess
import uuid
from datetime import UTC, datetime, timedelta

import pytest

from krewd_server import waits
from krewd_server.hub import Hub
from krewd_server.routines import Invalid

from test_flow import DATABASE_URL, hub, wait_for  # noqa: F401

pytestmark = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")


async def chat(hub, text="hello") -> uuid.UUID:
    sid = uuid.UUID((await hub.create_session(text))["id"])
    await wait_for(hub, sid, "turn_end")
    return sid


async def wakes(hub, sid) -> list:
    return await hub.pool.fetch("select * from messages where session_id = $1 and purpose = 'wait' order by created_at", sid)


async def until(check, timeout=10.0):
    end = asyncio.get_running_loop().time() + timeout
    while asyncio.get_running_loop().time() < end:
        if got := await check():
            return got
        await asyncio.sleep(0.05)
    raise AssertionError("never happened")


async def status(hub, w) -> str:
    return await hub.pool.fetchval("select status from waits where id = $1", uuid.UUID(w["id"]))


async def settled(hub, w, want="done"):
    async def check():
        return await status(hub, w) == want
    await until(check)


async def test_program_end_wakes_once(hub):
    sid = await chat(hub)
    p = subprocess.Popen(["sleep", "60"])
    w = await hub.add_wait(sid, "the render", pids=[p.pid])
    again = await hub.add_wait(sid, "the full render", pids=[p.pid])
    assert again["id"] == w["id"]
    assert await hub.fire_waits() == 0
    p.kill()  # still a zombie of this test: counts as ended
    await settled(hub, w)
    await asyncio.gather(*(hub.fire_waits() for _ in range(5)))
    got = await wakes(hub, sid)
    assert len(got) == 1 and "the full render" in got[0]["text"] and "the program ended" in got[0]["text"]
    p.wait()


async def test_what_is_over_already_is_said_at_once(hub, tmp_path):
    sid = await chat(hub)
    (tmp_path / "there").write_text("x")
    for bad in ({"pids": [2**22 - 3]}, {"tmux": "no-such-session"}, {"file": str(tmp_path / "there")}, {},
                {"at": datetime.now(UTC) - timedelta(seconds=1)}):
        with pytest.raises(Invalid):
            await hub.add_wait(sid, "x", **bad)


async def test_program_gone_without_its_file_and_file_that_appears(hub, tmp_path):
    sid = await chat(hub)
    p = subprocess.Popen(["sleep", "60"])
    w = await hub.add_wait(sid, "film", pids=[p.pid], file=str(tmp_path / "film.mp4"))
    p.kill(); p.wait()
    await settled(hub, w)
    assert "may have failed" in (await wakes(hub, sid))[0]["text"]
    w = await hub.add_wait(sid, "sound", file=str(tmp_path / "sound.wav"))
    (tmp_path / "sound.wav").write_text("x")
    await settled(hub, w)
    assert "sound.wav is there" in (await wakes(hub, sid))[1]["text"]


async def test_several_over_together_are_one_message(hub):
    sid = await chat(hub)
    ps = [subprocess.Popen(["sleep", "60"]) for _ in range(3)]
    now = datetime.now(UTC)
    ws = [await hub.add_wait(sid, f"job {i}", pids=[p.pid], at=now + timedelta(minutes=5)) for i, p in enumerate(ps)]
    await hub.fire_waits(now + timedelta(minutes=6))
    for w in ws:
        await settled(hub, w)
    assert len(await wakes(hub, sid)) == 1
    for p in ps:
        p.kill(); p.wait()


async def test_a_running_turn_hears_it_inside(hub):
    sid = await chat(hub)
    await hub.send(sid, "hold")
    await until(lambda: hub.pool.fetchval("select status = 'running' from sessions where id = $1", sid))
    w = await hub.add_wait(sid, "job", at=datetime.now(UTC) + timedelta(minutes=5))
    await asyncio.sleep(0.3)
    await hub.fire_waits(datetime.now(UTC) + timedelta(minutes=6))
    m = (await wakes(hub, sid))[0]
    assert m["delivered_how"] == "steered" and await status(hub, w) == "woken"
    await hub.cancel(sid)
    await settled(hub, w)


async def test_dies_at_each_step(hub):
    """The server dies between storing the reason, the message and the mark: each time exactly one wake-up."""
    sid = await chat(hub)
    later = datetime.now(UTC) + timedelta(hours=1)
    hub.waits_loop.cancel()
    # 1: died before the message was stored
    w = await hub.add_wait(sid, "one", at=later)
    await hub.pool.execute("update waits set status = 'firing', reason = 'x', message_id = $1", uuid.uuid4())
    await hub._waits_recover(); await hub.fire_waits(); await settled(hub, w)
    assert len(await wakes(hub, sid)) == 1
    # 2: died after the message ran, before the mark: the turn's end settled it already
    w = await hub.add_wait(sid, "two", at=later)
    mid = uuid.uuid4()
    await hub.pool.execute("update waits set status = 'firing', reason = 'x', message_id = $1 where id = $2", mid, uuid.UUID(w["id"]))
    await hub.send(sid, "two", purpose="wait", client_id=f"wait:{mid}", message_id=mid)
    await settled(hub, w); await hub.fire_waits()
    assert len(await wakes(hub, sid)) == 2


async def test_restart_keeps_waits_and_tells_a_cut_turn_again(hub):
    sid = await chat(hub)
    p = subprocess.Popen(["sleep", "60"])
    keep = await hub.add_wait(sid, "long job", pids=[p.pid])
    cut = await hub.add_wait(sid, "hold this", at=datetime.now(UTC) + timedelta(minutes=5))  # "hold": the fake's turn stays open
    await hub.fire_waits(datetime.now(UTC) + timedelta(minutes=6))
    await until(lambda: hub.pool.fetchval("select status = 'running' from sessions where id = $1", sid))
    settings, pool = hub.settings, hub.pool
    # A kill -9: no tidy close, so the turn never ends in the database.
    hub.closing = True
    for t in [hub.waits_loop, hub.scheduler, hub.board_loop, *(rt.worker for rt in hub.runtimes.values() if rt.worker)]:
        t.cancel()
    await asyncio.sleep(0.1)
    for proc in list(hub.procs.values()):
        await proc.stop()
    await pool.execute("update sessions set status = 'running' where id = $1", sid)
    await pool.execute("update waits set status = 'woken' where id = $1", uuid.UUID(cut["id"]))
    second = Hub(settings, pool)
    await second.start()
    try:
        async def told():
            return len(await wakes(second, sid)) == 2
        await until(told)
        assert "told again" in (await wakes(second, sid))[1]["text"]
        assert await status(second, keep) == "waiting"
        await second.cancel(sid)
        p.kill()
        await settled(second, keep)
        assert len(await wakes(second, sid)) == 3
    finally:
        p.kill(); p.wait()
        second.closing = True
        second.waits_loop.cancel()
        for proc in list(second.procs.values()):
            await proc.stop()


async def test_a_reboot_and_a_reused_pid(hub):
    sid = await chat(hub)
    w = await hub.add_wait(sid, "job", pids=[os.getpid()])
    await hub.pool.execute("update waits set boot = 'another'")
    await settled(hub, w)
    assert "computer restarted" in (await wakes(hub, sid))[0]["text"]
    w = await hub.add_wait(sid, "job", pids=[os.getpid()])
    await hub.pool.execute("update waits set programs = jsonb_set(programs, '{0,start}', '1') where id = $1", uuid.UUID(w["id"]))
    await settled(hub, w)


async def test_failed_turn_keeps_the_wait_for_wake_now(hub):
    sid = await chat(hub)
    w = await hub.add_wait(sid, "crash", at=datetime.now(UTC) + timedelta(minutes=5))  # the fake agent dies on "crash"
    await hub.fire_waits(datetime.now(UTC) + timedelta(minutes=6))
    await settled(hub, w, "failed")
    assert [x["status"] for x in await hub.list_waits()] == ["failed"]
    await hub.pool.execute("update waits set what = 'fine'")
    await hub.wake_now(uuid.UUID(w["id"]))
    await settled(hub, w)
    # The owner going on in the chat settles it too.
    w = await hub.add_wait(sid, "crash", at=datetime.now(UTC) + timedelta(minutes=5))
    await hub.fire_waits(datetime.now(UTC) + timedelta(minutes=6))
    await settled(hub, w, "failed")
    await hub.send(sid, "go on")
    await settled(hub, w)


async def test_the_apps_hear_each_change_once(hub):
    sid = await chat(hub)
    async def lists():
        return [e["payload"]["waits"] for e in await hub.pool.fetch("select payload from events where kind = 'waits' order by seq")]
    w = await hub.add_wait(sid, "job", at=datetime.now(UTC) + timedelta(minutes=5), expect_at=datetime.now(UTC) + timedelta(minutes=4))
    now = await lists()
    assert len(now) == 1 and [(x["what"], x["status"], x["own"]) for x in now[0]] == [("job", "waiting", False)]
    before = await hub.pool.fetchval("select max(seq) from events where kind = 'waits'")
    await hub.waits_changed()
    assert await hub.pool.fetchval("select max(seq) from events where kind = 'waits'") == before
    await hub.fire_waits(datetime.now(UTC) + timedelta(minutes=6))
    await settled(hub, w)
    assert await lists() == [[]]
    told = await wait_for(hub, sid, "user", lambda p: p.get("purpose") == "wait")
    assert told["meta"]["title"] == "Done waiting: job"
    await hub.add_wait(sid, "job", at=datetime.now(UTC) + timedelta(minutes=5))
    await hub.delete_session(sid)
    assert await lists() == [[]]


async def test_what_an_agent_waits_for_itself(hub, monkeypatch):
    """A background command is a child of the chat's own agent process and carries the chat's mark."""
    from krewd_server.resources import Proc

    sid = await chat(hub)
    mark = "11111111-2222-3333-4444-555555555555"
    await hub.pool.execute("update sessions set agent_session = $2 where id = $1", sid, mark)
    agent = next(p.pid for p in hub.procs.values() if p.pid)
    table = {agent: Proc(agent, 1, 5, "acp", "acp", 0), 900: Proc(900, agent, 6, "claude", f"claude --resume {mark}", 0),
             901: Proc(901, 900, 7, "bash", "bash -c until x; do sleep 1; done", 0, mark), 902: Proc(902, 901, 8, "sleep", "sleep 1", 0, mark),
             903: Proc(903, 900, 7, "node", "an-mcp-server", 0)}
    monkeypatch.setattr(waits.resources, "processes", lambda: table)
    hub.look_at_own_waits(0)
    async def listed():
        return [w for w in await hub.list_waits() if w["own"]]
    got = await until(listed)
    assert [w["session_id"] for w in got] == [str(sid)] and got[0]["id"] == "own-901-7"


async def test_a_card_that_waits(hub):
    """`krewd wait` in a card's chat: the card shows as working in the background, and pausing it ends the wait."""
    card = await hub.board_add("render it", title="Render")
    cid = uuid.UUID(card["id"])
    sid = await chat(hub)
    await hub.pool.execute("update board_cards set session_id = $2, stage = 'progress', state = 'running' where id = $1", cid, sid)
    from krewd_server.board import CardChat
    hub.runtimes[sid].card = CardChat(cid, 'Render')
    w = await hub.add_wait(sid, "the render", at=datetime.now(UTC) + timedelta(hours=1))
    await hub.send(sid, "go on", purpose="board")
    async def waiting():
        c = await hub.pool.fetchrow("select state, line from board_cards where id = $1", cid)
        return (c["state"], c["line"]) == ("background", "the render")
    await until(waiting)
    await hub.board_pause(cid)
    assert await status(hub, w) == "cancelled"


async def test_cancel_and_deleted_chat(hub):
    sid = await chat(hub)
    w = await hub.add_wait(sid, "job", at=datetime.now(UTC) + timedelta(minutes=5))
    await hub.cancel_wait(uuid.UUID(w["id"]))
    await hub.fire_waits(datetime.now(UTC) + timedelta(minutes=6))
    assert not await wakes(hub, sid)
    await hub.add_wait(sid, "job", at=datetime.now(UTC) + timedelta(minutes=5))
    await hub.pool.execute("delete from sessions where id = $1", sid)
    assert await hub.pool.fetchval("select count(*) from waits") == 0
    assert waits.TICK <= 2


async def test_a_restart_that_cancels_the_turn_is_not_the_end_of_it(hub):
    """The app's restart ends the agents first; Claude Code answers the running prompt with "cancelled"."""
    sid = await chat(hub)
    w = await hub.add_wait(sid, "hold this", at=datetime.now(UTC) + timedelta(minutes=5))
    await hub.fire_waits(datetime.now(UTC) + timedelta(minutes=6))
    await until(lambda: hub.pool.fetchval("select status = 'running' from sessions where id = $1", sid))
    hub.restarting = True
    rt = hub.runtimes[sid]
    await until(lambda: asyncio.sleep(0, rt.agent_session))
    await hub.procs[rt.slot].notify("session/cancel", {"sessionId": rt.agent_session})
    await wait_for(hub, sid, "turn_end", lambda p: p["stop_reason"] == "cancelled")
    await asyncio.sleep(0.2)
    assert await status(hub, w) == "woken"
    await hub._waits_recover()
    assert await status(hub, w) == "firing"


async def test_spontaneous_turn_settles_its_injected_wake(hub):
    sid = await chat(hub)
    rt = await hub._runtime(sid)
    await hub._agent_turn_started(rt)
    w = await hub.add_wait(sid, "check", at=datetime.now(UTC) + timedelta(minutes=2))
    mid = uuid.uuid4()
    await hub.pool.execute("update waits set status='woken',message_id=$1 where id=$2", mid, uuid.UUID(w["id"]))
    rt.turn_messages.append(mid)
    await hub._agent_turn_ended(rt, "end_turn")
    assert await status(hub, w) == "done" and not rt.turn_messages


async def test_recovery_needs_one_explicit_wake_and_only_one_delivery(hub):
    sid = await chat(hub)
    await hub.offer_recovery(sid, "quota", "Usage limit")
    [failed] = await hub.list_waits()
    wid = uuid.UUID(failed["id"])
    assert failed["recovery"] == "quota" and failed["status"] == "failed"
    # The previous turn's end event can precede its final wait update.
    previous = await hub.pool.fetchval("select id from messages where session_id=$1", sid)
    await hub._waits_settled(sid, [previous], "end_turn", False)
    assert await status(hub, failed) == "failed"
    await asyncio.gather(hub.wake_now(wid), hub.wake_now(wid))
    await settled(hub, failed)
    assert len(await wakes(hub, sid)) == 1


async def test_reset_wake_is_opt_in_and_waits_for_last_exhausted_window(hub, monkeypatch):
    from unittest.mock import AsyncMock
    sid = await chat(hub)
    now = datetime.now(UTC)
    await hub.offer_recovery(sid, "quota", "Usage limit")
    [failed] = await hub.list_waits()
    wid = uuid.UUID(failed["id"])
    monkeypatch.setattr(hub, "plan_meter", AsyncMock(return_value={"windows": [
        {"used_percent": 100, "resets_at": (now + timedelta(hours=i)).isoformat()} for i in [1, 2]]}))
    await hub.schedule_recovery(wid)
    await hub.fire_waits(now + timedelta(minutes=75))
    assert not await wakes(hub, sid)
    await hub.fire_waits(now + timedelta(minutes=125))
    await settled(hub, failed)
    assert len(await wakes(hub, sid)) == 1


async def test_legacy_chat_error_offers_manual_recovery_until_dismissed(hub):
    sid = await chat(hub)
    await hub.pool.execute("update sessions set status='error' where id=$1", sid)
    await hub.emit(sid, "error", {"message": "Usage limit reached."})
    await hub.restore_failures()
    [w] = await hub.list_waits()
    assert w["recovery"] == "quota" and w["status"] == "failed"
    await hub.fire_waits(datetime.now(UTC) + timedelta(hours=12))
    assert not await wakes(hub, sid)
    await hub.cancel_wait(uuid.UUID(w["id"]))
    await hub.restore_failures()
    assert not await hub.list_waits()


async def test_wake_lost_ack_does_not_duplicate_or_stick(hub, monkeypatch):
    sid = await chat(hub)
    await hub.offer_recovery(sid, "quota", "Usage limit")
    [w] = await hub.list_waits()
    send = hub.send

    async def lost(*args, **kwargs):
        await send(*args, **kwargs)
        raise RuntimeError("lost acknowledgement")

    monkeypatch.setattr(hub, "send", lost)
    await hub.wake_now(uuid.UUID(w["id"]))
    await settled(hub, w)
    assert len(await wakes(hub, sid)) == 1


async def test_retry_that_fails_again_reports_the_latest_error(hub, monkeypatch):
    from unittest.mock import AsyncMock
    sid = await chat(hub)
    await hub.offer_recovery(sid, "quota", "Usage limit")
    [w] = await hub.list_waits()
    monkeypatch.setattr(hub, "retry_prompt", AsyncMock(return_value=("wait", "crash", {})))
    await hub.wake_now(uuid.UUID(w["id"]))
    await settled(hub, w, "failed")
    [again] = await hub.list_waits()
    assert again["id"] == w["id"] and again["detail"] != "Usage limit" and not again["waking"]


async def test_quota_without_reset_does_not_guess_a_time(hub, monkeypatch):
    from unittest.mock import AsyncMock
    from krewd_server.hub import Conflict
    sid = await chat(hub)
    await hub.offer_recovery(sid, "quota", "Usage limit")
    [w] = await hub.list_waits()
    monkeypatch.setattr(hub, "plan_meter", AsyncMock(return_value={"windows": [{"used_percent": 100, "resets_at": None}]}))
    with pytest.raises(Conflict, match="No confirmed reset"):
        await hub.schedule_recovery(uuid.UUID(w["id"]))
    assert await status(hub, w) == "failed"


async def test_manual_retry_card_clears_on_delivery_before_turn_end(hub, monkeypatch):
    from unittest.mock import AsyncMock

    sid = await chat(hub)
    await hub.offer_recovery(sid, "quota", "Usage limit")
    [w] = await hub.list_waits()
    monkeypatch.setattr(hub, "retry_prompt", AsyncMock(return_value=("wait", "hold", {})))
    await hub.wake_now(uuid.UUID(w["id"]))

    async def cleared():
        return not await hub.list_waits() and not hub.waits_sent

    await until(cleared)
    assert await status(hub, w) == "woken"
    await hub.cancel(sid)
    await settled(hub, w)
