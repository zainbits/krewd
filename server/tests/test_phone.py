"""Phone control (`krewd phone`, phone.py): a paired phone's link, the owner's Allow, commands relayed down the link,
screen changes, screenshots saved as tool images, the phone's Stop, and who may do what.

Needs KREWD_TEST_DATABASE_URL, like test_security.py (whose helpers this uses).
"""

from __future__ import annotations

import asyncio
import base64
import dataclasses
import json
import socket
import sys
import uuid

import httpx
import pytest
import uvicorn
from websockets.asyncio.client import connect

import krewd_server.browsers as browsers_module
from krewd_server import db, tls
from krewd_server.api import create_app
from krewd_server.config import Engine, Settings
from krewd_server.hub import Hub
from krewd_server.phone import tree_changes
from krewd_server.tool_images import named_in
from test_security import (CERT, DATABASE_URL, FAKE, RP_ID, SETUP, FakeBrowser, FakeKey, FakePhone, lan, local,
                           pair)

pytestmark = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")


def test_tree_changes_lists_new_lines_and_counts_the_gone_ones():
    before = ['[1] Text "Mom"', '[2] Text "Did you leave?"', '[3] Field "Message" (editable)']
    after = ['[1] Text "Mom"', '[2] Text "Did you leave?"', '[4] Text "Starters are out"', '[3] Field "Running late" (editable)']
    assert tree_changes(before, after) == ['[4] Text "Starters are out"', '[3] Field "Running late" (editable)',
                                           "(1 line gone since the last read)"]
    assert tree_changes(None, after) == after
    assert tree_changes(after, after) == []


def test_only_this_chats_images_are_taken_from_a_commands_output():
    chat = uuid.UUID("12345678-0000-0000-0000-000000000000")
    mine = "12345678-" + "a" * 20 + ".jpg"
    other = "87654321-" + "b" * 20 + ".jpg"
    text = f"Screenshot saved: /home/x/.krewd/common/tool-images/{mine}\nand /tmp/tool-images/{other}"
    assert named_in(text, chat) == [mine]


@pytest.fixture
async def hub(tmp_path, monkeypatch):
    monkeypatch.setattr(browsers_module, "Browser", FakeBrowser)
    pool = await db.connect(DATABASE_URL)
    await pool.execute(
        "drop table if exists waits, session_files, projects, board, board_cards, board_history, reminders, alerts, needs_items, push_tokens, browser_tabs, proposals, session_agents, routine_triggers, routine_runs, routine_versions, routine_notes_history, routines, messages, events,"
        " approvals, sessions, engines, devices, app_prefs, schema_version cascade"
    )
    cert, key = tmp_path / "tls.crt", tmp_path / "tls.key"
    tls.ensure_certificate(cert, key, ["127.0.0.1"])
    (tmp_path / "token").write_text(SETUP + "\n")
    settings = Settings(
        database_url=DATABASE_URL, host="127.0.0.1", port=0, workdir=tmp_path, token_file=tmp_path / "token",
        state_dir=tmp_path / "state", engines={"fake": Engine(id="fake", name="Fake", command=[sys.executable, str(FAKE)])},
        default_engine="fake", data_dir=tmp_path / "data", max_upload_mb=1, tls_cert=cert, tls_key=key,
        passkey_rp_id=RP_ID, passkey_certs=(CERT,),
    )
    hub = Hub(settings, pool)
    await hub.start()
    yield hub
    await hub.close()
    await pool.close()


@pytest.fixture
async def served(hub):
    """The API on a real loopback socket (WebSockets need one), no lifespan loops, as test_live does."""
    app = create_app(hub, SETUP, lifespan_hub=False)
    sock = socket.socket()
    sock.bind(("127.0.0.1", 0))
    port = sock.getsockname()[1]
    srv = uvicorn.Server(uvicorn.Config(app, log_level="warning", lifespan="off", ws_ping_interval=None, ws_ping_timeout=None))
    task = asyncio.create_task(srv.serve(sockets=[sock]))
    while not srv.started:
        await asyncio.sleep(0.02)
    yield app, f"127.0.0.1:{port}"
    srv.should_exit = True
    await task


async def receive(ws, kind: str, timeout: float = 10.0) -> dict:
    deadline = asyncio.get_running_loop().time() + timeout
    while True:
        remaining = deadline - asyncio.get_running_loop().time()
        message = json.loads(await asyncio.wait_for(ws.recv(), max(remaining, 0.01)))
        if message["type"] == kind:
            return message


