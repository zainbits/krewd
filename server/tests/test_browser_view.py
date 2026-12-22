"""The vertical view: the phone's last size for an agent's "vertical", and it outlives an idle connection."""

from __future__ import annotations

import asyncio

from krewd_server import browser as browser_mod
from krewd_server.browser import DEFAULT_PHONE_VIEW, Browser


class FakeLink:
    def __init__(self, target_id: str):
        self.target_id = target_id
        self.emulated = False
        self.watching = []
        self.casting = None
        self.still_task = None
        self.frame = self.cast = None
        self.calls: list[tuple[str, dict]] = []
        self.ws = self
        self.closed = False

    async def call(self, method, params=None, timeout=None):
        self.calls.append((method, params or {}))
        return {}

    async def close(self):
        self.closed = True


def make(monkeypatch) -> tuple[Browser, FakeLink]:
    b = Browser(1)
    link = FakeLink("T1")

    async def fake_link(target_id):
        return link

    monkeypatch.setattr(b, "link", fake_link)
    monkeypatch.setattr(browser_mod, "IDLE_CLOSE_SECONDS", 0)
    return b, link


async def test_agent_vertical_uses_the_phones_last_size(monkeypatch):
    b, link = make(monkeypatch)
    await b.set_view("T1", "vertical")
    assert b.views["T1"] == DEFAULT_PHONE_VIEW
    await b.set_view("T1", "vertical", 390, 844, 3)
    await b.set_view("T1", "horizontal")
    assert "T1" not in b.views and not link.emulated
    await b.set_view("T1", "vertical")  # an agent: no size given
    assert b.views["T1"] == {"width": 390, "height": 844, "scale": 3}
    assert link.calls[-1][1]["width"] == 390 and link.emulated


async def test_vertical_tab_keeps_its_connection_when_nobody_watches(monkeypatch):
    b, link = make(monkeypatch)
    await b.set_view("T1", "vertical", 400, 800, 2)
    await b._close_when_idle(link)
    assert not link.closed  # the override lives on this connection
    await b.set_view("T1", "horizontal")
    await b._close_when_idle(link)
    assert link.closed
    await asyncio.sleep(0)


async def test_snapshot_of_a_watched_tab_is_its_live_frame(monkeypatch):
    """A scaled screenshot while the tab streams shows up in the stream as the page shrunk into a corner."""
    import base64

    from krewd_server.browser import Frame

    b, link = make(monkeypatch)
    link.capture_lock = asyncio.Lock()
    link.idle_task = None
    link.casting = {"maxWidth": 1080}
    link.watching = [object()]
    link.frame = Frame(b"live-frame", 1920, 1000, 7)
    assert await b.snapshot("T1", 360) == b"live-frame"
    assert not any(m == "Page.captureScreenshot" for m, _ in link.calls)

    # Nobody watching: a small scaled screenshot, as before.
    link.casting = None
    link.watching = []
    link.frame = None

    async def call(method, params=None, timeout=None):
        link.calls.append((method, params or {}))
        if method == "Page.getLayoutMetrics":
            return {"cssVisualViewport": {"clientWidth": 1920, "clientHeight": 1000}}
        if method == "Page.captureScreenshot":
            return {"data": base64.b64encode(b"small").decode()}
        return {}

    link.call = call
    assert await b.snapshot("T1", 360) == b"small"
    shot = [p for m, p in link.calls if m == "Page.captureScreenshot"][-1]
    assert shot["clip"]["scale"] == 360 / 1920
    await asyncio.sleep(0)
