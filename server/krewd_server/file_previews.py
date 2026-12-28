"""What the apps show of a handed-back file before it is opened (docs/api.md, Previews): a small picture of it, a few
facts, and a video or sound that plays in place.

Pictures come from the file itself (Pillow), a frame of a video (ffmpeg), a PDF's first page (pdftoppm) or a page drawn
once by a browser without a window: a throwaway profile, a copy of the page whose policy allows no script and nothing
from outside, and no way out to the network. Every tool is optional: without it, or when it fails or takes too long,
the apps show the kind's icon. Nothing is written to disk; what was made is kept in memory, up to a limit.
"""

from __future__ import annotations

import array
import asyncio
import base64
import html
import io
import json
import logging
import mimetypes
import os
import re
import secrets
import shutil
import signal
import tempfile
import time
import zipfile
from collections import OrderedDict
from contextlib import asynccontextmanager, suppress
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import websockets
from PIL import Image, ImageOps

log = logging.getLogger("krewd.files")

THUMB_MIN, THUMB_MAX = 64, 1280
THUMB_SOURCE_MAX = 64 << 20
THUMB_CACHE_BYTES = 24 << 20
DRAWN_WIDTH = 960  # a video's frame, a PDF's page and a web page are made once, this wide, for every size asked for
PAGE_WIDTH, PAGE_HEIGHT = 1024, 1280
PAGE_MAX = 16 << 20
TOOL_SECONDS, BROWSER_SECONDS, PAGE_LOAD_SECONDS = 12.0, 20.0, 6.0
TOOL_OUTPUT_MAX = 32 << 20
FACTS_KEPT = 500
PEEK_BYTES, PEEK_CHARS = 8192, 1400
BARS = 56
BARS_SECONDS_MAX = 30 * 60  # a longer sound is not read through for its wave

VIDEO, SOUND, PDF, PAGE, APP = (
    {".mp4", ".mov", ".mkv", ".webm", ".avi", ".m4v"}, {".mp3", ".wav", ".ogg", ".m4a", ".flac", ".aac", ".opus"},
    {".pdf"}, {".html", ".htm", ".xhtml"}, {".apk"},
)
TEXT = re.compile(
    r"\.(md|markdown|txt|csv|tsv|log|srt|vtt|json|ya?ml|toml|ini|xml|patch|diff|py|ts|tsx|js|jsx|kt|kts|java|sh|sql|css|c|h|cpp|go|rs)$",
    re.I)
# Nothing but what the page itself carries: no scripts, no other files, no network. In front of the page's own words.
PAGE_POLICY = (b"<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; "
               b"style-src 'unsafe-inline' data:; img-src data:; font-src data:\">")


@asynccontextmanager
async def _helper(home: str, command: list[str], stdout: int):
    """A helper program: it gets none of the server's environment, and its whole group ends with this."""
    proc = await asyncio.create_subprocess_exec(
        *command, stdin=asyncio.subprocess.DEVNULL, stdout=stdout, stderr=asyncio.subprocess.DEVNULL,
        start_new_session=True, cwd=home, env={"PATH": os.environ.get("PATH", os.defpath), "HOME": home, "LANG": "C.UTF-8"})
    try:
        yield proc
    finally:
        with suppress(ProcessLookupError, PermissionError):
            os.killpg(proc.pid, signal.SIGKILL)
        await proc.wait()


async def _run(*command: str, seconds: float = TOOL_SECONDS, keep: int = TOOL_OUTPUT_MAX) -> bytes | None:
    """A helper program's output; None when it is missing, fails, says too much or takes too long."""
    exe = shutil.which(command[0])
    if exe is None:
        return None
    out, code = bytearray(), None
    with tempfile.TemporaryDirectory(prefix="krewd-preview-", ignore_cleanup_errors=True) as home:
        try:
            async with _helper(home, [exe, *command[1:]], asyncio.subprocess.PIPE) as proc, asyncio.timeout(seconds):
                while chunk := await proc.stdout.read(1 << 16):
                    out += chunk
                    if len(out) > keep:
                        raise ValueError("too much output")
                code = await proc.wait()
        except (TimeoutError, ValueError) as exc:
            log.warning("%s: no preview (%s)", command[0], exc or f"took over {seconds:.0f} s")
            return None
    if code != 0:
        log.info("%s: no preview (exit %s)", command[0], code)
        return None
    return bytes(out)


def _ffmpeg_input(path: Path) -> list[str]:
    # A playlist in a video's clothes may not make it fetch anything.
    return ["-protocol_whitelist", "file", "-i", f"file:{path}"]


