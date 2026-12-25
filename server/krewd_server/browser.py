"""The agents' Brave, for the owner: list its tabs, watch one live, and tap, scroll or type into it.

Uses the Chrome DevTools Protocol on the loopback port the agents' browser listens on. A tab is
streamed with `Page.startScreencast` (JPEG frames of the visible viewport). Input goes in with
`Input.dispatchMouseEvent`, `Input.dispatchKeyEvent` and `Input.insertText`.

The stream is sized to what each viewer shows (`Viewer`): while the page moves, frames are no larger than the
viewer's own picture; once it is still, a viewer that asked for it gets one full-size, sharper frame. A viewer
that confirms its frames (the tab's WebSocket) is sent only as many as its link carries, a slow link gets a
smaller picture, and Brave is asked for no more frames than the fastest viewer takes.

The "vertical" view sizes the page to the phone with `Emulation.setDeviceMetricsOverride`. That
override belongs to Krewd's DevTools connection, which Krewd keeps open while a tab is vertical (also
when nobody watches it), so the tab keeps the last view it was given: an agent that starts using it
gets that layout, and switches it itself (`krewd browser view`) when it needs the other one.

Typed text goes straight to the page. It is never logged, stored or shown to the agent as text, so
passwords and one-time codes can be entered from the phone without passing through the chat.
"""

from __future__ import annotations

import asyncio
import base64
import contextlib
import io
import itertools
import json
import logging
import math
import time
import urllib.parse
import urllib.request
from collections import deque
from collections.abc import AsyncIterator, Awaitable, Callable
from dataclasses import dataclass, field
from typing import Any

import websockets
from PIL import Image

log = logging.getLogger("krewd.browser")

# JPEG quality of the moving picture, and the most frames a second a viewer is sent. Brave sends every frame it
# paints (everyNthFrame 2 would drop the only frame a still page paints); the cap is applied per viewer, newest
# frame first, and Brave is paced to the fastest viewer (TabLink._schedule_ack).
SCREENCAST_QUALITY = {"standard": 50, "high": 85}
MAX_FPS = {"standard": 30, "high": 60}
FULL_SIZE = 1920  # the largest picture, and the one a viewer that names no size gets
MIN_SIZE = 160
# What a slow link gets, best first: (share of the viewer's own size, highest JPEG quality). Size comes first
# because it cuts bytes far more than quality does (1080 px wide at quality 50 to 30: 18% less; to 810 px: 42% less).
LEVELS = ((1.0, 100), (0.75, 40), (0.5, 35), (0.375, 30))
# The full-size frame of a still page (Page.captureScreenshot): its JPEG quality, and how long the page must
# have been still. A slow link gets WebP instead, about half the bytes for twice the time to make (a Wikipedia
# page: JPEG 80 is 243 KB in 170 ms, WebP 45 is 112 KB in 310 ms), and waits longer for it, so the big frame
# does not land between two scroll steps.
SHARP_QUALITY = {"standard": 80, "high": 92}
SHARP_SLOW = ("webp", 45)
STILL_SECONDS = 0.3
STILL_SECONDS_SLOW = 0.8
# A page that repaints a little now and then (a blinking caret, a clock) would get a full-size frame after every
# repaint, twice a second for a caret: megabits for nothing, and a picture that flickers between sharp and soft.
# So a full-size frame replaced within SHARP_SETTLED_SECONDS by such a repaint doubles the wait for the next one
# (up to SHARP_WAIT_MAX). The owner's own input, or real motion (BUSY_FRAMES frames within a second), ends that.
SHARP_SETTLED_SECONDS = 5.0
SHARP_WAIT_MAX = 8.0
BUSY_FRAMES = 6
# Brave is asked for a little more than the fastest viewer takes, so a frame is ready whenever that viewer is.
PACE_HEADROOM = 1.25
# Brave stops taking frames while this many wait for their ack (kMaxScreencastFramesInFlight is 2: the third is
# the last), and does not send the skipped ones later: the page as it is now is asked for again once it is still.
FRAMES_IN_FLIGHT = 2
# In the phone layout (an emulated device) Brave's screencast frames are the size of the page in CSS pixels, but
# the one frame it sends right after a start, and after a screenshot, comes from another path and is larger.
# After Krewd's own screenshot or restart that odd-sized frame is not news; the regular one that follows within
# this time is compared with the last regular one, which tells whether the page changed.
QUIET_SECONDS = 0.4
# A tab's still for a card: taken at full size, since Brave makes a smaller one only by resizing the page (see
# TabLink.screenshot), and shrunk here to a JPEG of this quality (360 px wide: about 10 KB).
SNAPSHOT_FORMAT = ("jpeg", 80)
SNAPSHOT_QUALITY = 60
# How long a screenshot may take. A navigation can swallow one: it never gets an answer, and in the phone layout
# the page then stays at the screenshot's scale until the layout is set again, so there the wait is short.
SHOT_SECONDS = 5.0
SHOT_SECONDS_EMULATED = 2.0
SHOT_LATE_SECONDS = 60.0  # a page too busy to paint can still answer this late
# While one page replaces another, Brave refuses calls about the page with this message, having done nothing: they
# are asked again for a moment. (Taken as a failure, it would end the connection, and the phone layout with it.)
BETWEEN_PAGES = "Not attached to an active page"
BETWEEN_PAGES_SECONDS = 2.0
NEW_TAB_SECONDS = 10
KEEPALIVE_SECONDS = 10  # resend the last frame so idle streams stay open and dead ones are noticed
IDLE_CLOSE_SECONDS = 30
# The vertical view before the phone has asked for one (a common phone screen in CSS pixels).
DEFAULT_PHONE_VIEW = {"width": 412, "height": 915, "scale": 2.625}
OWNER_GRACE_SECONDS = 4  # a tab the owner just used is not taken for an agent's
# The Krewd location extension (deploy/fixed-location). Its manifest carries a fixed public key, so its id is the
# same on every machine. Its set.html page reads or changes the location it answers pages with.
LOCATION_EXTENSION = "jkjeibbbekignlhegjpgjaiocpdpdgkb"
LOCATION_PAGE = f"chrome-extension://{LOCATION_EXTENSION}/set.html"
LOCATION_PAGE_SECONDS = 6
BUTTONS = {"left": 1, "right": 2, "middle": 4}
FOCUS_JS = """(() => {
  let e = document.activeElement;
  try { while (e && e.tagName === 'IFRAME' && e.contentDocument) e = e.contentDocument.activeElement; } catch (_) {}
  while (e && e.shadowRoot && e.shadowRoot.activeElement) e = e.shadowRoot.activeElement;
  if (!e) return {editable: false, password: false};
  const tag = (e.tagName || '').toLowerCase(), type = (e.type || '').toLowerCase();
  const plain = ['button','checkbox','radio','submit','reset','file','image','range','color','hidden'];
  const editable = e.isContentEditable || tag === 'textarea' || (tag === 'input' && !plain.includes(type));
  return {editable: !!editable, password: type === 'password'};
})()"""
KEYS = {
    # key: (code, windowsVirtualKeyCode, text)
    "Enter": ("Enter", 13, "\r"),
    "Backspace": ("Backspace", 8, None),
    "Tab": ("Tab", 9, None),
    "Escape": ("Escape", 27, None),
    "ArrowUp": ("ArrowUp", 38, None),
    "ArrowDown": ("ArrowDown", 40, None),
    "ArrowLeft": ("ArrowLeft", 37, None),
    "ArrowRight": ("ArrowRight", 39, None),
    "PageDown": ("PageDown", 34, None),
    "PageUp": ("PageUp", 33, None),
    "Delete": ("Delete", 46, None),
    "Home": ("Home", 36, None),
    "End": ("End", 35, None),
    "Space": ("Space", 32, " "),
}
MODIFIERS = {"alt": 1, "ctrl": 2, "meta": 4, "shift": 8}  # CDP modifier bits


