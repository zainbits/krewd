"""The tab stream's core: a viewer's size and link, the shared screencast, repeated frames, the full-size frame of
a still page, paced acks, merged input and a new tab whose answer is lost. No browser and no database."""

from __future__ import annotations

import asyncio
import base64
import json

import pytest

from krewd_server import browser as browser_mod
from krewd_server.browser import (KEEPALIVE, Browser, BrowserUnavailable, Frame, TabLink, Viewer, cast_params,
                                  merge_inputs)


def test_a_viewer_gets_a_picture_no_larger_than_its_own():
    assert Viewer().cast() == (1920, 1920, 50)  # no size given: full size, as before
    assert Viewer("high").cast() == (1920, 1920, 85)
    phone = Viewer("standard", 1080, 2000)
    assert phone.cast() == (1080, 1920, 50)
    assert Viewer("standard", 50, 99999).cast() == (160, 1920, 50)
    assert not phone.resize(1080, 2000) and phone.resize(1081, 2000)
    assert phone.cast()[0] == 1088  # multiples of 8: a pixel more does not restart the screencast every time


def test_a_slow_link_gets_a_smaller_picture():
    v = Viewer("high", 1080, 1920)
    v.level = 2
    assert v.cast() == (544, 960, 35)
    v.level = 3
    assert v.cast() == (408, 720, 30)


def test_the_screencast_serves_its_most_demanding_viewer():
    pip, screen = Viewer("standard", 400, 300), Viewer("high", 1080, 1900)
    assert cast_params([pip]) == {"format": "jpeg", "quality": 50, "maxWidth": 400, "maxHeight": 304, "everyNthFrame": 1}
    both = cast_params([pip, screen])
    assert (both["maxWidth"], both["maxHeight"], both["quality"]) == (1080, 1904, 85)


def frame(n: int, size: int = 1000, sharp: bool = False) -> Frame:
    return Frame(b"x" * size, 1920, 1000, n, sharp=sharp)


def test_frames_go_out_only_while_the_link_has_room():
    v = Viewer(acks=True)
    assert v.can_send(0)
    v.sent(frame(1), 0.00)
    assert v.can_send(0.01)  # two on their way are always allowed
    v.sent(frame(2), 0.01)
    assert not v.can_send(0.02)  # no rate known yet: wait for an ack
    v.acked(1, 0.05)
    assert v.can_send(0.05) and v.delivered == 1000
    v.sent(frame(3), 0.05)
    # 1000 bytes in 0.05 s = 20 kB/s: 2 kB on their way take 0.1 s, inside the budget, so a third may go.
    assert v.rate(0.05) == pytest.approx(20_000) and v.can_send(0.06)
    v.sent(frame(4, 5000), 0.06)
    assert not v.can_send(0.06)  # 7 kB would take 0.35 s
    v.acked(4, 0.2)  # an ack confirms every earlier frame too
    assert not v.unacked and v.can_send(0.2)


def test_a_viewer_without_acks_is_never_held():
    v = Viewer()
    for n in range(1, 50):
        v.sent(frame(n), n / 30)
    assert v.can_send(2) and not v.unacked


async def test_frames_never_confirmed_are_written_off(monkeypatch):
    monkeypatch.setattr(Viewer, "ACK_SECONDS", 0.05)
    v = Viewer(acks=True)
    import time
    v.sent(frame(1), time.monotonic())
    v.sent(frame(2), time.monotonic())
    await asyncio.wait_for(v.gate(), 1)  # no ack ever comes: the stream goes on instead of freezing
    assert not v.unacked and v.blocked > 0


