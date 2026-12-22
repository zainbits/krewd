"""A tab's socket (/api/browser/tabs/{id}/live) against a real server and a stand-in for Brave's DevTools port:
frames down as binary messages, acks, the full-size frame of a still page, input up in order and merged.

Needs KREWD_TEST_DATABASE_URL, like test_live.py (whose server fixture this follows).
"""

from __future__ import annotations

import asyncio
import base64
import dataclasses
import http
import json
import socket

import pytest
import uvicorn
from websockets.asyncio.client import connect
from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed

from krewd_server import browser as browser_mod
from krewd_server.api import create_app
from test_flow import DATABASE_URL, TOKEN, hub  # noqa: F401  (hub is a fixture)

pytestmark = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")


class FakeBrave:
    """Brave's DevTools port with one tab, T1: the HTTP list, and a page connection that answers every call."""

    def __init__(self):
        self.calls: list[tuple[str, dict]] = []
        self.page = None
        self.session = 0
        self.slow_wheel = 0.0  # seconds the next mouse wheel takes (Brave busy)
        self.port = 0

    def http(self, connection, request):
        if request.headers.get("Upgrade"):
            return None
        if request.path == "/json/list":
            body = [{"id": "T1", "type": "page", "url": "https://example.com/", "title": "Example"}]
        elif request.path == "/json/version":
            body = {"webSocketDebuggerUrl": f"ws://127.0.0.1:{self.port}/devtools/browser/b"}
        else:
            return connection.respond(http.HTTPStatus.OK, "Target activated\n")
        return connection.respond(http.HTTPStatus.OK, json.dumps(body))

    async def serve(self, ws):
        if "/devtools/page/" in ws.request.path:
            self.page = ws
        async for raw in ws:
            message = json.loads(raw)
            asyncio.create_task(self.answer(ws, message))

    async def answer(self, ws, message):
        method, params = message["method"], message.get("params") or {}
        self.calls.append((method, params))
        result: dict = {}
        if method == "Page.captureScreenshot":
            result = {"data": base64.b64encode(b"SHARP").decode()}
        elif method == "Runtime.evaluate":
            result = {"result": {"value": {"editable": True, "password": False}}}
        elif method == "Input.dispatchMouseEvent" and params.get("type") == "mouseWheel" and self.slow_wheel:
            delay, self.slow_wheel = self.slow_wheel, 0.0
            await asyncio.sleep(delay)
        try:
            await ws.send(json.dumps({"id": message["id"], "result": result}))
        except ConnectionClosed:
            pass

    async def paint(self, jpeg: bytes) -> None:
        self.session += 1
        await self.page.send(json.dumps({"method": "Page.screencastFrame", "params": {
            "data": base64.b64encode(jpeg).decode(), "sessionId": self.session,
            "metadata": {"deviceWidth": 1920, "deviceHeight": 1000, "scrollOffsetY": 40}}}))

    def sent(self, method: str) -> list[dict]:
        return [p for m, p in self.calls if m == method]


@pytest.fixture
async def brave():
    fake = FakeBrave()
    async with serve(fake.serve, "127.0.0.1", 0, process_request=fake.http) as server:
        fake.port = server.sockets[0].getsockname()[1]
        yield fake


@pytest.fixture
async def server(hub, brave, monkeypatch):
    monkeypatch.setattr(browser_mod, "STILL_SECONDS", 0.05)
    monkeypatch.setattr(browser_mod, "KEEPALIVE_SECONDS", 0.4)
    hub.settings = dataclasses.replace(hub.settings, cdp_port=brave.port)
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


def hello(**more) -> str:
    return json.dumps({"type": "hello", "token": TOKEN, "quality": "standard", "width": 1080, "height": 2000,
                       "sharp": True, **more})


async def text(ws, kind: str, timeout: float = 5.0) -> dict:
    """The next text message of [kind], skipping frames and other messages."""
    deadline = asyncio.get_running_loop().time() + timeout
    while True:
        raw = await asyncio.wait_for(ws.recv(), max(deadline - asyncio.get_running_loop().time(), 0.01))
        if isinstance(raw, str) and json.loads(raw)["type"] == kind:
            return json.loads(raw)


async def picture(ws, timeout: float = 5.0) -> tuple[dict, bytes]:
    """The next frame: its header and its JPEG."""
    deadline = asyncio.get_running_loop().time() + timeout
    while True:
        raw = await asyncio.wait_for(ws.recv(), max(deadline - asyncio.get_running_loop().time(), 0.01))
        if isinstance(raw, bytes):
            size = int.from_bytes(raw[:2], "big")
            return json.loads(raw[2:2 + size]), raw[2 + size:]


async def started(brave: FakeBrave) -> dict:
    for _ in range(200):
        if brave.sent("Page.startScreencast"):
            return brave.sent("Page.startScreencast")[-1]
        await asyncio.sleep(0.01)
    raise AssertionError("no screencast was started")