def key_info(key: str) -> tuple[str, int, str | None]:
    """(code, windowsVirtualKeyCode, text) for a named key or a single letter or digit (for shortcuts)."""
    if key in KEYS:
        return KEYS[key]
    if len(key) == 1 and key.isascii() and key.isalnum():
        upper = key.upper()
        return (f"Key{upper}" if key.isalpha() else f"Digit{key}", ord(upper), key)
    raise ValueError(f"unknown key {key}")


# Finds the field for a secret: the agent's selector, or the visible field of that kind (a username field is the
# text or email field just before the password field). Returns the element, or null.
FIND_FIELD = r"""(kind, selector) => {
  const visible = (el) => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0 && getComputedStyle(el).visibility !== 'hidden' && !el.disabled && !el.readOnly; };
  if (selector) return document.querySelector(selector);
  const inputs = [...document.querySelectorAll('input')].filter(visible);
  const password = inputs.find(i => i.type === 'password');
  if (kind === 'password') return password || null;
  if (kind === 'otp') return inputs.find(i => i.autocomplete === 'one-time-code') || inputs.find(i => /otp|code|token|pin/i.test(i.name + ' ' + i.id + ' ' + (i.placeholder || ''))) || inputs.find(i => ['text', 'tel', 'number'].includes(i.type)) || null;
  const texty = inputs.filter(i => ['text', 'email', 'tel', ''].includes(i.type));
  const named = texty.find(i => /user|email|login|mobile|phone/i.test(i.autocomplete + ' ' + i.name + ' ' + i.id + ' ' + i.type));
  if (password) { const before = texty.filter(i => i.compareDocumentPosition(password) & Node.DOCUMENT_POSITION_FOLLOWING); if (named && before.includes(named)) return named; if (before.length) return before[before.length - 1]; }
  return named || texty[0] || null;
}"""
# A code split over one box per character (four to eight small inputs, the page moving focus itself or not), called
# on the OTP field found: the boxes in page order, or [] when it stands alone. Boxes are inputs the selector matches
# when it matches several, else the inputs in the nearest of the field's four closest ancestors that holds more than
# one like it (all maxlength 1, or the same type, name, aria-label and data-testid with digits left out), each narrow.
SPLIT_BOXES = r"""function (selector) {
  const visible = (el) => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0 && getComputedStyle(el).visibility !== 'hidden' && !el.disabled && !el.readOnly; };
  const boxy = (i) => ['text', 'tel', 'number', 'password', ''].includes(i.type) && visible(i);
  const sig = (i) => [i.type, i.name, i.getAttribute('aria-label') || '', i.getAttribute('data-testid') || ''].join('|').replace(/\d+/g, '');
  const narrow = (i) => i.maxLength === 1 || i.getBoundingClientRect().width <= 90;
  let group = [];
  if (selector) { const all = [...document.querySelectorAll(selector)].filter(boxy); if (all.length > 1) group = all; }
  for (let box = this.parentElement, up = 0; !group.length && box && up < 4; up++, box = box.parentElement) {
    const like = [...box.querySelectorAll('input')].filter(boxy).filter(i => this.maxLength === 1 ? i.maxLength === 1 : sig(i) === sig(this));
    if (like.length > 1) group = like;
  }
  return group.length >= 2 && group.length <= 12 && group.every(narrow) ? group : [];
}"""
# How many boxes hold exactly one character (lengths only: a value is never read back).
SPLIT_FILLED = r"""function () { return [...this].filter(b => b.value.length === 1).length; }"""
# Focuses a field and empties it, so the typed value replaces what was there.
PREPARE_FIELD = r"""function () {
  this.scrollIntoView({block: 'center'}); this.focus();
  if (this.value) { const set = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(this), 'value'); set && set.set ? set.set.call(this, '') : (this.value = ''); this.dispatchEvent(new Event('input', {bubbles: true})); }
}"""


class BrowserUnavailable(Exception):
    pass


class TabGone(Exception):
    pass


@dataclass
class Frame:
    jpeg: bytes
    width: float  # viewport size in CSS pixels, for mapping taps
    height: float
    number: int
    emulated: bool = False  # true while the phone-sized (vertical) view is on
    scroll_y: float = 0  # the page's scroll position and height in CSS pixels, for the phone's scroll bar
    content_height: float = 0
    sharp: bool = False  # the full-size frame of a still page (else a screencast frame, sized to the viewers)
    mime: str = "image/jpeg"  # `jpeg` holds the picture's bytes; a sharp frame for a slow link is WebP