def test_tune_steps_down_on_a_slow_link_and_back_up_with_care():
    v = Viewer(acks=True)
    assert not v.tune(100.0)  # the first call only starts the clock

    def second(now: float, frames: int, blocked: float) -> bool:
        v.sent_frames, v.blocked = frames, blocked
        return v.tune(now)

    assert not second(101, 30, 0.0) and v.level == 0 and v.fps == 30
    assert second(102, 5, 0.8) and v.level == 1  # the link kept frames waiting and passed only 5 a second
    assert v.fps == 7.5  # Brave is asked for a little more than the link takes
    assert not second(103, 20, 0.3) and v.level == 1  # good enough: stay
    assert not second(104, 25, 0.0) and v.level == 1  # too soon to try the larger picture
    assert not second(110, 2, 0.0)  # a still page in between: nothing to decide from
    assert second(111, 25, 0.0) and v.level == 0 and v.fps == 30  # 8 s after the step down: try the larger one
    assert second(112, 6, 0.9) and v.level == 1  # too much: back, and wait twice as long before the next try
    assert v.hold == 16
    assert not second(113, 25, 0.0) and not second(127, 2, 0.0) and not second(127.9, 25, 0.0)
    assert second(129, 25, 0.0) and v.level == 0


def test_a_full_size_frame_on_its_way_does_not_count_against_the_link():
    v = Viewer(acks=True, sharp=True)
    v.sent(frame(1), 0)
    v.sent(frame(2, 300_000, sharp=True), 0.01)
    assert not v.can_send(0.02)


def test_a_full_size_frame_that_took_long_makes_the_next_one_the_smaller_kind():
    v = Viewer(acks=True, sharp=True)
    v.sent(frame(1, 300_000, sharp=True), 0)
    v.acked(1, 0.3)
    assert not v.slow  # 0.3 s for a full-size frame: fine
    v.sent(frame(2, 300_000, sharp=True), 1)
    v.acked(2, 2.2)
    assert v.slow  # 1.2 s: the next one is WebP, and waits for a longer stillness
    v.sent(frame(3, 120_000, sharp=True), 3)
    v.acked(3, 3.4)
    assert v.slow  # the smaller kind still takes a while: stay
    v.sent(frame(4, 120_000, sharp=True), 5)
    v.acked(4, 5.1)
    assert not v.slow  # the link is fast again


def test_queued_input_is_merged_in_order():
    move = lambda x, **k: {"type": "mouse", "action": "move", "x": x, "y": 0.5, **k}  # noqa: E731
    scroll = lambda dy: {"type": "scroll", "x": 0.5, "y": 0.5, "dx": 0, "dy": dy}  # noqa: E731
    click = {"type": "mouse", "action": "click", "x": 0.1, "y": 0.1}
    batch = [(None, move(0.1)), (None, move(0.2)), (None, move(0.3, held=True)), (None, scroll(0.1)),
             (None, scroll(0.25)), (7, click), (None, scroll(-0.1)), (None, {"type": "text", "text": "a"}),
             (None, {"type": "text", "text": "b"})]
    merged = merge_inputs(batch)
    assert [e.get("x") for _, e in merged[:2]] == [0.2, 0.3]  # a drag is not merged into the move before it
    assert merged[2][1]["dy"] == pytest.approx(0.35)
    assert merged[3] == (7, click)
    assert [e["type"] for _, e in merged[4:]] == ["scroll", "text", "text"]  # typed text is never merged


def test_a_wheel_under_a_moving_mouse_is_merged_too():
    batch = []
    for i in range(50):
        batch.append((None, {"type": "mouse", "action": "move", "x": i / 100, "y": 0.5}))
        batch.append((None, {"type": "scroll", "x": 0.5, "y": 0.5, "dx": 0, "dy": 0.01}))
    batch.append((3, {"type": "key", "key": "End"}))
    merged = merge_inputs(batch)
    assert len(merged) == 3 and merged[2][0] == 3
    assert merged[0][1]["x"] == 0.49 and merged[1][1]["dy"] == pytest.approx(0.5)