async def test_an_allowed_chat_drives_the_phone_until_the_owner_stops_it(hub, served):
    app, address = served
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True, name="CMF Phone 2 Pro")).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("tell mom", "fake")
    other = await hub.create_session("something else", "fake")
    agent = httpx.AsyncClient(base_url=f"http://{address}", headers={"Authorization": f"Bearer {token}"}, timeout=30)

    # Nothing linked yet: the question lists no phone; a command without a grant is refused.
    asked = (await agent.post("/api/asks", json={"question": "Tell Mom on WhatsApp", "kind": "phone",
                                                 "session_id": chat["id"], "timeout": 60})).json()
    assert asked["kind"] == "phone" and asked["phones"] == []
    refused = await agent.post("/api/phone/command", json={"op": "screen", "session_id": chat["id"]})
    assert refused.status_code == 403

    # The agents' token cannot link as a phone.
    async with connect(f"ws://{address}/api/phone/link") as ws:
        await ws.send(json.dumps({"type": "hello", "token": token}))
        assert (await receive(ws, "error"))["status"] in (401, 403)

    async with connect(f"ws://{address}/api/phone/link") as ws:
        await ws.send(json.dumps({"type": "hello", "token": sess, "name": "A001"}))
        ready = await receive(ws, "ready")
        assert ready["name"] == "CMF Phone 2 Pro"
        state = (await agent.get("/api/phone")).json()
        assert state["phones"] == [{"id": phone.id, "name": "CMF Phone 2 Pro", "busy": None}]

        # The open question now lists the phone; only a paired device answers it, with the phone to use.
        events = await hub.events(0, uuid.UUID(chat["id"]))
        assert [e["payload"]["phones"] for e in events if e["kind"] == "ask"][-1][0]["id"] == phone.id
        assert (await agent.post(f"/api/asks/{asked['id']}/answer", json={"phone": phone.id})).status_code == 403
        async with lan(app, sess) as c:
            assert (await c.post(f"/api/asks/{asked['id']}/answer", json={"text": "yes"})).status_code == 422
            answered = await c.post(f"/api/asks/{asked['id']}/answer", json={"phone": phone.id})
            assert answered.status_code == 200, answered.text
            assert answered.json()["phone"] == phone.id and "Allowed" in answered.json()["answer"]
            # A device cannot run commands, even its own.
            assert (await c.post("/api/phone/command", json={"op": "screen", "session_id": chat["id"]})).status_code == 403
        grant = await receive(ws, "grant")
        assert grant["session_id"] == chat["id"] and grant["reason"] == "Tell Mom on WhatsApp"

        # Another chat may not use it, and cannot take it over.
        assert (await agent.post("/api/phone/command", json={"op": "screen", "session_id": other["id"]})).status_code == 403

        async def phone_answers(answer: dict) -> dict:
            cmd = await receive(ws, "cmd")
            await ws.send(json.dumps({"type": "result", "id": cmd["id"], **answer}))
            return cmd

        tree = 'Screen: WhatsApp (com.whatsapp) · 2 elements\n[1] Text "Mom"\n[2] Field "Message" (editable)'
        call = asyncio.create_task(agent.post("/api/phone/command", json={"op": "screen", "session_id": chat["id"]}))
        cmd = await phone_answers({"ok": True, "text": tree})
        assert cmd["op"] == "screen" and "changes" not in cmd["args"]
        assert (await call).json() == {"ok": True, "text": tree}

        tree2 = 'Screen: WhatsApp (com.whatsapp) · 3 elements\n[1] Text "Mom"\n[2] Text "Starters are out"\n[3] Field "Message" (editable)'
        call = asyncio.create_task(agent.post("/api/phone/command", json={"op": "screen", "args": {"changes": True},
                                                                          "session_id": chat["id"]}))
        await phone_answers({"ok": True, "text": tree2})
        changed = (await call).json()["text"].splitlines()
        assert changed == ["Screen: WhatsApp (com.whatsapp) · 3 elements", "(changes since the last read)",
                           '[2] Text "Starters are out"']

        # A failed action comes back as not ok, with the phone's words.
        call = asyncio.create_task(agent.post("/api/phone/command", json={"op": "tap", "args": {"ref": 9}, "session_id": chat["id"]}))
        await phone_answers({"ok": False, "text": "there is no element 9: read the screen again"})
        assert (await call).json() == {"ok": False, "text": "there is no element 9: read the screen again"}

        # A screenshot is saved like a tool image of the chat, and its path comes back.
        jpeg = b"\xff\xd8\xff\xe0fake-jpeg-bytes"
        call = asyncio.create_task(agent.post("/api/phone/command", json={"op": "shot", "session_id": chat["id"]}))
        await phone_answers({"ok": True, "text": "", "image": base64.b64encode(jpeg).decode()})
        shot = (await call).json()
        assert shot["ok"] and shot["image"].startswith(chat["id"][:8]) and shot["image"].endswith(".jpg")
        assert hub.tool_images.path(shot["image"]).read_bytes() == jpeg
        assert shot["path"] == str(hub.tool_images.root / shot["image"])

        # Bad arguments never reach the phone.
        for bad in ({"op": "tap"}, {"op": "scroll", "args": {"direction": "sideways"}}, {"op": "key", "args": {"key": "power"}},
                    {"op": "type"}, {"op": "reboot"}):
            assert (await agent.post("/api/phone/command", json={**bad, "session_id": chat["id"]})).status_code == 422, bad

        counts = (await agent.get("/api/phone")).json()["grants"][0]["counts"]
        assert counts == {"read": 2, "shot": 1}

        # The owner taps Stop on the pill: the grant ends and the chat hears of it.
        await ws.send(json.dumps({"type": "stop"}))
        await receive(ws, "release")
        for _ in range(50):
            if not (await agent.get("/api/phone")).json()["grants"]:
                break
            await asyncio.sleep(0.05)
        assert (await agent.post("/api/phone/command", json={"op": "screen", "session_id": chat["id"]})).status_code == 403
        events = await hub.events(0, uuid.UUID(chat["id"]))
        assert any(e["kind"] == "phone_stop" for e in events)

    # The link is gone: no phone is listed any more.
    for _ in range(50):
        if not (await agent.get("/api/phone")).json()["phones"]:
            break
        await asyncio.sleep(0.05)
    assert (await agent.get("/api/phone")).json()["phones"] == []
    await agent.aclose()