async def _frame(path: Path) -> bytes | None:
    """A frame a little way in: the first one is often black."""
    seconds = (await _media(path)).get("seconds", 0)
    return await _run("ffmpeg", "-v", "error", "-nostdin", "-ss", f"{min(seconds * 0.1, 10):.2f}", *_ffmpeg_input(path), "-frames:v", "1",
                      "-an", "-vf", f"scale='min({DRAWN_WIDTH},iw)':-2", "-f", "image2pipe", "-c:v", "mjpeg", "-q:v", "3", "-")


async def _first_page(path: Path) -> bytes | None:
    return await _run("pdftoppm", "-f", "1", "-l", "1", "-singlefile", "-scale-to-x", str(DRAWN_WIDTH), "-scale-to-y", "-1", "-jpeg", str(path))


def browser_command() -> str | None:
    return next((x for x in ("brave-browser", "google-chrome", "chromium", "chromium-browser") if shutil.which(x)), None)


async def _page(path: Path) -> bytes | None:
    browser = browser_command()
    if browser is None or path.stat().st_size > PAGE_MAX:
        return None
    with tempfile.TemporaryDirectory(prefix="krewd-page-", ignore_cleanup_errors=True) as folder:
        page, port = Path(folder, "page.html"), Path(folder, "profile", "DevToolsActivePort")
        await asyncio.to_thread(lambda: page.write_bytes(PAGE_POLICY + path.read_bytes()))
        command = [
            shutil.which(browser), "--headless=new", "--remote-debugging-port=0", f"--user-data-dir={folder}/profile", "--no-first-run",
            "--no-default-browser-check", f"--window-size={PAGE_WIDTH},{PAGE_HEIGHT}", "--hide-scrollbars", "--mute-audio", "--disable-extensions", "--disable-background-networking",
            "--disable-component-update", "--disable-sync", "--password-store=basic", "--proxy-server=http://127.0.0.1:9",
            "--proxy-bypass-list=<-loopback>", "--force-webrtc-ip-handling-policy=disable_non_proxied_udp", "about:blank"]
        try:
            async with _helper(folder, command, asyncio.subprocess.DEVNULL), asyncio.timeout(BROWSER_SECONDS):
                while not port.is_file() or "\n" not in port.read_text():
                    await asyncio.sleep(0.05)
                number, address = port.read_text().split("\n")[:2]
                async with websockets.connect(f"ws://127.0.0.1:{number}{address}", max_size=None) as ws:
                    return await _draw(ws, page.as_uri())
        except (TimeoutError, OSError, ValueError, KeyError, websockets.WebSocketException) as exc:
            log.warning("no picture of the page %s: %s", path.name, exc or "it took too long")
            return None


async def _draw(ws: Any, url: str) -> bytes:
    """The top of the page at [url], as a picture, from a browser just started."""
    calls, loaded = 0, False

    async def call(method: str, session: str | None = None, **params: Any) -> dict[str, Any]:
        nonlocal calls
        calls += 1
        await ws.send(json.dumps({"id": calls, "method": method, "params": params, **({"sessionId": session} if session else {})}))
        while (got := await heard()).get("id") != calls:
            pass
        if "error" in got:
            raise ValueError(f"{method}: {got['error'].get('message')}")
        return got["result"]

    async def heard() -> dict[str, Any]:
        nonlocal loaded
        got = json.loads(await ws.recv())
        loaded = loaded or got.get("method") == "Page.loadEventFired"
        return got

    tabs = (await call("Target.getTargets"))["targetInfos"]
    tab = next((t["targetId"] for t in tabs if t["type"] == "page"), "")
    session = (await call("Target.attachToTarget", targetId=tab, flatten=True))["sessionId"]
    await call("Emulation.setScriptExecutionDisabled", session, value=True)
    await call("Emulation.setDeviceMetricsOverride", session, width=PAGE_WIDTH, height=PAGE_HEIGHT, deviceScaleFactor=1, mobile=False)
    await call("Page.enable", session)
    await call("Page.navigate", session, url=url)
    with suppress(TimeoutError):  # then as far as it came
        async with asyncio.timeout(PAGE_LOAD_SECONDS):
            while not loaded:
                await heard()
    shot = await call("Page.captureScreenshot", session, format="jpeg", quality=88)
    return base64.b64decode(shot["data"])


DRAWN = [(VIDEO, _frame), (PDF, _first_page), (PAGE, _page)]


def drawer(path: Path):
    """How a file that is no picture gets one; None: it has none."""
    return next((make for kinds, make in DRAWN if path.suffix.lower() in kinds), None)