class FakeBrave:
    """The page end of a DevTools connection: answers every call, and paints frames when told to."""

    def __init__(self):
        self.calls: list[tuple[str, dict]] = []
        self.inbox: asyncio.Queue = asyncio.Queue()
        self.session = 0
        self.casts = 0

    async def send(self, raw: str) -> None:
        message = json.loads(raw)
        self.calls.append((message["method"], message["params"]))
        result: dict = {}
        if message["method"] == "Page.captureScreenshot":
            result = {"data": base64.b64encode(b"SHARP").decode()}
        elif message["method"] == "Page.startScreencast":
            self.casts += 1
        await self.inbox.put(json.dumps({"id": message["id"], "result": result}))

    def paint(self, jpeg: bytes) -> None:
        self.session += 1
        self.inbox.put_nowait(json.dumps({"method": "Page.screencastFrame", "params": {
            "data": base64.b64encode(jpeg).decode(), "sessionId": self.session,
            "metadata": {"deviceWidth": 1920, "deviceHeight": 1000, "scrollOffsetY": 40}}}))

    def __aiter__(self):
        return self

    async def __anext__(self) -> str:
        return await self.inbox.get()

    async def close(self) -> None:
        self.inbox.put_nowait(json.dumps({"method": "Inspector.detached"}))

    def count(self, method: str) -> int:
        return sum(1 for m, _ in self.calls if m == method)


def linked(monkeypatch, still: float = 0.05) -> tuple[Browser, TabLink, FakeBrave]:
    monkeypatch.setattr(browser_mod, "STILL_SECONDS", still)
    monkeypatch.setattr(browser_mod, "KEEPALIVE_SECONDS", 0.3)
    brave = FakeBrave()
    b = Browser(1)
    link = TabLink("T1", brave)
    link.reader = asyncio.create_task(link.read_loop())
    b.links["T1"] = link

    async def no_http(*a, **k):
        return None

    async def the_link(target_id):
        return link

    monkeypatch.setattr(b, "activate", no_http)
    monkeypatch.setattr(b, "link", the_link)
    return b, link, brave


async def take(frames, n: int = 1, timeout: float = 2.0) -> list[Frame]:
    return [await asyncio.wait_for(frames.__anext__(), timeout) for _ in range(n)]


async def test_stream_sizes_the_screencast_and_sends_a_sharp_frame_once_still(monkeypatch):
    b, link, brave = linked(monkeypatch)
    viewer = Viewer("standard", 1080, 2000, sharp=True, acks=True)
    frames = b.stream("T1", viewer)
    first = asyncio.create_task(take(frames))
    await asyncio.sleep(0.02)
    start = next(p for m, p in brave.calls if m == "Page.startScreencast")
    assert (start["maxWidth"], start["maxHeight"], start["quality"]) == (1080, 1920, 50)
    brave.paint(b"A")
    (a,) = await first
    assert a.jpeg == b"A" and not a.sharp and (a.width, a.scroll_y) == (1920, 40)
    viewer.acked(a.number, 0)
    (sharp,) = await take(frames)  # the page stayed still: its full-size picture follows
    assert sharp.jpeg == b"SHARP" and sharp.sharp and sharp.number > a.number and sharp.width == 1920
    shot = next(p for m, p in brave.calls if m == "Page.captureScreenshot")
    assert (shot["format"], shot["quality"]) == ("jpeg", 80) and "clip" not in shot and sharp.mime == "image/jpeg"
    viewer.acked(sharp.number, 0)
    brave.paint(b"A")  # Brave repeats the frame after a screenshot: not news, and the sharp frame stays
    (idle,) = await take(frames)
    assert idle is KEEPALIVE and link.frame.sharp and brave.count("Page.captureScreenshot") == 1
    brave.paint(b"B")
    (moved,) = await take(frames)
    assert moved.jpeg == b"B"
    await frames.aclose()
    assert not link.watching