async def test_frames_come_sized_to_the_viewer_and_a_sharp_one_once_still(brave, server):
    async with connect(f"ws://{server}/api/browser/tabs/T1/live") as ws:
        await ws.send(hello())
        assert (await text(ws, "ready"))["version"]
        cast = await started(brave)
        assert (cast["maxWidth"], cast["maxHeight"], cast["quality"]) == (1080, 1920, 50)
        await brave.paint(b"JPEG-A")
        head, jpeg = await picture(ws)
        assert jpeg == b"JPEG-A" and head == {"n": head["n"], "w": 1920, "h": 1000, "view": "horizontal", "sy": 40,
                                              "ch": 0, "sharp": False, "mime": "image/jpeg"}
        await ws.send(json.dumps({"type": "ack", "n": head["n"]}))
        sharp, jpeg = await picture(ws)
        assert jpeg == b"SHARP" and sharp["sharp"] and sharp["n"] > head["n"]
        await ws.send(json.dumps({"type": "ack", "n": sharp["n"]}))
        assert await text(ws, "keepalive")  # still: no picture again, only a sign of life
        await ws.send(json.dumps({"type": "alive"}))
        # Zoomed in: the viewer asks for a larger picture, and the screencast follows.
        await ws.send(json.dumps({"type": "size", "width": 1900, "height": 1900}))
        for _ in range(200):
            if brave.sent("Page.startScreencast")[-1]["maxWidth"] == 1904:
                break
            await asyncio.sleep(0.01)
        assert brave.sent("Page.startScreencast")[-1]["maxWidth"] == 1904


async def test_input_goes_up_the_socket_in_order_and_merged(brave, server):
    async with connect(f"ws://{server}/api/browser/tabs/T1/live") as ws:
        await ws.send(hello())
        await text(ws, "ready")
        await started(brave)
        await brave.paint(b"JPEG-A")
        await picture(ws)
        click = {"type": "mouse", "action": "click", "x": 0.5, "y": 0.5}
        await ws.send(json.dumps({"type": "input", "id": 1, "event": click}))
        assert await text(ws, "result") == {"type": "result", "id": 1, "ok": True, "editable": True, "password": False}
        pressed = [p for p in brave.sent("Input.dispatchMouseEvent") if p["type"] == "mousePressed"]
        assert pressed[0]["x"] == 960 and pressed[0]["y"] == 500

        # Brave is busy with the first scroll: the ones sent meanwhile become one.
        brave.slow_wheel = 0.3
        scroll = lambda dy: json.dumps({"type": "input", "event": {"type": "scroll", "x": 0.5, "y": 0.5, "dx": 0, "dy": dy}})  # noqa: E731
        await ws.send(scroll(0.1))
        await asyncio.sleep(0.1)
        for _ in range(4):
            await ws.send(scroll(0.05))
        await ws.send(json.dumps({"type": "input", "id": 2, "event": {"type": "key", "key": "Enter"}}))
        assert (await text(ws, "result"))["id"] == 2
        wheels = [p for p in brave.sent("Input.dispatchMouseEvent") if p["type"] == "mouseWheel"]
        assert [round(p["deltaY"]) for p in wheels] == [100, 200]

        await ws.send(json.dumps({"type": "input", "id": 3, "event": {"type": "key", "key": "NoSuchKey"}}))
        assert (await text(ws, "result"))["status"] == 422
        await ws.send(json.dumps({"type": "input", "id": 4, "event": {"type": 7}}))
        assert (await text(ws, "result"))["status"] == 422


async def test_input_is_refused_while_an_agent_uses_the_tab(hub, brave, server, monkeypatch):
    monkeypatch.setattr(hub, "tab_busy", lambda tab_id: "a-chat")
    async with connect(f"ws://{server}/api/browser/tabs/T1/live") as ws:
        await ws.send(hello())
        await text(ws, "ready")
        await ws.send(json.dumps({"type": "input", "id": 1, "event": {"type": "key", "key": "Enter"}}))
        result = await text(ws, "result")
        assert result["ok"] is False and result["status"] == 409
        assert not brave.sent("Input.dispatchKeyEvent")


async def test_a_wrong_token_or_a_closed_tab_is_refused(brave, server):
    async with connect(f"ws://{server}/api/browser/tabs/T1/live") as ws:
        await ws.send(json.dumps({"type": "hello", "token": "wrong"}))
        assert (await text(ws, "error"))["status"] == 401
        with pytest.raises(ConnectionClosed):
            await ws.recv()
    async with connect(f"ws://{server}/api/browser/tabs/NOPE/live") as ws:
        await ws.send(hello())
        assert (await text(ws, "error"))["status"] == 404


async def test_the_multipart_stream_still_works_and_takes_a_size(brave, server):
    import httpx

    async with httpx.AsyncClient(base_url=f"http://{server}") as client:
        url = "/api/browser/tabs/T1/stream?width=720&height=1280"
        async with client.stream("GET", url, headers={"Authorization": f"Bearer {TOKEN}"}) as response:
            assert response.status_code == 200
            cast = await started(brave)
            assert (cast["maxWidth"], cast["maxHeight"]) == (720, 1280)
            await brave.paint(b"JPEG-A")
            got = b""
            async for chunk in response.aiter_bytes():
                got += chunk
                if b"JPEG-A" in got:
                    break
            assert b"X-Viewport: 1920x1000" in got