async def test_the_agent_ends_its_own_grant_and_a_phone_in_use_is_not_given_to_another_chat(hub, served):
    app, address = served
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True)).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    first = await hub.create_session("one", "fake")
    second = await hub.create_session("two", "fake")
    agent = httpx.AsyncClient(base_url=f"http://{address}", headers={"Authorization": f"Bearer {token}"}, timeout=30)
    async with connect(f"ws://{address}/api/phone/link") as ws:
        await ws.send(json.dumps({"type": "hello", "token": sess}))
        await receive(ws, "ready")
        a1 = (await agent.post("/api/asks", json={"question": "one", "kind": "phone", "session_id": first["id"], "timeout": 60})).json()
        a2 = (await agent.post("/api/asks", json={"question": "two", "kind": "phone", "session_id": second["id"], "timeout": 60})).json()
        async with lan(app, sess) as c:
            assert (await c.post(f"/api/asks/{a1['id']}/answer", json={"phone": phone.id})).status_code == 200
            busy = await c.post(f"/api/asks/{a2['id']}/answer", json={"phone": phone.id})
            assert busy.status_code == 409 and "another chat" in busy.json()["detail"]
            assert (await c.post(f"/api/asks/{a2['id']}/answer", json={"phone": str(uuid.uuid4())})).status_code == 409
        await receive(ws, "grant")
        released = await agent.post("/api/phone/release", json={"session_id": first["id"]})
        assert released.json()["released"] is True
        assert (await receive(ws, "release"))["session_id"] == first["id"]
        assert (await agent.post("/api/phone/release", json={"session_id": first["id"]})).json()["released"] is False
    await agent.aclose()


async def test_a_phone_allows_itself_while_its_service_is_off_and_the_first_command_waits_for_it(hub, served):
    app, address = served
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True, name="A001")).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("battery", "fake")
    agent = httpx.AsyncClient(base_url=f"http://{address}", headers={"Authorization": f"Bearer {token}"}, timeout=30)

    # Nothing linked (the service is off until a chat uses the phone): the phone still allows itself.
    asked = (await agent.post("/api/asks", json={"question": "Read the battery", "kind": "phone",
                                                 "session_id": chat["id"], "timeout": 60})).json()
    assert asked["phones"] == []
    async with lan(app, sess) as c:
        answered = await c.post(f"/api/asks/{asked['id']}/answer", json={"phone": phone.id})
        assert answered.status_code == 200, answered.text
        assert "(A001)" in answered.json()["answer"]

    # The agent's first command waits while the phone turns its service on and links.
    command = asyncio.create_task(agent.post("/api/phone/command", json={"op": "screen", "session_id": chat["id"]}))
    await asyncio.sleep(0.5)
    assert not command.done()
    async with connect(f"ws://{address}/api/phone/link") as ws:
        await ws.send(json.dumps({"type": "hello", "token": sess}))
        ready = await receive(ws, "ready")
        assert ready["grant"]["session_id"] == chat["id"]
        cmd = await receive(ws, "cmd")
        await ws.send(json.dumps({"type": "result", "id": cmd["id"], "ok": True, "text": "Screen: Settings · 1 element\n[1] Text \"57%\""}))
        result = await command
        assert result.status_code == 200 and "57%" in result.json()["text"]
    await agent.aclose()