async def test_a_viewer_that_wants_no_sharp_frames_gets_none(monkeypatch):
    b, link, brave = linked(monkeypatch)
    pip, screen = Viewer("standard", 400, 300), Viewer("standard", 1080, 2000, sharp=True)
    small, big = b.stream("T1", pip), b.stream("T1", screen)
    waiting = [asyncio.create_task(take(small)), asyncio.create_task(take(big))]
    await asyncio.sleep(0.02)
    assert brave.casts == 2 and link.casting["maxWidth"] == 1080  # restarted for the larger viewer
    brave.paint(b"A")
    assert [f[0].jpeg for f in await asyncio.gather(*waiting)] == [b"A", b"A"]
    assert (await take(big))[0].sharp
    (again,) = await take(small)  # the picture-in-picture: the last screencast frame again, as its keepalive
    assert again.jpeg == b"A" and not again.sharp
    await big.aclose()
    await asyncio.sleep(0.02)
    assert link.casting["maxWidth"] == 400  # and smaller again once only the small viewer is left
    await small.aclose()


async def test_a_blinking_caret_does_not_get_a_sharp_frame_every_blink(monkeypatch):
    b, link, brave = linked(monkeypatch, still=0.04)
    frames = b.stream("T1", Viewer("standard", 1080, 2000, sharp=True))

    async def shown(n: int = 1) -> list[bool]:
        return [f.sharp for f in await take(frames, n)]

    first = asyncio.create_task(shown(2))
    await asyncio.sleep(0.02)
    brave.paint(b"caret on")
    assert await first == [False, True]  # still: the full-size frame
    for blink in range(4):  # the caret blinks on; the page repaints a little, again and again
        brave.paint(b"caret %d" % blink)
        assert await shown() == [False]
        await asyncio.sleep(0.06)  # longer than the usual wait, shorter than the doubled one
    assert brave.count("Page.captureScreenshot") == 1 and link.sharp_wait >= 0.08
    # The owner scrolls: real input, so the next stillness gets its full-size frame at the usual pace.
    link.frame = link.cast
    await b.input("T1", {"type": "scroll", "x": 0.5, "y": 0.5, "dx": 0, "dy": 0.2})
    brave.paint(b"scrolled")
    assert await shown(2) == [False, True] and link.sharp_wait == 0
    await frames.aclose()


def jpeg(width: int, height: int, body: bytes = b"") -> bytes:
    """The start of a JPEG of that size (a quantization table, then the frame header), and a body to tell it apart."""
    frame = b"\xff\xc0\x00\x11\x08" + height.to_bytes(2, "big") + width.to_bytes(2, "big") + b"\x03" + bytes(9)
    return b"\xff\xd8\xff\xdb\x00\x04\x00\x00" + frame + body


def test_a_jpegs_size_is_read_from_its_header():
    from krewd_server.browser import jpeg_size

    assert jpeg_size(jpeg(1080, 574)) == (1080, 574)
    assert jpeg_size(jpeg(412, 915, b"rest")) == (412, 915)
    assert jpeg_size(b"not a jpeg") is None and jpeg_size(b"\xff\xd8\xff") is None


async def test_the_phone_layouts_odd_sized_frames_after_a_screenshot_are_not_news(monkeypatch):
    """In the phone layout Brave's regular frames are small; after a start or a screenshot it sends one larger one
    first. That one must not replace the full-size frame, or the view would flip between sharp and soft for ever."""
    b, link, brave = linked(monkeypatch)
    frames = b.stream("T1", Viewer("standard", 1080, 2300, sharp=True))
    first = asyncio.create_task(take(frames))
    await asyncio.sleep(0.02)
    brave.paint(jpeg(864, 1920, b"start"))  # the first frame after the start: the larger kind
    brave.paint(jpeg(412, 915, b"page"))  # the regular kind
    assert (await first)[0].jpeg.endswith(b"page")  # the newest of the two
    (sharp,) = await take(frames)
    assert sharp.sharp
    brave.paint(jpeg(864, 1920, b"again"))  # what Brave sends after the screenshot
    brave.paint(jpeg(412, 915, b"page"))  # and the regular frame: the page as before
    await asyncio.sleep(0.15)
    assert link.frame.sharp and brave.count("Page.captureScreenshot") == 1  # still the full-size frame, no loop
    brave.paint(jpeg(412, 915, b"page 2"))  # the page really changes
    (changed,) = await take(frames)
    assert changed.jpeg.endswith(b"page 2") and not changed.sharp
    await frames.aclose()