class Thumbs:
    """Small WebP pictures of files, so a screen of large ones does not go to the phone whole. In memory only."""

    def __init__(self) -> None:
        self.kept: OrderedDict[tuple[str, int, int], bytes | None] = OrderedDict()
        self.bytes = 0
        self.busy = asyncio.Semaphore(2)
        self.drawing = asyncio.Semaphore(1)  # a browser or a decoder takes a whole core

    async def get(self, path: Path, width: int) -> bytes | None:
        """At most [width] wide; None when there is no picture of it. That it failed is kept too: it would again."""
        try:
            st = path.stat()
        except OSError:
            return None
        draw = drawer(path)
        width = DRAWN_WIDTH if draw else max(THUMB_MIN, min(THUMB_MAX, width))
        key = (str(path), st.st_mtime_ns, width)
        async with self.drawing if draw else self.busy:
            if key in self.kept:
                self.kept.move_to_end(key)
                return self.kept[key]
            made = None
            try:
                source = await draw(path) if draw else path
                if source is not None and (draw or st.st_size <= THUMB_SOURCE_MAX):
                    made = await asyncio.to_thread(self._make, source, width, path.name)
            except OSError as exc:
                log.info("no small picture of %s: %s", path.name, exc)
            self.kept[key] = made
            self.bytes += len(made or b"") + 200
            while self.bytes > THUMB_CACHE_BYTES:
                self.bytes -= len(self.kept.popitem(last=False)[1] or b"") + 200
            return made

    @staticmethod
    def _make(source: Path | bytes, width: int, name: str) -> bytes | None:
        try:
            with Image.open(io.BytesIO(source) if isinstance(source, bytes) else source) as im:
                im.draft("RGB", (width * 2, width * 2))
                im = ImageOps.exif_transpose(im)
                im = im.convert("RGBA" if "A" in im.getbands() or "transparency" in im.info else "RGB")
                im.thumbnail((width, width * 4), Image.Resampling.LANCZOS)
                out = io.BytesIO()
                im.save(out, "WEBP", quality=80, method=2)
                return out.getvalue()
        except (OSError, ValueError, SyntaxError, Image.DecompressionBombError) as exc:
            log.info("no small picture of %s: %s", name, exc)
            return None


# facts


async def _media(path: Path) -> dict[str, Any]:
    """A video's or sound's length and, of a video, the shape it is shown in."""
    raw = await _run("ffprobe", "-v", "error", "-protocol_whitelist", "file", "-of", "json", "-show_format", "-show_streams", f"file:{path}")
    out: dict[str, Any] = {}
    try:
        got = json.loads(raw or b"{}")
        if (seconds := float(got.get("format", {}).get("duration", 0))) > 0:
            out["seconds"] = round(seconds, 1)
        for s in got.get("streams", []):
            if s.get("codec_type") == "video" and s.get("width") and not s.get("disposition", {}).get("attached_pic"):
                turned = any(abs(int(d.get("rotation", 0))) % 180 == 90 for d in s.get("side_data_list", []))
                w, h = int(s["width"]), int(s["height"])
                out["width"], out["height"] = (h, w) if turned else (w, h)
                break
    except (ValueError, TypeError) as exc:
        log.info("no length of %s: %s", path.name, exc)
    return out


async def _sound(path: Path) -> dict[str, Any]:
    out = {k: v for k, v in (await _media(path)).items() if k == "seconds"}
    if 0 < out.get("seconds", 0) <= BARS_SECONDS_MAX:
        raw = await _run("ffmpeg", "-v", "error", "-nostdin", *_ffmpeg_input(path), "-vn", "-ac", "1", "-ar", "2000", "-f", "s16le", "-")
        if raw:
            out["bars"] = await asyncio.to_thread(bars, raw)
    return out


