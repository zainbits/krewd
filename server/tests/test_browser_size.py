"""A tab keeps its layout in a real headless Brave or Chromium (skipped when there is none): the desktop size, or the
phone's in the vertical view, through reloads and navigations while stills are taken and someone watches it live."""

from __future__ import annotations

import asyncio
import contextlib
import json
import time

import pytest
import websockets

from krewd_server.browser import Browser, Frame, Viewer

PAGE = b"""<!doctype html><meta name=viewport content="width=device-width"><title>page</title>
<body style="margin:0;height:3000px;background:#246"><h1>Page</h1>"""


@pytest.fixture
async def site():
    """One page under two hosts (127.0.0.1 and localhost: two sites, so two renderers)."""

    async def serve(reader, writer):
        with contextlib.suppress(ConnectionError, asyncio.IncompleteReadError):
            await reader.readuntil(b"\r\n\r\n")
            writer.write(b"HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nConnection: close\r\n"
                         b"Content-Length: %d\r\n\r\n" % len(PAGE) + PAGE)
            await writer.drain()
        writer.close()

    server = await asyncio.start_server(serve, "127.0.0.1", 0)
    port = server.sockets[0].getsockname()[1]
    yield [f"http://127.0.0.1:{port}/", f"http://localhost:{port}/"]
    server.close()


class Agent:
    """An agent's own DevTools connection to the tab (browser-harness), which sees what the page sees."""

    def __init__(self, ws):
        self.ws = ws
        self.n = 0

    async def __call__(self, method: str, **params):
        self.n += 1
        await self.ws.send(json.dumps({"id": self.n, "method": method, "params": params}))
        while True:
            message = json.loads(await asyncio.wait_for(self.ws.recv(), 10))
            if message.get("id") == self.n:
                return message.get("result", {})

    async def size(self) -> tuple[int, int]:
        r = await self("Runtime.evaluate", expression="[innerWidth, innerHeight]", returnByValue=True)
        return tuple(r["result"]["value"])

    async def busy(self, ms: int) -> None:
        """The page's main thread does nothing else for a while, so it cannot paint a screenshot."""
        await self("Runtime.evaluate", expression=f"setTimeout(() => {{ const e = Date.now() + {ms}; while (Date.now() < e); }})")
        await asyncio.sleep(0.05)


@contextlib.asynccontextmanager
async def agent_on(browser: Browser, tab: str):
    async with websockets.connect(f"ws://127.0.0.1:{browser.port}/devtools/page/{tab}", max_size=None) as ws:
        yield Agent(ws)


@contextlib.asynccontextmanager
async def watched(browser: Browser, tab: str, width: int = 1080, height: int = 1920):
    """The tab open on the phone; yields the viewer and the list its frames land in."""
    viewer = Viewer("standard", width, height, sharp=True, acks=True)
    frames: list[Frame] = []

    async def watch():
        stream = browser.stream(tab, viewer)
        try:
            async for frame in stream:
                if frame.jpeg:
                    frames.append(frame)
                    viewer.acked(frame.number, time.monotonic())
        finally:
            await stream.aclose()

    task = asyncio.create_task(watch())
    try:
        yield viewer, frames
    finally:
        task.cancel()
        await asyncio.gather(task, return_exceptions=True)


async def stills_into_navigations(browser: Browser, agent: Agent, tab: str, site: list[str]) -> None:
    """Stills asked for while the page navigates: Brave never answers some of them."""
    for n, delay in enumerate((0, 0.004, 0.008, 0, 0.004, 0.008)):
        await (agent("Page.reload") if n < 3 else agent("Page.navigate", url=site[n % 2]))
        await asyncio.sleep(delay)
        with contextlib.suppress(Exception):
            await asyncio.wait_for(browser.snapshot(tab), 0.3)


async def everywhere(agent: Agent, site: list[str]) -> list[tuple[int, int]]:
    """The page's size after a reload, a navigation within the site and one to another site."""
    sizes = [await agent.size()]
    for url in (None, site[0] + "?a", site[0] + "?b", site[1]):
        await (agent("Page.navigate", url=url) if url else agent("Page.reload"))
        await asyncio.sleep(0.4)
        sizes.append(await agent.size())
    return sizes


async def test_a_watched_tab_keeps_the_desktop_size(browser, site):
    tab = (await browser.new_tab(site[0]))["id"]
    await asyncio.sleep(0.5)
    async with agent_on(browser, tab) as agent:
        desktop = await agent.size()
        assert desktop[0] > 500
        # A still the page is too busy for, and its connection closed meanwhile (idle, or Krewd restarted).
        link = await browser.link(tab)
        call, asked = link.call, asyncio.Event()

        async def busy_page(method, params=None, timeout=10):
            if method == "Page.captureScreenshot":
                await agent.busy(500)
                asked.set()
            return await call(method, params, timeout)

        link.call = busy_page
        still = asyncio.create_task(browser.snapshot(tab))
        await asyncio.wait_for(asked.wait(), 5)
        await asyncio.sleep(0.1)
        await link.ws.close()
        await asyncio.gather(still, return_exceptions=True)
        await asyncio.sleep(0.6)
        assert await agent.size() == desktop
        await stills_into_navigations(browser, agent, tab, site)

        for _ in range(2):  # the phone opens the Browser view, closes it and opens it again
            async with watched(browser, tab) as (viewer, frames):
                assert set(await everywhere(agent, site)) == {desktop}
                viewer.resize(360, 190)
                await browser.retune(tab)
                assert set(await everywhere(agent, site)) == {desktop}
                assert {(round(f.width), round(f.height)) for f in frames} == {desktop}
            assert await agent.size() == desktop


async def test_the_vertical_view_survives_navigation_and_goes_back_to_the_desktop_size(browser, site):
    tab = (await browser.new_tab(site[0]))["id"]
    await asyncio.sleep(0.5)
    async with agent_on(browser, tab) as agent:
        desktop = await agent.size()
        async with watched(browser, tab) as (_, frames):
            await browser.set_view(tab, "vertical", 400, 800, 2)
            assert set(await everywhere(agent, site)) == {(400, 800)}
            assert frames[-1].emulated and (round(frames[-1].width), round(frames[-1].height)) == (400, 800)
            await browser.set_view(tab, "horizontal")
            await asyncio.sleep(0.3)
            assert set(await everywhere(agent, site)) == {desktop}
            assert not frames[-1].emulated and (round(frames[-1].width), round(frames[-1].height)) == desktop