async def test_a_slow_link_gets_its_sharp_frame_as_webp(monkeypatch):
    monkeypatch.setattr(browser_mod, "STILL_SECONDS_SLOW", 0.05)
    b, link, brave = linked(monkeypatch)
    viewer = Viewer("standard", 1080, 2000, sharp=True)
    viewer.level = 2
    frames = b.stream("T1", viewer)
    first = asyncio.create_task(take(frames))
    await asyncio.sleep(0.02)
    assert brave.calls[-1][1]["maxWidth"] == 544
    brave.paint(b"A")
    await first
    (sharp,) = await take(frames)
    shot = next(p for m, p in brave.calls if m == "Page.captureScreenshot")
    assert (shot["format"], shot["quality"]) == ("webp", 45) and sharp.mime == "image/webp"
    await frames.aclose()


async def test_no_sharp_frame_when_the_moving_picture_is_as_good(monkeypatch):
    b, link, brave = linked(monkeypatch)
    frames = b.stream("T1", Viewer("high", 1920, 1920, sharp=True))
    first = asyncio.create_task(take(frames))
    await asyncio.sleep(0.02)
    brave.paint(b"A")
    await first
    await asyncio.sleep(0.15)
    assert brave.count("Page.captureScreenshot") == 0
    await frames.aclose()


async def test_acks_are_paced_and_a_skipped_change_is_asked_for_again(monkeypatch):
    b, link, brave = linked(monkeypatch)
    viewer = Viewer("standard", 1080, 2000)
    viewer.fps = 10.0  # its link takes 10 frames a second
    frames = b.stream("T1", viewer)
    first = asyncio.create_task(take(frames))
    await asyncio.sleep(0.02)
    for n in range(4):  # Brave paints faster than that
        brave.paint(b"F%d" % n)
    await first
    await asyncio.sleep(0.04)
    assert brave.count("Page.screencastFrameAck") == 1 and link.skipped  # the rest wait their turn
    await asyncio.sleep(0.45)
    assert brave.count("Page.screencastFrameAck") == 4
    # Still now, and Brave may have left out the last change: the screencast was restarted to get the page as it is.
    assert brave.casts == 2 and not link.skipped
    await frames.aclose()


async def test_clicks_and_keys_go_out_in_one_breath(monkeypatch):
    b, link, brave = linked(monkeypatch)
    link.frame = link.cast = Frame(b"A", 1000, 500, 1)
    await b.input("T1", {"type": "mouse", "action": "click", "x": 0.5, "y": 0.5, "clicks": 2})
    sent = [(m, p.get("type")) for m, p in brave.calls]
    assert sent == [("Input.dispatchMouseEvent", t) for t in
                    ("mouseMoved", "mousePressed", "mouseReleased", "mousePressed", "mouseReleased")] + [
                        ("Runtime.evaluate", None)]
    assert brave.calls[1][1]["x"] == 500 and brave.calls[3][1]["clickCount"] == 2
    brave.calls.clear()
    await b.input("T1", {"type": "key", "key": "Enter"})
    assert [p["type"] for _, p in brave.calls] == ["keyDown", "keyUp"]


async def test_a_new_tab_whose_answer_is_lost_is_still_found(monkeypatch):
    b = Browser(1)
    tabs = [{"id": "OLD", "type": "page", "url": "about:blank"}]

    def http(path, method="GET", timeout=3):
        if path == "/json/list":
            return list(tabs)
        tabs.append({"id": "NEW", "type": "page", "url": "https://example.com/", "title": "Example"})
        raise BrowserUnavailable("timed out")  # Brave opened the tab and answered too late

    monkeypatch.setattr(b, "_http", http)
    assert (await b.new_tab("https://example.com/"))["id"] == "NEW"

    def down(path, method="GET", timeout=3):
        raise BrowserUnavailable("not running")

    monkeypatch.setattr(b, "_http", down)
    with pytest.raises(BrowserUnavailable):
        await b.new_tab("https://example.com/")
