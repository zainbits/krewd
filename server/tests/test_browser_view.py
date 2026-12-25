"""The vertical view: the phone's last size for an agent's "vertical", and it outlives an idle connection. Stills and
screenshots leave a tab's layout as it was (test_browser_size.py checks the same in a real browser)."""

from __future__ import annotations

import asyncio
import base64
import io
import json

import pytest
from PIL import Image

from krewd_server import browser as browser_mod
from krewd_server.browser import DEFAULT_PHONE_VIEW, Browser, Frame, TabLink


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
        self.capture_lock = asyncio.Lock()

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


def picture(kind: str) -> bytes:
    out = io.BytesIO()
    Image.new("RGB", (1920, 1000), "navy").save(out, kind)
    return out.getvalue()


def shape(jpeg: bytes) -> tuple[str, tuple[int, int]]:
    with Image.open(io.BytesIO(jpeg)) as image:
        return image.format, image.size


class FakeBrave:
    """The DevTools end of a TabLink: answers every call but the screenshots, which wait for `finish`."""

    def __init__(self):
        self.calls: list[tuple[str, dict]] = []
        self.shots: list[int] = []
        self.link: TabLink | None = None
        self.between_pages = 0  # refuses this many calls, as Brave does while one page replaces another

    async def send(self, raw):
        message = json.loads(raw)
        self.calls.append((message["method"], message.get("params") or {}))
        if self.between_pages:
            self.between_pages -= 1
            self.link.pending[message["id"]].set_result(
                {"id": message["id"], "error": {"code": -32000, "message": "Not attached to an active page"}})
        elif message["method"] == "Page.captureScreenshot":
            self.shots.append(message["id"])
        else:
            self.link.pending[message["id"]].set_result({"id": message["id"], "result": {}})

    def finish(self, shot: bytes = b"picture"):
        self.link.pending[self.shots.pop(0)].set_result({"result": {"data": base64.b64encode(shot).decode()}})

    def layouts(self) -> list[str]:
        return [m.split(".")[1] for m, _ in self.calls if "DeviceMetricsOverride" in m]

    async def close(self):
        pass


def linked(monkeypatch) -> tuple[Browser, TabLink, FakeBrave]:
    b, brave = Browser(1), FakeBrave()
    link = brave.link = TabLink("T1", brave)
    link.reset_view = lambda: b._emulate(link, force=True)

    async def the_link(target_id):
        return link

    monkeypatch.setattr(b, "link", the_link)
    return b, link, brave


async def until(true, seconds: float = 2):
    async with asyncio.timeout(seconds):
        while not true():
            await asyncio.sleep(0.005)


async def test_a_still_never_resizes_the_page(monkeypatch):
    """No `clip`: Brave makes a clipped or scaled screenshot by resizing the page, and a navigation then leaves it so.
    Krewd shrinks the full-size picture itself."""
    b, link, brave = linked(monkeypatch)
    still = asyncio.create_task(b.snapshot("T1"))
    await until(lambda: brave.shots)
    assert set(brave.calls[-1][1]) == {"format", "quality", "optimizeForSpeed"}
    brave.finish(picture("JPEG"))
    assert shape(await still) == ("JPEG", (360, 188))
    assert not brave.layouts()
    link.idle_task.cancel()


async def test_snapshot_of_a_watched_tab_is_its_live_frame(monkeypatch):
    b, link, brave = linked(monkeypatch)
    link.casting = {"maxWidth": 1080}
    link.watching = [object()]
    link.frame = Frame(picture("WEBP"), 1920, 1000, 7, mime="image/webp")
    assert shape(await b.snapshot("T1", 640)) == ("JPEG", (640, 333))
    assert not brave.calls


async def test_a_layout_change_waits_for_a_screenshot_under_way(monkeypatch):
    """In the phone layout Brave puts the layout from before the screenshot back once it is done: a change made
    meanwhile would be undone. Also when whoever asked for the screenshot has stopped waiting (a new frame came)."""
    b, link, brave = linked(monkeypatch)
    await b.set_view("T1", "vertical", 400, 800, 2)
    shot = asyncio.create_task(link.screenshot("jpeg", 80))
    await until(lambda: brave.shots)
    shot.cancel()
    change = asyncio.create_task(b.set_view("T1", "horizontal"))
    await asyncio.sleep(0.05)
    assert brave.layouts() == ["setDeviceMetricsOverride"] and not change.done()
    brave.finish()
    await change
    assert brave.layouts() == ["setDeviceMetricsOverride", "clearDeviceMetricsOverride"] and not link.emulated


async def test_the_phone_layout_is_set_again_when_a_screenshot_gets_no_answer(monkeypatch):
    monkeypatch.setattr(browser_mod, "SHOT_SECONDS_EMULATED", 0.05)
    b, link, brave = linked(monkeypatch)
    await b.set_view("T1", "vertical", 400, 800, 2)
    with pytest.raises(TimeoutError):
        await link.screenshot("jpeg", 80)
    assert brave.layouts() == ["setDeviceMetricsOverride"] * 2
    # Answered after all, when the tab is back in the desktop layout: Brave has just set the phone layout again.
    await b.set_view("T1", "horizontal")
    brave.finish()
    await until(lambda: brave.layouts()[-2:] == ["clearDeviceMetricsOverride"] * 2)


async def test_a_lost_screenshot_of_the_desktop_layout_holds_nothing_up(monkeypatch):
    """A navigation swallowed it and its caller went on with the new page: the next one does not wait for it."""
    b, link, brave = linked(monkeypatch)
    lost = asyncio.create_task(link.screenshot("jpeg", 80))
    await until(lambda: brave.shots)
    lost.cancel()
    brave.shots.clear()
    after = asyncio.create_task(link.screenshot("jpeg", 80))
    await until(lambda: brave.shots, 0.5)
    brave.finish()
    assert await after == b"picture" and not link.capture_lock.locked() and not brave.layouts()


async def test_a_call_refused_between_two_pages_is_asked_again(monkeypatch):
    b, link, brave = linked(monkeypatch)
    link.watching, link.casting = [object()], {"maxWidth": 400}
    brave.between_pages = 2
    await link._refresh()  # a failure here would close the connection, and the phone layout would end with it
    assert link.casting == {"maxWidth": 400}
    assert [m for m, _ in brave.calls] == ["Page.stopScreencast"] * 3 + ["Page.startScreencast"]