class Viewer:
    """One watcher of a tab: the picture it can show, and how fast its link takes frames.

    `width` x `height`: the pixels its picture covers (none given: full size). `sharp`: it wants the full-size
    frame of a still page (the Browser screen, where the owner zooms in; not the picture-in-picture).
    `acks`: it confirms each frame it has shown (the tab's WebSocket). Then frames go out only while few are on
    their way (`gate`), so a slow link shows the newest frame late by one frame instead of an old one late by
    many, and `tune` picks a smaller picture (`level`) when even that is under 12 frames a second.
    """

    WINDOW = 2  # frames on their way that are always allowed (one would tie the rate to the round trip)
    MAX_WINDOW = 6
    BUDGET_SECONDS = 0.12  # more are allowed while the link drains what is on its way within this time
    ACK_SECONDS = 3.0  # no ack for this long: the frames on their way are written off
    TUNE_SECONDS = 1.0
    HOLD_SECONDS = 8.0  # after a step to a smaller picture, the first try at a larger one; doubles when it fails
    MAX_HOLD_SECONDS = 120.0

    def __init__(self, quality: str = "standard", width: int = 0, height: int = 0, sharp: bool = False,
                 acks: bool = False):
        self.quality = quality if quality in MAX_FPS else "standard"
        self.sharp = sharp
        self.acks = acks
        self.width = self.height = FULL_SIZE
        self.resize(width, height)
        self.level = 0
        # Its last full-size frame took long to arrive: the next one is the smaller kind (SHARP_SLOW). The small
        # frames of the phone layout pass a link easily, so `level` alone does not tell.
        self.sharp_slow = False
        self.fps = float(MAX_FPS[self.quality])  # what it takes now: Brave is paced to the fastest viewer
        # frame number -> (sent at, bytes, bytes delivered then, when the delivery it follows was confirmed, sharp)
        self.unacked: dict[int, tuple[float, int, int, float, bool]] = {}
        self.delivered = 0
        self.delivered_at = 0.0
        self.rates: deque[tuple[float, float]] = deque()  # (when, bytes a second) from each ack, 5 s of them
        self.opened = asyncio.Event()
        self.tuned_at = 0.0
        self.sent_frames = 0
        self.blocked = 0.0  # seconds a frame waited for acks since tuned_at
        self.hold = self.HOLD_SECONDS
        self.up_after = 0.0
        self.grew_at = -math.inf

    @property
    def slow(self) -> bool:
        """Its link is slow: full-size frames come later and smaller."""
        return bool(self.level) or self.sharp_slow

    def resize(self, width: int, height: int) -> bool:
        """Set the pixels the viewer's picture covers (0: full size). True when it changed."""
        new = tuple(FULL_SIZE if not n or n <= 0 else max(MIN_SIZE, min(FULL_SIZE, int(n))) for n in (width, height))
        changed = new != (self.width, self.height)
        self.width, self.height = new
        return changed

    def cast(self) -> tuple[int, int, int]:
        """(maxWidth, maxHeight, JPEG quality) of the screencast this viewer wants at its link's level."""
        scale, cap = LEVELS[self.level]
        # Multiples of 8, so a picture that grows by a pixel does not restart the screencast.
        width, height = (max(MIN_SIZE, min(FULL_SIZE, math.ceil(n * scale / 8) * 8)) for n in (self.width, self.height))
        return width, height, min(SCREENCAST_QUALITY[self.quality], cap)

    def rate(self, now: float) -> float:
        """Bytes a second the link has carried lately (the best of the last 5 s), 0 when unknown."""
        while self.rates and now - self.rates[0][0] > 5:
            self.rates.popleft()
        return max((r for _, r in self.rates), default=0.0)

    def can_send(self, now: float) -> bool:
        if not self.acks or len(self.unacked) < self.WINDOW:
            return True
        if len(self.unacked) >= self.MAX_WINDOW:
            return False
        rate = self.rate(now)
        return rate > 0 and sum(u[1] for u in self.unacked.values()) / rate < self.BUDGET_SECONDS

    async def gate(self) -> None:
        """Wait until the link has room for another frame. Time spent here means the link is the limit."""
        if not self.acks:
            return
        started = time.monotonic()
        while not self.can_send(time.monotonic()):
            self.opened.clear()
            oldest = min(u[0] for u in self.unacked.values())
            wait = self.ACK_SECONDS - (time.monotonic() - oldest)
            if wait <= 0:
                self.unacked.clear()  # the client stopped confirming: go on, one frame per ACK_SECONDS at worst
                break
            with contextlib.suppress(TimeoutError):
                await asyncio.wait_for(self.opened.wait(), wait)
        # Waiting for a full-size frame to arrive says nothing about how the link takes the moving picture.
        if not any(u[4] for u in self.unacked.values()):
            self.blocked += time.monotonic() - started

    def sent(self, frame: Frame, now: float) -> None:
        self.sent_frames += 1
        if not self.acks:
            return
        since = self.delivered_at if self.unacked else now
        self.unacked[frame.number] = (now, len(frame.jpeg), self.delivered, since, frame.sharp)
        while len(self.unacked) > 64:  # never grows: MAX_WINDOW holds it; a guard against a wrong ack
            self.unacked.pop(next(iter(self.unacked)))

    def acked(self, number: int, now: float) -> None:
        """The client has shown frame `number` (and every earlier one)."""
        done = [n for n in self.unacked if n <= number]
        if not done:
            return
        newest = self.unacked[max(done)]
        for n in done:
            sent_at, size, _, _, sharp = self.unacked.pop(n)
            self.delivered += size
            if sharp:  # half a second for a full-size frame is slow; the smaller kind in 0.2 s is fast again
                self.sharp_slow = now - sent_at > (0.2 if self.sharp_slow else 0.5)
        self.delivered_at = now
        took = now - newest[3]
        if took > 0:
            self.rates.append((now, (self.delivered - newest[2]) / took))
        self.opened.set()

    def tune(self, now: float) -> bool:
        """Once a second: the pace Brave is asked for, and the link's level. True when the level changed."""
        if not self.tuned_at:
            self.tuned_at = now
            return False
        span = now - self.tuned_at
        if span < self.TUNE_SECONDS:
            return False
        fps, blocked = self.sent_frames / span, self.blocked / span
        self.tuned_at, self.sent_frames, self.blocked = now, 0, 0.0
        if not self.acks or span > 3 * self.TUNE_SECONDS:  # a pause (a still page) in the middle says nothing
            return False
        # A link that keeps frames waiting takes about what it was sent: Brave makes a little more, not all it can.
        self.fps = float(MAX_FPS[self.quality]) if blocked < 0.2 else max(4.0, min(MAX_FPS[self.quality], fps * 1.5))
        if blocked > 0.5 and fps < 12 and self.level < len(LEVELS) - 1:
            self.level += 1
            # A step back right after growing: the larger picture was too much, so wait longer before the next try.
            self.hold = min(self.hold * 2, self.MAX_HOLD_SECONDS) if now - self.grew_at < 4 else self.HOLD_SECONDS
            self.up_after = now + self.hold
            return True
        if self.level and now >= self.up_after and blocked < 0.1 and fps >= 5:
            self.level -= 1
            self.grew_at = now
            self.up_after = now + 3
            return True
        return False


def jpeg_size(jpeg: bytes) -> tuple[int, int] | None:
    """(width, height) from a JPEG's frame header, None when it is not one. Reads a few segment headers only."""
    if jpeg[:2] != b"\xff\xd8":
        return None
    at = 2
    while at + 9 <= len(jpeg) and jpeg[at] == 0xFF:
        marker, length = jpeg[at + 1], int.from_bytes(jpeg[at + 2:at + 4], "big")
        if 0xC0 <= marker <= 0xCF and marker not in (0xC4, 0xC8, 0xCC):  # a start of frame
            return int.from_bytes(jpeg[at + 7:at + 9], "big"), int.from_bytes(jpeg[at + 5:at + 7], "big")
        at += 2 + length
    return None


def shrink(picture: bytes, width: int) -> bytes:
    """A JPEG of [picture] (JPEG or WebP) at most [width] pixels wide. Takes some 10 ms: call it in a thread."""
    with Image.open(io.BytesIO(picture)) as image:
        width = min(width, image.width)
        size = (width, max(1, round(image.height * width / image.width)))
        image.draft("RGB", size)  # a JPEG is decoded at about the size needed
        small = image.convert("RGB").resize(size, Image.Resampling.LANCZOS)
    out = io.BytesIO()
    small.save(out, "JPEG", quality=SNAPSHOT_QUALITY)
    return out.getvalue()


def cast_params(viewers: list[Viewer]) -> dict[str, Any]:
    """The screencast that serves every viewer of a tab: the largest picture and best quality any of them wants."""
    wants = [v.cast() for v in viewers] or [(FULL_SIZE, FULL_SIZE, SCREENCAST_QUALITY["standard"])]
    return {"format": "jpeg", "quality": max(w[2] for w in wants), "maxWidth": max(w[0] for w in wants),
            "maxHeight": max(w[1] for w in wants), "everyNthFrame": 1}


def merge_inputs(batch: list[tuple[Any, dict[str, Any]]]) -> list[tuple[Any, dict[str, Any]]]:
    """Input that queued up while Brave was busy, as [(reply id or None, event)]: in each run of pointer moves
    and scrolls, the moves become the last one and the scrolls their sum (also when they alternate, as a wheel
    under a moving mouse does), so the page catches up instead of replaying every step late. A drag (`held`) is
    not merged with the plain moves around it. Events that want a reply, and everything else, stay as they are,
    in order."""
    out: list[tuple[Any, dict[str, Any]]] = []
    run: list[dict[str, Any]] = []  # the moves and scrolls since the last other event: one of each at most

    def flush() -> None:
        out.extend((None, event) for event in run)
        run.clear()

    for reply, event in batch:
        if reply is None and _is_move(event):
            earlier = next((e for e in run if _is_move(e)), None)
            if earlier is not None:
                if bool(earlier.get("held")) != bool(event.get("held")) or earlier.get("button") != event.get("button"):
                    flush()  # pressing or releasing mid-run: what came before happens first
                else:
                    run.remove(earlier)
            run.append(event)
        elif reply is None and event.get("type") == "scroll":
            earlier = next((e for e in run if e.get("type") == "scroll"), None)
            if earlier is not None:
                run.remove(earlier)
                event = {**event, "dx": float(earlier.get("dx") or 0) + float(event.get("dx") or 0),
                         "dy": float(earlier.get("dy") or 0) + float(event.get("dy") or 0)}
            run.append(event)
        else:
            flush()
            out.append((reply, event))
    flush()
    return out


def _is_move(event: dict[str, Any]) -> bool:
    return event.get("type") == "mouse" and event.get("action") == "move"


KEEPALIVE = Frame(b"", 0, 0, 0)  # no picture: "still here", for a viewer that already has the newest frame