def bars(raw: bytes) -> list[int]:
    """A sound's wave as heights from 0 to 100, the loudest at 100."""
    wave = array.array("h", raw[: len(raw) // 2 * 2])
    step = max(1, len(wave) // BARS)
    tops = [max(map(abs, wave[i : i + step])) for i in range(0, min(len(wave), step * BARS), step)]
    top = max(tops, default=0)
    return [round(100 * t / top) for t in tops] if top else [0] * len(tops)


async def _pdf(path: Path) -> dict[str, Any]:
    raw = (await _run("pdfinfo", str(path)) or b"").decode(errors="replace")
    out: dict[str, Any] = {}
    if m := re.search(r"^Pages:\s+(\d+)", raw, re.M):
        out["pages"] = int(m[1])
    if m := re.search(r"^Page size:\s+([\d.]+) x ([\d.]+)", raw, re.M):
        w, h = round(float(m[1])), round(float(m[2]))
        turned = (r := re.search(r"^Page rot:\s+(\d+)", raw, re.M)) and int(r[1]) % 180 == 90
        out["width"], out["height"] = (h, w) if turned else (w, h)
    return out


def _aapt() -> str | None:
    if found := shutil.which("aapt2"):
        return found
    sdk = Path(os.environ.get("ANDROID_HOME") or Path.home() / "Android/Sdk")
    tools = sorted((sdk / "build-tools").glob("*/aapt2"), key=lambda p: [int(x) for x in re.findall(r"\d+", p.parent.name)])
    return str(tools[-1]) if tools else None


async def _app(path: Path) -> dict[str, Any]:
    tool = _aapt()
    raw = (await _run(tool, "dump", "badging", str(path)) or b"").decode(errors="replace") if tool else ""
    out: dict[str, Any] = {}
    if m := re.search(r"^application-label:'(.*)'$", raw, re.M):
        out["label"] = m[1][:80]
    if m := re.search(r"^package: name='([^']*)'.*? versionName='([^']*)'", raw, re.M):
        out["package"], out["app_version"] = m[1][:200], m[2][:40]
    return out


def _text(path: Path) -> dict[str, Any]:
    with path.open("rb") as f:
        raw = f.read(PEEK_BYTES)
    if b"\0" in raw:
        return {}
    words = raw.decode("utf-8", errors="ignore").replace("\r\n", "\n").strip("\n")
    return {"peek": words[:PEEK_CHARS]} if words.strip() else {}


def _title(path: Path) -> dict[str, Any]:
    with path.open("rb") as f:
        m = re.search(rb"<title[^>]*>(.*?)</title>", f.read(1 << 18), re.I | re.S)
    if not m:
        return {}
    words = " ".join(html.unescape(m[1].decode("utf-8", errors="ignore")).split())
    return {"title": words[:120]} if words else {}


def _shape(path: Path) -> dict[str, Any]:
    with Image.open(path) as im:
        w, h = im.size
        if im.getexif().get(0x0112, 1) >= 5:
            w, h = h, w
    return {"width": w, "height": h}


def _inside(path: Path) -> dict[str, Any]:
    with zipfile.ZipFile(path) as z:
        return {"entries": sum(not i.is_dir() for i in z.infolist())}


class Facts:
    """What the apps write on a file's preview, by its kind; what cannot be read is left out."""

    def __init__(self) -> None:
        self.kept: OrderedDict[tuple[str, int], dict[str, Any]] = OrderedDict()
        self.busy = asyncio.Semaphore(3)

    async def get(self, path: Path, *, private: bool) -> dict[str, Any]:
        """[private]: its name says it holds a key or a password, so none of its words are shown unasked."""
        key = (str(path), path.stat().st_mtime_ns)
        async with self.busy:
            if key not in self.kept:
                self.kept[key] = await self._read(path)
                if len(self.kept) > FACTS_KEPT:
                    self.kept.popitem(last=False)
            self.kept.move_to_end(key)
            got = self.kept[key]
        return {k: v for k, v in got.items() if not (private and k == "peek")}

    @staticmethod
    async def _read(path: Path) -> dict[str, Any]:
        kind, mime = path.suffix.lower(), mimetypes.guess_type(path.name)[0] or ""
        try:
            for kinds, read in ((VIDEO, _media), (SOUND, _sound), (PDF, _pdf), (APP, _app)):
                if kind in kinds:
                    return await read(path)
            read = (_title if kind in PAGE else _inside if kind == ".zip" else _text if TEXT.search(path.name)
                    else _shape if mime.startswith("image/") and mime != "image/svg+xml" else None)
            return await asyncio.to_thread(read, path) if read else {}
        except (OSError, ValueError, SyntaxError, zipfile.BadZipFile, Image.DecompressionBombError) as exc:
            log.info("no facts about %s: %s", path.name, exc)
            return {}


# playing in place


PLAY_SECONDS = 12 * 3600
PLAYS_MAX = 200
PLAY_COOKIE = "krewd_play"


def playable(mime: str) -> bool:
    return mime.startswith(("video/", "audio/"))


@dataclass
class Play:
    path: Path
    key: str
    until: float


class Plays:
    """A browser's own player cannot send the bearer token, and a token must not be in an address (it would be in logs).
    So the web app asks for a file to play: its address has only a random name, and the key to it goes to the browser in a
    cookie no script can read, which is sent to that address alone. For one file, in memory only."""

    def __init__(self, clock=time.monotonic) -> None:
        self._open: OrderedDict[str, Play] = OrderedDict()
        self._clock = clock

    def start(self, path: Path) -> tuple[str, str]:
        name, key = secrets.token_urlsafe(12), secrets.token_urlsafe(32)
        self._open[name] = Play(path, key, self._clock() + PLAY_SECONDS)
        while len(self._open) > PLAYS_MAX:
            self._open.popitem(last=False)
        return name, key

    def get(self, name: str, key: str) -> Path | None:
        play = self._open.get(name)
        if play is None or play.until <= self._clock() or not secrets.compare_digest(play.key.encode(), key.encode()):
            return None
        return play.path
