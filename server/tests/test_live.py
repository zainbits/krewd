"""The live connection (/api/live), the one-call snapshot and the clients' connection log, against a real server.

Needs KREWD_TEST_DATABASE_URL, like test_flow.py (whose hub fixture this uses).
"""

from __future__ import annotations

import asyncio
import json
import socket
import uuid

import httpx
import pytest
import uvicorn
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosed

from krewd_server.api import create_app
from test_flow import DATABASE_URL, TOKEN, hub, wait_for  # noqa: F401  (hub is a fixture)

pytestmark = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")
HEADERS = {"Authorization": f"Bearer {TOKEN}"}


@pytest.fixture
async def server(hub):
    """The API on a real loopback socket (WebSockets need one), with no protocol-level pings, as in production."""
    app = create_app(hub, TOKEN, lifespan_hub=False)
    sock = socket.socket()
    sock.bind(("127.0.0.1", 0))
    port = sock.getsockname()[1]
    srv = uvicorn.Server(uvicorn.Config(app, log_level="warning", ws_ping_interval=None, ws_ping_timeout=None))
    task = asyncio.create_task(srv.serve(sockets=[sock]))
    while not srv.started:
        await asyncio.sleep(0.02)
    yield f"127.0.0.1:{port}"
    srv.should_exit = True
    await task


async def receive(ws, kind: str, timeout: float = 10.0) -> dict:
    """The next message of [kind], skipping others."""
    deadline = asyncio.get_running_loop().time() + timeout
    while True:
        remaining = deadline - asyncio.get_running_loop().time()
        message = json.loads(await asyncio.wait_for(ws.recv(), max(remaining, 0.01)))
        if message["type"] == kind:
            return message


async def test_live_sends_events_and_answers_pings(hub, server):
    async with httpx.AsyncClient(base_url=f"http://{server}") as client:
        snap = (await client.get("/api/snapshot", headers=HEADERS)).json()
        for key in ("version", "last_seq", "engines", "sessions", "approvals", "proposals", "routines", "reminders",
                    "needs", "prefs", "secrets", "asks"):
            assert key in snap, key
        async with connect(f"ws://{server}/api/live") as ws:
            await ws.send(json.dumps({"type": "hello", "token": TOKEN, "after": snap["last_seq"]}))
            ready = await receive(ws, "ready")
            assert ready["last_seq"] == snap["last_seq"]
            created = await client.post("/api/sessions", json={"text": "hi"}, headers=HEADERS)
            sid = created.json()["id"]
            got = await receive(ws, "events")
            assert got["events"] and got["last_seq"] > snap["last_seq"]
            assert any(e["session_id"] == sid for e in got["events"])
            await ws.send(json.dumps({"type": "ping", "id": 7}))
            pong = await receive(ws, "pong")
            assert pong["id"] == 7 and pong["last_seq"] >= got["last_seq"]
            await wait_for(hub, uuid.UUID(sid), "turn_end")
        # A reconnect from the last seq seen gets only what came after it, nothing twice.
        async with connect(f"ws://{server}/api/live") as ws:
            await ws.send(json.dumps({"type": "hello", "token": TOKEN, "after": got["last_seq"]}))
            await receive(ws, "ready")
            rest = await receive(ws, "events")
            assert all(e["seq"] > got["last_seq"] for e in rest["events"])


async def test_live_refuses_a_wrong_token_and_bad_hello(server):
    async with connect(f"ws://{server}/api/live") as ws:
        await ws.send(json.dumps({"type": "hello", "token": "nope", "after": 0}))
        error = await receive(ws, "error")
        assert error["status"] == 401
        with pytest.raises(ConnectionClosed) as closed:
            await asyncio.wait_for(ws.recv(), 5)
        assert closed.value.rcvd.code == 4401
    async with connect(f"ws://{server}/api/live") as ws:
        await ws.send(json.dumps({"type": "ping"}))
        with pytest.raises(ConnectionClosed) as closed:
            await asyncio.wait_for(ws.recv(), 5)
        assert closed.value.rcvd.code == 4400


async def test_client_log_is_written(hub, server):
    async with httpx.AsyncClient(base_url=f"http://{server}") as client:
        entries = [{"t": "2026-12-12T10:00:00Z", "kind": "back", "away_s": 42}, {"t": "x", "kind": "online", "ms": 310}]
        r = await client.post("/api/client-log", json={"client": "android", "entries": entries}, headers=HEADERS)
        assert r.status_code == 200 and r.json()["written"] == 2
        assert (await client.post("/api/client-log", json={"client": "web", "entries": []})).status_code == 401
    lines = (hub.settings.state_dir / "client-connection.log").read_text().splitlines()
    assert [json.loads(line)["kind"] for line in lines] == ["back", "online"]
    assert json.loads(lines[0])["from"].startswith("android/")


async def test_a_stopping_server_tells_the_open_apps_once(hub, server):
    hello = json.dumps({"type": "hello", "token": TOKEN, "after": 0})
    async with connect(f"ws://{server}/api/live") as ws:
        await ws.send(hello)
        await receive(ws, "ready")
        assert len(hub.live_apps) == 1
        await hub.say_restarting()
        await receive(ws, "restarting")
        await hub.say_restarting()
        with pytest.raises(asyncio.TimeoutError):
            await receive(ws, "restarting", timeout=0.5)
        async with connect(f"ws://{server}/api/live") as late:  # it came in the last seconds
            await late.send(hello)
            await receive(late, "ready")
            await receive(late, "restarting")
    await wait_until_gone(hub)


async def wait_until_gone(hub) -> None:
    for _ in range(100):
        if not hub.live_apps:
            return
        await asyncio.sleep(0.02)
    raise AssertionError("a closed connection is still in live_apps")