@dataclass
class TabLink:
    """One DevTools connection to one tab, shared by its viewers and its input."""

    target_id: str
    ws: Any
    reader: asyncio.Task | None = None
    ids: itertools.count = field(default_factory=lambda: itertools.count(1))
    pending: dict[int, asyncio.Future] = field(default_factory=dict)
    frame: Frame | None = None  # the newest picture: a screencast frame, or the full-size frame of a still page
    cast: Frame | None = None  # the newest screencast frame (what a viewer that wants no full-size frames gets)
    changed: asyncio.Condition = field(default_factory=asyncio.Condition)
    watching: list[Viewer] = field(default_factory=list)
    casting: dict[str, Any] | None = None  # the screencast parameters in use
    cast_size: tuple[int, int] | None = None  # the pixels of `cast`
    cast_seq: int = 0  # counts the screencast frames that showed something new
    quiet_until: float = 0  # see QUIET_SECONDS
    numbers: itertools.count = field(default_factory=lambda: itertools.count(1))
    unacked: int = 0  # screencast frames Brave still waits on
    cast_run: int = 0  # counts screencast starts: an ack of an earlier one counts for nothing
    ack_at: float = 0  # when the last ack goes, or went, out
    skipped: bool = False  # Brave may have left out the page's last change (too many frames waited for acks)
    recent: deque[float] = field(default_factory=deque)  # when the last second's screencast frames came
    input_at: float = 0  # when the owner last sent the tab input
    sharp_at: float = 0  # when the last full-size frame was made
    sharp_wait: float = 0  # how still the page must be for the next one (0: the usual STILL_SECONDS)
    still_task: asyncio.Task | None = None
    closed: bool = False
    idle_task: asyncio.Task | None = None
    emulated: bool = False
    scroll_y: float = 0
    content_height: float = 0
    metrics_at: float = 0
    # Held by a screenshot until Brave has answered it, by a screencast starting and by a change of the layout: in
    # the phone layout a screenshot changes the page's scale and then puts back the layout from before it.
    capture_lock: asyncio.Lock = field(default_factory=asyncio.Lock)
    # Set the tab's layout again whatever Krewd believes it is (Browser.link sets this). Called with capture_lock held.
    reset_view: Callable[[], Awaitable[None]] | None = None
    shots: set[asyncio.Task] = field(default_factory=set)  # screenshots under way, also those nobody waits for now

    async def call(self, method: str, params: dict[str, Any] | None = None, timeout: float = 10) -> dict[str, Any]:
        until = time.monotonic() + BETWEEN_PAGES_SECONDS
        while True:
            try:
                return await self._call(method, params, timeout)
            except RuntimeError as exc:
                if BETWEEN_PAGES not in str(exc) or time.monotonic() >= until:
                    raise
            await asyncio.sleep(0.05)

    async def _call(self, method: str, params: dict[str, Any] | None, timeout: float) -> dict[str, Any]:
        if self.closed:
            raise TabGone(self.target_id)
        msg_id = next(self.ids)
        future = asyncio.get_running_loop().create_future()
        self.pending[msg_id] = future
        await self.ws.send(json.dumps({"id": msg_id, "method": method, "params": params or {}}))
        try:
            reply = await asyncio.wait_for(future, timeout)
        finally:
            self.pending.pop(msg_id, None)
        if "error" in reply:
            raise RuntimeError(reply["error"].get("message", "DevTools error"))
        return reply.get("result", {})

    async def call_many(self, calls: list[tuple[str, dict[str, Any]]], timeout: float = 10) -> list[dict[str, Any]]:
        """Several calls sent one after the other without waiting for each answer (Brave runs them in order):
        one round trip for a click's move, press and release instead of three."""
        if self.closed:
            raise TabGone(self.target_id)
        loop = asyncio.get_running_loop()
        waiting: list[tuple[int, asyncio.Future]] = []
        try:
            for method, params in calls:
                msg_id = next(self.ids)
                future = loop.create_future()
                self.pending[msg_id] = future
                waiting.append((msg_id, future))
                await self.ws.send(json.dumps({"id": msg_id, "method": method, "params": params}))
            replies = await asyncio.wait_for(asyncio.gather(*(f for _, f in waiting)), timeout)
        finally:
            for msg_id, _ in waiting:
                self.pending.pop(msg_id, None)
        for reply in replies:
            if "error" in reply:
                raise RuntimeError(reply["error"].get("message", "DevTools error"))
        return [reply.get("result", {}) for reply in replies]

    async def read_loop(self) -> None:
        try:
            async for raw in self.ws:
                message = json.loads(raw)
                if "id" in message:
                    future = self.pending.get(message["id"])
                    if future and not future.done():
                        future.set_result(message)
                elif message.get("method") == "Page.screencastFrame":
                    params = message["params"]
                    meta = params.get("metadata") or {}
                    jpeg = base64.b64decode(params["data"])
                    self._schedule_ack(params["sessionId"])
                    # Brave sends the same picture again after a screenshot, a screencast restart and for
                    # animations that change nothing: not news, and it must not replace a full-size frame.
                    scroll_y = meta.get("scrollOffsetY", self.scroll_y) or 0
                    size = jpeg_size(jpeg)
                    if self.cast is not None:
                        if size != self.cast_size:
                            if time.monotonic() < self.quiet_until:
                                continue  # the odd-sized frame after our own screenshot or restart (QUIET_SECONDS)
                        elif jpeg == self.cast.jpeg and scroll_y == self.cast.scroll_y \
                                and self.emulated == self.cast.emulated:
                            continue
                    self.cast_size = size
                    self._judge_stillness(time.monotonic())
                    self.cast = self.frame = Frame(
                        jpeg, meta.get("deviceWidth", 0), meta.get("deviceHeight", 0), next(self.numbers),
                        self.emulated, scroll_y, self.content_height)
                    self.cast_seq += 1
                    self.scroll_y = self.frame.scroll_y
                    if time.monotonic() - self.metrics_at > 1:
                        self.metrics_at = time.monotonic()
                        asyncio.create_task(self._metrics())
                    if self.still_task:
                        self.still_task.cancel()
                    self.still_task = asyncio.create_task(self._still(self.cast_seq))
                    async with self.changed:
                        self.changed.notify_all()
                elif message.get("method") in ("Inspector.detached", "Target.targetDestroyed"):
                    break
        except websockets.ConnectionClosed:
            pass
        finally:
            self.closed = True
            if self.still_task:
                self.still_task.cancel()
            for future in self.pending.values():
                if not future.done():
                    future.set_exception(TabGone(self.target_id))
            async with self.changed:
                self.changed.notify_all()

    async def screenshot(self, fmt: str, quality: int, timeout: float = SHOT_SECONDS,
                         wanted: Callable[[], bool] = lambda: True) -> bytes | None:
        """The visible viewport at full size; None when `wanted` (asked once it is this one's turn) says no.

        Never with `clip` (or its `scale`): Brave then resizes the page to the clip and switches on a device
        emulation of this connection, and undoes both only when the screenshot is done. A navigation or a closed
        connection in between leaves a page that is tiny in a corner or 360 px wide, again after every navigation.
        Without a clip a tab in its normal layout is not touched. In the phone layout Brave still changes the
        emulation for the moment of the screenshot, so the lock is held until it has answered, even when the
        caller is cancelled, and the layout is set again when no answer came."""
        task = asyncio.create_task(self._shoot(fmt, quality, timeout, wanted))
        self.shots.add(task)
        task.add_done_callback(self._shot_done)
        try:
            return await asyncio.shield(task)
        except asyncio.CancelledError:
            if not self.emulated:
                task.cancel()  # nothing to put back: the next screenshot, or a resized viewer, need not wait
            raise

    def _shot_done(self, task: asyncio.Task) -> None:
        self.shots.discard(task)
        if not task.cancelled() and task.exception():  # read here: the caller may be gone
            log.debug("screenshot of %s: %r", self.target_id, task.exception())

    async def _shoot(self, fmt: str, quality: int, timeout: float, wanted: Callable[[], bool]) -> bytes | None:
        async with self.capture_lock:
            if self.closed or not wanted():
                return None
            emulated = self.emulated
            self.quiet_until = time.monotonic() + 10  # from before the call: frames can come before its answer
            call = asyncio.create_task(self.call(
                "Page.captureScreenshot", {"format": fmt, "quality": quality, "optimizeForSpeed": True},
                timeout=SHOT_LATE_SECONDS))
            self.shots.add(call)
            call.add_done_callback(self._shot_done)
            try:
                await asyncio.wait({call}, timeout=min(timeout, SHOT_SECONDS_EMULATED) if emulated else timeout)
            finally:
                self.quiet_until = time.monotonic() + QUIET_SECONDS
                if not emulated:
                    call.cancel()  # no answer yet: a late one changes nothing (a finished call stays as it is)
            if call.done() and not call.exception():
                return base64.b64decode(call.result()["data"])
            if emulated:
                await self._put_view_back()
                if not call.done():  # answered late, Brave goes back to the layout from before the screenshot
                    late = asyncio.create_task(self._after_late_shot(call))
                    self.shots.add(late)
                    late.add_done_callback(self._shot_done)
        if call.done():
            raise call.exception()
        raise TimeoutError("the page gave no picture in time")

    async def _after_late_shot(self, call: asyncio.Task) -> None:
        await asyncio.wait({call})
        if not call.exception():
            async with self.capture_lock:
                await self._put_view_back()

    async def _put_view_back(self) -> None:
        if self.closed or not self.reset_view:
            return
        try:
            await self.reset_view()
        except Exception as exc:
            log.warning("the layout of %s was not set again: %r", self.target_id, exc)

    async def _metrics(self) -> None:
        try:
            metrics = await self.call("Page.getLayoutMetrics", timeout=3)
            self.content_height = (metrics.get("cssContentSize") or metrics.get("contentSize") or {}).get("height", 0)
        except Exception:
            pass

    def _schedule_ack(self, session_id: int) -> None:
        """Ack a screencast frame, no more often than the fastest viewer takes frames: Brave holds back while
        acks are due (FRAMES_IN_FLIGHT), so it paints and encodes about as many frames as are watched. Viewers
        always take the newest frame, so a slow phone just skips frames."""
        now = time.monotonic()
        fps = max((v.fps for v in self.watching), default=float(MAX_FPS["standard"])) * PACE_HEADROOM
        self.ack_at = max(now, self.ack_at + 1 / fps)
        self.unacked += 1
        if self.unacked > FRAMES_IN_FLIGHT and now >= self.quiet_until:  # a restart's own frames come in a burst
            self.skipped = True
        asyncio.create_task(self._ack(session_id, self.ack_at - now, self.cast_run))

    async def _ack(self, session_id: int, delay: float, run: int) -> None:
        try:
            if delay > 0:
                await asyncio.sleep(delay)
            await self.call("Page.screencastFrameAck", {"sessionId": session_id})
        except Exception:
            pass  # the tab closed or the screencast was restarted: nothing waits for this ack
        finally:
            if run == self.cast_run:
                self.unacked -= 1

    async def restart_cast(self, params: dict[str, Any] | None = None) -> None:
        """(Re)start the screencast with `params` (none: as it runs now). Hold capture_lock. Brave then sends
        the page as it is now."""
        params = params or self.casting
        if not params:
            return
        same = params == self.casting
        if same:  # nothing new is wanted: only what the page shows now, if that differs (QUIET_SECONDS)
            self.quiet_until = time.monotonic() + 10  # its first frame can come before the call's answer
        else:
            self.quiet_until = 0  # a new size was asked for: its frames are news
        if self.casting:
            await self.call("Page.stopScreencast")
        self.casting = None
        try:
            await self.call("Page.startScreencast", params)
        finally:
            if same:
                self.quiet_until = time.monotonic() + QUIET_SECONDS
        self.casting = params
        self.cast_run += 1
        self.unacked = 0
        self.skipped = False

    def _judge_stillness(self, now: float) -> None:
        """A new screencast frame came: how long the page must be still for its next full-size frame
        (see SHARP_SETTLED_SECONDS)."""
        self.recent.append(now)
        while now - self.recent[0] > 1:
            self.recent.popleft()
        if len(self.recent) >= BUSY_FRAMES or now - self.input_at < 1:
            self.sharp_wait = 0
        elif self.frame is not None and self.frame.sharp:  # a full-size frame is being replaced
            if now - self.sharp_at >= SHARP_SETTLED_SECONDS:
                self.sharp_wait = 0
            else:
                self.sharp_wait = min(max(self.sharp_wait, STILL_SECONDS) * 2, SHARP_WAIT_MAX)

    def _sharp_format(self) -> tuple[str, int] | None:
        """The format and quality of the still page's full-size frame, None when no viewer gains from one."""
        wants = [v for v in self.watching if v.sharp]
        cast = self.casting
        if not wants or not cast:
            return None
        if cast["quality"] >= SCREENCAST_QUALITY["high"] and min(cast["maxWidth"], cast["maxHeight"]) >= FULL_SIZE:
            return None  # the moving picture is already as good
        if any(v.slow for v in wants):
            return SHARP_SLOW
        return "jpeg", max(SHARP_QUALITY[v.quality] for v in wants)

    async def _still(self, seq: int) -> None:
        """Runs after each new screencast frame; the next frame cancels it. Once the page has been still for a
        moment: make sure the last frame is the page as it is, then send its full-size picture."""
        try:
            slow = any(v.slow for v in self.watching if v.sharp)
            still = STILL_SECONDS_SLOW if slow else STILL_SECONDS
            await asyncio.sleep(still)
            if self.closed or seq != self.cast_seq or not self.casting:
                return
            if self.skipped:
                # Not cancelled half way (a screencast stopped and never started again).
                await asyncio.shield(self._refresh())
                await asyncio.sleep(0.15)  # its first frame comes within 0.1 s
                if seq != self.cast_seq:
                    return  # the page had changed: that frame runs its own wait
            sharp = self._sharp_format()
            if not sharp:
                return
            if self.sharp_wait > still:
                await asyncio.sleep(self.sharp_wait - still)
            shot = await self.screenshot(*sharp, wanted=lambda: seq == self.cast_seq and bool(self.casting))
            last = self.cast
            if shot is None or self.closed or seq != self.cast_seq or last is None:
                return
            self.frame = Frame(shot, last.width, last.height, next(self.numbers),
                               last.emulated, last.scroll_y, last.content_height, sharp=True,
                               mime=f"image/{sharp[0]}")
            self.sharp_at = time.monotonic()
            async with self.changed:
                self.changed.notify_all()
        except asyncio.CancelledError:
            raise
        except Exception as exc:  # the tab closed, or Brave gave no picture: the screencast frame stays
            log.debug("still frame of %s: %r", self.target_id, exc)

    async def _refresh(self) -> None:
        async with self.capture_lock:
            if self.closed or not self.casting:
                return
            try:
                await self.restart_cast()
            except Exception as exc:
                # A screencast that stopped and did not start again would leave its viewers a frozen picture
                # with nothing wrong to see: end the connection, and they connect again.
                log.warning("screencast of %s did not restart: %r", self.target_id, exc)
                await self.ws.close()


class Browser:
    def __init__(self, cdp_port: int):
        self.port = cdp_port
        self.links: dict[str, TabLink] = {}
        self.lock = asyncio.Lock()
        self.touched: dict[str, float] = {}  # tab id -> when the owner last sent it input
        # The vertical view per tab ({width, height, scale}), set from the phone or by an agent. Kept until
        # someone switches the tab back to horizontal (or it closes), and across reconnects.
        self.views: dict[str, dict[str, float]] = {}
        # The phone's screen from its last vertical request: what an agent's "vertical" uses.
        self.phone_view: dict[str, float] = dict(DEFAULT_PHONE_VIEW)
        self.location_lock = asyncio.Lock()
        self.tasks: set[asyncio.Task] = set()

    def _http(self, path: str, method: str = "GET", timeout: float = 3) -> Any:
        try:
            request = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", method=method)
            with urllib.request.urlopen(request, timeout=timeout) as r:
                body = r.read()
        except OSError as exc:
            raise BrowserUnavailable(f"the agents' browser is not running (DevTools port {self.port})") from exc
        return json.loads(body) if body.strip().startswith((b"{", b"[")) else body.decode()

    async def tabs(self) -> list[dict[str, Any]]:
        targets = await asyncio.to_thread(self._http, "/json/list")
        return [
            {"id": t["id"], "title": t.get("title") or t.get("url", ""), "url": t.get("url", ""),
             "view": "vertical" if t["id"] in self.views else "horizontal"}
            for t in targets
            if t.get("type") == "page" and not hidden_url(t.get("url", ""))
        ]

    async def new_tab(self, url: str | None = None) -> dict[str, Any]:
        quoted = urllib.parse.quote(url or "about:blank", safe=":/?&=#%+@,;~")
        before = {t["id"] for t in await asyncio.to_thread(self._http, "/json/list")}
        try:
            target = await asyncio.to_thread(self._http, f"/json/new?{quoted}", "PUT", NEW_TAB_SECONDS)
        except BrowserUnavailable:
            # A busy Brave can open the tab and answer late, or with an error: the tab that appeared is the one
            # asked for. Without this the owner got "browser not running" and a tab nobody knew about.
            opened = [t for t in await asyncio.to_thread(self._http, "/json/list")
                      if t.get("type") == "page" and t["id"] not in before and not hidden_url(t.get("url", ""))]
            if len(opened) != 1:
                raise
            target = opened[0]
            log.warning("new tab: Brave did not answer in time; took the tab that opened (%s)", target["id"])
        self.touched[target["id"]] = time.monotonic()
        return {"id": target["id"], "title": target.get("title") or target.get("url", ""), "url": target.get("url", "")}

    async def close_tab(self, target_id: str) -> None:
        if target_id not in {t["id"] for t in await self.tabs()}:
            raise TabGone(target_id)
        await asyncio.to_thread(self._http, f"/json/close/{target_id}")

    async def set_view(self, target_id: str, mode: str, width: int = 0, height: int = 0, scale: float = 0) -> None:
        """"vertical": lay the page out for the phone's screen (CSS pixels; none given: the phone's last size);
        "horizontal": the normal window."""
        if mode == "vertical":
            if not (width or height or scale):
                view = dict(self.phone_view)
            elif 200 <= width <= 1500 and 200 <= height <= 3000 and 0.5 <= scale <= 5:
                view = {"width": int(width), "height": int(height), "scale": scale}
                self.phone_view = dict(view)
            else:
                raise ValueError("vertical needs width 200..1500, height 200..3000 and scale 0.5..5")
            self.views[target_id] = view
        elif mode == "horizontal":
            self.views.pop(target_id, None)
        else:
            raise ValueError("mode is vertical or horizontal")
        link = await self.link(target_id)
        async with link.capture_lock:  # a screenshot under way would put the old layout back after this
            await self._emulate(link)
        self.touched[target_id] = time.monotonic()

    async def _emulate(self, link: TabLink, force: bool = False) -> None:
        """Make the tab's layout match the owner's choice in self.views (hold link.capture_lock). `force`: also
        when Krewd believes nothing is emulated."""
        view = self.views.get(link.target_id)
        if view:
            await link.call("Emulation.setDeviceMetricsOverride",
                            {"width": view["width"], "height": view["height"], "deviceScaleFactor": view["scale"], "mobile": True})
            link.emulated = True
        elif link.emulated or force:
            await link.call("Emulation.clearDeviceMetricsOverride")
            link.emulated = False

    async def watch(self, on_activity, on_connect=None, on_closed=None) -> None:
        """Follow the browser's tabs; report a tab that opens or navigates while the owner is not using it.

        `on_activity({id, url, title})` returns the session it was linked to, or None. The tab keeps its view
        (the agent switches it when it needs to). `on_connect()` runs
        each time the browser is reached (at start and after Brave restarts), without holding up the watch.
        `on_closed(tab_id)` runs when a tab closes.
        """
        while True:
            try:
                known = {t["id"]: t["url"] for t in await self.tabs()}
                version = await asyncio.to_thread(self._http, "/json/version")
                async with websockets.connect(version["webSocketDebuggerUrl"], max_size=None, open_timeout=5) as ws:
                    await ws.send(json.dumps({"id": 1, "method": "Target.setDiscoverTargets", "params": {"discover": True}}))
                    if on_connect:
                        task = asyncio.create_task(on_connect())
                        self.tasks.add(task)
                        task.add_done_callback(self.tasks.discard)
                    async for raw in ws:
                        message = json.loads(raw)
                        method = message.get("method")
                        params = message.get("params") or {}
                        if method == "Target.targetDestroyed":
                            known.pop(params.get("targetId"), None)
                            self.views.pop(params.get("targetId"), None)
                            if on_closed and params.get("targetId"):
                                with contextlib.suppress(Exception):
                                    await on_closed(params["targetId"])
                            continue
                        if method not in ("Target.targetCreated", "Target.targetInfoChanged"):
                            continue
                        info = params.get("targetInfo") or {}
                        url = info.get("url", "")
                        if info.get("type") != "page" or hidden_url(url):
                            continue
                        tab_id = info["targetId"]
                        if known.get(tab_id) == url:
                            continue
                        known[tab_id] = url
                        if time.monotonic() - self.touched.get(tab_id, 0) < OWNER_GRACE_SECONDS:
                            continue
                        await on_activity({"id": tab_id, "url": url, "title": info.get("title") or url})
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                log.debug("browser watch: %s", exc)
            await asyncio.sleep(5)

    async def location(self, value: dict[str, float] | None | str = "read") -> dict[str, float] | None:
        """Read ("read") or set ({lat, lon, accuracy}, or None to clear) the location extension's location.

        Opens the extension's page in a background tab (never brought to the front), reads its answer from the
        page title and closes the tab. Returns the location the extension now holds.
        """
        fragment = "read" if value == "read" else json.dumps(value)
        url = f"{LOCATION_PAGE}#{urllib.parse.quote(fragment, safe='')}"
        async with self.location_lock:
            version = await asyncio.to_thread(self._http, "/json/version")
            async with websockets.connect(version["webSocketDebuggerUrl"], max_size=None, open_timeout=5) as ws:
                ids = itertools.count(1)

                async def call(method: str, params: dict[str, Any]) -> dict[str, Any]:
                    msg_id = next(ids)
                    await ws.send(json.dumps({"id": msg_id, "method": method, "params": params}))
                    while True:
                        message = json.loads(await asyncio.wait_for(ws.recv(), 5))
                        if message.get("id") == msg_id:
                            if "error" in message:
                                raise RuntimeError(message["error"].get("message", "DevTools error"))
                            return message.get("result", {})

                target = (await call("Target.createTarget", {"url": url, "background": True}))["targetId"]
                self.touched[target] = time.monotonic()  # not an agent's tab
                try:
                    deadline = time.monotonic() + LOCATION_PAGE_SECONDS
                    while time.monotonic() < deadline:
                        title = (await call("Target.getTargetInfo", {"targetId": target}))["targetInfo"].get("title", "")
                        if title.startswith("krewd-location:"):
                            answer = json.loads(title.removeprefix("krewd-location:"))
                            if not answer.get("ok"):
                                raise RuntimeError("the location extension refused the location")
                            return answer.get("location")
                        await asyncio.sleep(0.1)
                    raise RuntimeError("the location extension did not answer (is it loaded? see run-browser.sh)")
                finally:
                    with contextlib.suppress(Exception):
                        await call("Target.closeTarget", {"targetId": target})

    async def activate(self, target_id: str) -> None:
        """Bring the tab to the front, so it paints (background tabs send no screencast frames)."""
        await asyncio.to_thread(self._http, f"/json/activate/{target_id}")

    async def link(self, target_id: str) -> TabLink:
        async with self.lock:
            current = self.links.get(target_id)
            if current and not current.closed:
                return current
            if target_id not in {t["id"] for t in await self.tabs()}:
                raise TabGone(target_id)
            ws = await websockets.connect(
                f"ws://127.0.0.1:{self.port}/devtools/page/{target_id}", max_size=None, open_timeout=5
            )
            link = TabLink(target_id, ws)
            link.reset_view = lambda: self._emulate(link, force=True)
            link.reader = asyncio.create_task(link.read_loop())
            self.links[target_id] = link
            return link

    async def stream(self, target_id: str, viewer: Viewer) -> AsyncIterator[Frame]:
        """Frames of a tab for one viewer, newest first. Viewers of one tab share its screencast (`cast_params`).

        A viewer that confirms frames (`viewer.acks`) is sent one only while its link has room, and gets
        `KEEPALIVE` (no picture) every 10 s of stillness; the others get the last frame again instead."""
        await self.activate(target_id)
        link = await self.link(target_id)
        link.watching.append(viewer)
        if link.idle_task:
            link.idle_task.cancel()
            link.idle_task = None
        try:
            if self.views.get(target_id) and not link.emulated:
                async with link.capture_lock:
                    await self._emulate(link)  # the owner's vertical view, after a reconnect
            await self._recast(link)
            last = 0
            due = 0.0

            def newest() -> Frame | None:
                return link.frame if viewer.sharp else link.cast

            while not link.closed:
                async with link.changed:
                    try:
                        await asyncio.wait_for(
                            link.changed.wait_for(lambda: link.closed or (newest() and newest().number != last)),
                            KEEPALIVE_SECONDS,
                        )
                    except TimeoutError:
                        pass
                if link.closed:
                    break
                frame = newest()
                if not frame:
                    continue
                if frame.number == last and viewer.acks:
                    yield KEEPALIVE
                    continue
                if frame.number != last:
                    await viewer.gate()
                    if link.closed:
                        break
                    frame = newest() or frame  # what came while the link was busy replaces what waited
                last = frame.number
                sent = time.monotonic()
                viewer.sent(frame, sent)
                yield frame
                if viewer.tune(time.monotonic()):
                    await self._recast(link)
                # The cap: one frame an interval on average (a late frame does not make the next one late too);
                # the newest frame goes next.
                due = max(due + 1 / MAX_FPS[viewer.quality], sent)
                await asyncio.sleep(max(0.0, due - time.monotonic()))
        finally:
            link.watching.remove(viewer)
            if not link.closed:
                if link.watching:  # the others may now want a smaller picture
                    task = asyncio.create_task(self._recast(link, quiet=True))
                    self.tasks.add(task)
                    task.add_done_callback(self.tasks.discard)
                else:
                    link.idle_task = asyncio.create_task(self._close_when_idle(link))

    async def retune(self, target_id: str) -> None:
        """A viewer of the tab changed what it wants (its size or quality): fit the screencast to its viewers."""
        link = self.links.get(target_id)
        if link and not link.closed:
            await self._recast(link)

    async def _recast(self, link: TabLink, quiet: bool = False) -> None:
        try:
            if not link.watching or cast_params(link.watching) == link.casting:
                return
            # The lock: a screencast frame taken during a screenshot of the phone layout has another scale.
            async with link.capture_lock:
                params = cast_params(link.watching)
                if link.watching and params != link.casting and not link.closed:
                    await link.restart_cast(params)
        except Exception as exc:
            if not quiet:
                raise
            log.debug("screencast of %s: %r", link.target_id, exc)

    async def snapshot(self, target_id: str, width: int = 360) -> bytes:
        """A small JPEG of a tab's visible viewport for the phone's task cards, at most [width] pixels wide,
        without bringing the tab to the front. The connection closes once snapshots stop.

        While someone watches the tab, its newest frame is what is shrunk."""
        link = await self.link(target_id)

        def live() -> bool:
            return bool(link.casting and link.frame)

        try:
            shot = None if live() else await link.screenshot(*SNAPSHOT_FORMAT, wanted=lambda: not live())
            if shot is None:
                if link.closed or not link.frame:
                    raise TabGone(target_id)
                shot = link.frame.jpeg
            return await asyncio.to_thread(shrink, shot, width)
        finally:
            if not link.watching and not link.closed:
                if link.idle_task:
                    link.idle_task.cancel()
                link.idle_task = asyncio.create_task(self._close_when_idle(link))

    async def _close_when_idle(self, link: TabLink) -> None:
        await asyncio.sleep(IDLE_CLOSE_SECONDS)
        if link.watching:
            return
        if link.still_task:
            link.still_task.cancel()
        try:
            if link.casting:
                await link.call("Page.stopScreencast")
        except Exception:
            pass  # the tab closed meanwhile
        link.casting = None
        link.cast = link.frame = link.cast_size = None  # a stale picture must not stand in for the next snapshot
        # A vertical tab keeps its connection: the view is this connection's override and would end with it.
        if self.views.get(link.target_id) and link.emulated:
            return
        await link.ws.close()

    async def input(self, target_id: str, event: dict[str, Any]) -> dict[str, Any]:
        """Returns {editable, password} after a click, so the phone can open its keyboard for a text field."""
        link = await self.link(target_id)
        self.touched[target_id] = link.input_at = time.monotonic()
        kind = event.get("type")
        size = link.frame or Frame(b"", 0, 0, 0)
        if kind in ("tap", "scroll", "mouse") and not (size.width and size.height):
            # No frame yet: ask for the viewport size.
            metrics = await link.call("Page.getLayoutMetrics")
            view = metrics.get("cssVisualViewport") or metrics.get("layoutViewport") or {}
            size = Frame(b"", view.get("clientWidth", 0), view.get("clientHeight", 0), 0)
        if kind == "mouse":
            return await self._mouse(link, event, float(event["x"]) * size.width, float(event["y"]) * size.height)
        if kind == "tap":
            x, y = float(event["x"]) * size.width, float(event["y"]) * size.height
            await link.call_many([("Input.dispatchMouseEvent", {"type": "mouseMoved", "x": x, "y": y})] + [
                ("Input.dispatchMouseEvent",
                 {"type": phase, "x": x, "y": y, "button": "left", "buttons": 1, "clickCount": 1})
                for phase in ("mousePressed", "mouseReleased")])
        elif kind == "scroll":
            x, y = float(event.get("x", 0.5)) * size.width, float(event.get("y", 0.5)) * size.height
            await link.call("Input.dispatchMouseEvent", {
                "type": "mouseWheel", "x": x, "y": y,
                "deltaX": float(event.get("dx", 0)) * size.width, "deltaY": float(event.get("dy", 0)) * size.height,
            })
        elif kind == "text":
            await link.call("Input.insertText", {"text": str(event.get("text", ""))})
        elif kind == "key":
            key = str(event.get("key"))
            code, vk, text = key_info(key)
            unknown = set(event.get("modifiers") or []) - MODIFIERS.keys()
            if unknown:
                raise ValueError(f"unknown modifier {sorted(unknown)[0]}")
            mask = sum(MODIFIERS[m] for m in set(event.get("modifiers") or []))
            if mask & ~MODIFIERS["shift"]:
                text = None  # Ctrl, Alt or Meta make it a shortcut, not typing
            base = {"key": key, "code": code, "windowsVirtualKeyCode": vk, "nativeVirtualKeyCode": vk, "modifiers": mask}
            down = {"type": "keyDown" if text else "rawKeyDown", **base}
            if text:
                down["text"] = text
            await link.call_many([("Input.dispatchKeyEvent", down), ("Input.dispatchKeyEvent", {"type": "keyUp", **base})])
        elif kind == "navigate":
            action = event.get("action")
            if action == "reload":
                await link.call("Page.reload")
            elif action in ("back", "forward"):
                history = await link.call("Page.getNavigationHistory")
                index = history["currentIndex"] + (-1 if action == "back" else 1)
                entries = history.get("entries", [])
                if 0 <= index < len(entries):
                    await link.call("Page.navigateToHistoryEntry", {"entryId": entries[index]["id"]})
            elif event.get("url"):
                await link.call("Page.navigate", {"url": str(event["url"])})
            else:
                raise ValueError("navigate needs action back, forward, reload, or a url")
        else:
            raise ValueError(f"unknown input type {kind}")
        return {}

    async def page_url(self, target_id: str) -> str:
        link = await self.link(target_id)
        result = await link.call("Runtime.evaluate", {"expression": "location.href", "returnByValue": True})
        return str(result.get("result", {}).get("value", ""))

    async def fill_secret(self, target_id: str, fields: list[tuple[str, str | None, str]], submit: str) -> None:
        """Type secret values into the page's fields and submit: [(kind, selector or None, value)].

        Only selectors and fixed scripts go through Runtime; each value goes in as typed text (Input.insertText),
        so it is never part of a script, a log line or an error message.
        """
        link = await self.link(target_id)
        self.touched[target_id] = time.monotonic()
        last = None
        for kind, selector, value in fields:
            found = await link.call("Runtime.evaluate", {
                "expression": f"({FIND_FIELD})({json.dumps(kind)}, {json.dumps(selector)})", "returnByValue": False,
            })
            object_id = found.get("result", {}).get("objectId")
            if not object_id or found.get("result", {}).get("subtype") == "null":
                raise LookupError(f"no {kind} field found on the page" + (f" for {selector}" if selector else ""))
            if kind == "otp" and len(value) > 1 and await self._fill_split(link, object_id, selector, value):
                last = object_id
                continue
            await link.call("Runtime.callFunctionOn", {"objectId": object_id, "functionDeclaration": PREPARE_FIELD})
            await link.call("Input.insertText", {"text": value})
            last = object_id
        if submit == "enter" and last:
            code, vk, text = key_info("Enter")
            base = {"key": "Enter", "code": code, "windowsVirtualKeyCode": vk, "nativeVirtualKeyCode": vk}
            await link.call("Input.dispatchKeyEvent", {"type": "keyDown", "text": text, **base})
            await link.call("Input.dispatchKeyEvent", {"type": "keyUp", **base})
        elif submit not in ("enter", "none"):
            clicked = await link.call("Runtime.evaluate", {
                "expression": f"(() => {{ const b = document.querySelector({json.dumps(submit)}); if (!b) return false; b.click(); return true; }})()",
                "returnByValue": True,
            })
            if not clicked.get("result", {}).get("value"):
                raise LookupError(f"no submit button found for {submit}")

    async def _fill_split(self, link: TabLink, field_id: str, selector: str | None, value: str) -> bool:
        """A code split over one box per character: types each character into its own box, in page order, then checks
        every box holds one. False when the field stands alone; LookupError (before any submit) when boxes stay empty."""
        found = await link.call("Runtime.callFunctionOn", {
            "objectId": field_id, "functionDeclaration": SPLIT_BOXES, "arguments": [{"value": selector}], "returnByValue": False,
        })
        group_id = found.get("result", {}).get("objectId")
        if not group_id:
            return False
        props = await link.call("Runtime.getProperties", {"objectId": group_id, "ownProperties": True})
        boxes = [p["value"]["objectId"] for p in sorted(
            (p for p in props.get("result", []) if p.get("name", "").isdigit() and p.get("value", {}).get("objectId")),
            key=lambda p: int(p["name"]),
        )]
        if len(boxes) < 2:
            return False
        # Each box is focused itself, so it works whether or not the page moves focus on each character.
        for box, char in zip(boxes, value):
            await link.call("Runtime.callFunctionOn", {"objectId": box, "functionDeclaration": PREPARE_FIELD})
            await link.call("Input.insertText", {"text": char})
        checked = await link.call("Runtime.callFunctionOn", {
            "objectId": group_id, "functionDeclaration": SPLIT_FILLED, "returnByValue": True,
        })
        filled = checked.get("result", {}).get("value")
        if filled != len(boxes) or len(value) != len(boxes):
            raise LookupError(f"split OTP: filled {filled} of {len(boxes)} boxes; nothing was submitted")
        return True

    async def _mouse(self, link: TabLink, event: dict[str, Any], x: float, y: float) -> dict[str, Any]:
        """move (with held set while a button is down: drags and selections), down, up, click (clicks 1 or 2)."""
        action = event.get("action")
        button = event.get("button") or "left"
        if button not in BUTTONS:
            raise ValueError(f"unknown button {button}")
        mask = BUTTONS[button]
        mouse = partial_mouse(link)
        if action == "move":
            params: dict[str, Any] = {"type": "mouseMoved", "x": x, "y": y}
            if event.get("held"):
                params.update(button=button, buttons=mask)
            await mouse(params)
            return {}
        count = 2 if event.get("clicks") == 2 else 1  # 2 on down and up: the second press of a double-click
        if action == "down":
            await mouse({"type": "mousePressed", "x": x, "y": y, "button": button, "buttons": mask, "clickCount": count})
            return {}
        if action == "up":
            await mouse({"type": "mouseReleased", "x": x, "y": y, "button": button, "buttons": 0, "clickCount": count})
        elif action == "click":
            clicks = 2 if event.get("clicks") == 2 else 1
            steps: list[dict[str, Any]] = [{"type": "mouseMoved", "x": x, "y": y}]
            for count in range(1, clicks + 1):
                steps.append({"type": "mousePressed", "x": x, "y": y, "button": button, "buttons": mask, "clickCount": count})
                steps.append({"type": "mouseReleased", "x": x, "y": y, "button": button, "buttons": 0, "clickCount": count})
            # One round trip for the whole click. The focus question below waits for it: asked in the same
            # breath it could be answered before the page has seen the click.
            await link.call_many([("Input.dispatchMouseEvent", step) for step in steps])
        else:
            raise ValueError("mouse action is move, down, up or click")
        if button != "left":
            return {}
        try:
            reply = await link.call("Runtime.evaluate", {"expression": FOCUS_JS, "returnByValue": True}, timeout=3)
            return (reply.get("result") or {}).get("value") or {}
        except Exception:
            return {}

    async def close(self) -> None:
        for link in list(self.links.values()):
            if not link.closed:
                await link.ws.close()


def hidden_url(url: str) -> bool:
    """Pages the owner never sees as tabs: DevTools, and the location extension's own page."""
    return url.startswith(("devtools://", LOCATION_PAGE))


BLANK_PREFIXES = ("about:blank#", "about:newtab", "chrome://newtab", "chrome://new-tab-page", "brave://newtab",
                  "edge://newtab")


def blank_url(url: str) -> bool:
    """A page with nothing to watch: a new or empty tab (browser-harness starts its daemons on one)."""
    return url in ("", "about:blank", "data:,") or url.startswith(BLANK_PREFIXES)


def partial_mouse(link: TabLink):
    async def send(params: dict[str, Any]) -> None:
        await link.call("Input.dispatchMouseEvent", params)
    return send
