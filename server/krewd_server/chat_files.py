"""The files of a chat (mixed into the hub): everything it handed back or made in the shared folders.

A reply that names a file's path hands it back (files.py). Agents often forget that, so Krewd also finds the files a
chat's own work wrote. Only the shared folders are looked through (`Shelf`), and a file is given to a chat only on the
evidence of that chat's own tool calls, since several chats work at once and other programs write there too:

- PATH: a call that ran while the file was written names its path;
- NAME: such a call names the file (in its command or its output), and the chat's calls name its folder;
- TURN: the file was written during the chat's turn, and an earlier call names it (a script that writes it, say);
- FOLDER: as TURN, but only the file's own folder below a shared folder is named;
- LATER: a new file, written after the turn by something the chat left running, which an earlier call names.

The chat with the best evidence gets the file. Equal evidence below NAME gives it to nobody: a file missing here is
better than one in the wrong chat. A file nothing names is left out too: "this chat was the only one working" was
wrong too often in real use. Never listed unless a reply names them: hidden and temporary files, and keys and
passwords by their names.

Each change of a file is judged once per chat (`sessions.files_at`), at the end of its turns and when its Files screen
is opened. A chat from before this is looked through once, whole, when its screen is first opened.
"""

from __future__ import annotations

import asyncio
import io
import json
import logging
import os
import re
import stat
import time
import uuid
from collections import OrderedDict
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from PIL import Image, ImageOps

from . import files as shared_files

log = logging.getLogger("krewd.files")

MAX_LISTED = 500  # the newest files of a chat the apps get
MAX_SCAN = 50_000  # files looked at in the shared folders
MAX_JUDGED = 400  # changed files judged for a chat at a time, newest first
SLACK = 1.0  # seconds: clocks and file times do not agree exactly
LEFT_RUNNING = 24 * 3600  # how long after a turn a file may still come from something it started
LONGEST_TURN = 24 * 3600
LOOK_BACK = 7 * 24 * 3600  # how far back a call may have named the file
PATH, NAME, TURN, FOLDER, LATER = 5, 4, 3, 2, 1

SKIP_DIRS = {"node_modules", "__pycache__", "tmp", "temp", "cache"}
TEMPORARY = re.compile(r"^[.~]|~$|\.(tmp|temp|part|partial|crdownload|download|swp|swo|lock|pyc|bak|pid)$", re.I)
PRIVATE = re.compile(
    r"\.(pem|key|p12|pfx|jks|keystore|kdbx|ppk|env|gpg|age)$|^id_(rsa|ed25519|ecdsa|dsa)"
    r"|(^|[-_. ])(passwords?|passwd|secrets?|credentials?|tokens?|api[-_ ]?keys?|private[-_ ]?keys?)([-_. ]|$)|[-_]keys?\.txt$",
    re.I,
)
TEXT_NAME = re.compile(r"\.(md|markdown|txt|csv|tsv|log|srt|vtt)$", re.I)
PEEK_BYTES, PEEK_CHARS = 2048, 280

THUMB_MIN, THUMB_MAX = 64, 1280
THUMB_SOURCE_MAX = 64 << 20
THUMB_CACHE_BYTES = 24 << 20


def listable(name: str) -> bool:
    return not TEMPORARY.search(name) and not PRIVATE.search(name)


# the shared folders


@dataclass
class Entry:
    sig: tuple[int, int, int]  # inode, size, mtime
    at: float  # when it was last written (or put there)
    born: float  # when it was first seen; for files already there at the first look, when they were written
    root: Path


class Shelf:
    """What lies in the shared folders and when each file changed. A changed mode or owner is no change, and a file moved
    or copied in with its old time counts from when it came."""

    def __init__(self) -> None:
        self.files: dict[str, Entry] = {}
        self.looked = 0.0

    def look(self, roots: list[Path]) -> dict[str, Entry]:
        now, seen = time.time(), {}
        for root in roots:
            self._walk(root, seen, now)
        self.files, self.looked = seen, now
        return seen

    def _walk(self, root: Path, seen: dict[str, Entry], now: float) -> None:
        try:
            root = root.resolve(strict=True)
        except OSError:
            return
        for folder, dirs, names in os.walk(root):
            dirs[:] = [d for d in dirs if not d.startswith(".") and d.lower() not in SKIP_DIRS]
            for name in names:
                if not listable(name):
                    continue
                path = os.path.join(folder, name)
                if path in seen:
                    continue
                if len(seen) >= MAX_SCAN:
                    log.warning("more than %d files in the shared folders: the rest is not looked at", MAX_SCAN)
                    return
                try:
                    st = os.lstat(path)
                except OSError:
                    continue
                if stat.S_ISREG(st.st_mode):
                    seen[path] = self._entry(path, folder, st, root, now)

    def _entry(self, path: str, folder: str, st: os.stat_result, root: Path, now: float) -> Entry:
        sig = (st.st_ino, st.st_size, st.st_mtime_ns)
        before = self.files.get(path)
        if before is not None and before.sig == sig:
            return before
        if not self.looked:
            return Entry(sig, min(st.st_mtime, now), min(st.st_mtime, now), root)
        at = max(st.st_mtime, st.st_ctime)
        if before is None and at < self.looked:  # its folder was moved here: the file itself did not change
            try:
                at = max(at, os.lstat(folder).st_ctime, self.looked)
            except OSError:
                at = self.looked
        at = min(at, now)
        return Entry(sig, at, before.born if before else at, root)


# whose file is it


@dataclass
class Call:
    session: uuid.UUID
    start: float
    end: float
    given: str  # what the agent asked for: the command, the paths, the text it wrote
    output: str


def _joins(c: str) -> bool:
    return c.isalnum() or c in "_-"


class Word:
    """A name or path on its own, not part of a longer one. No regular expressions: hundreds of files are judged."""

    def __init__(self, word: str):
        self.word = word

    def within(self, text: str) -> bool:
        at = text.find(self.word)
        while at >= 0:
            end = at + len(self.word)
            if not (at and _joins(text[at - 1])) and not (end < len(text) and _joins(text[end])):
                return True
            at = text.find(self.word, at + 1)
        return False


@dataclass
class Suspect:
    """A changed file and the ways a call can name it."""

    path: str
    at: float
    born: float
    folder: str  # below its shared folder, "" at its top
    name: str

    root: str  # the shared folder's own name

    def __post_init__(self) -> None:
        below = f"{self.root}/{self.folder}" if self.folder else self.root
        self.by_name = Word(self.name)
        # Below the top the folder's own path must be named, whole or from the shared folder on.
        self.by_folder = Word(below)
        self.by_path = Word(f"{below}/{self.name}")

    @classmethod
    def of(cls, path: str, e: Entry) -> Suspect:
        folder = os.path.relpath(os.path.dirname(path), e.root)
        return cls(path, e.at, e.born, "" if folder == "." else folder, os.path.basename(path), e.root.name)


class Calls:
    """One chat's calls; when each word was first named is looked up once."""

    def __init__(self, calls: list[Call]):
        self.calls = calls
        self.named: dict[str, list[float]] = {}

    def when(self, w: Word) -> list[float]:
        """When the calls that name it began."""
        if w.word not in self.named:
            self.named[w.word] = [c.start for c in self.calls if w.within(c.given)]
        return self.named[w.word]


def evidence(s: Suspect, chat: Calls, turns: list[tuple[float, float]]) -> int:
    """How well one chat's calls and turns show that it wrote the file; 0: not at all."""
    during = [c for c in chat.calls if c.start - SLACK <= s.at <= c.end + SLACK]
    if any(s.by_path.within(c.given) for c in during):
        return PATH
    if not any(start - SLACK <= s.at for start in chat.when(s.by_folder)):
        return 0
    if any(s.by_name.within(c.given) or s.by_name.within(c.output) for c in during):
        return NAME
    named = [start for start in chat.when(s.by_name) if start - SLACK <= s.at]
    if any(a - SLACK <= s.at <= b + SLACK for a, b in turns):
        return TURN if named else FOLDER if s.folder else 0
    return LATER if any(start - SLACK <= s.born for start in named) else 0


def _like(needle: str) -> str:
    inside = json.dumps(needle, ensure_ascii=False)[1:-1]  # as it stands in the stored JSON
    return "%" + re.sub(r"([\\%_])", r"\\\1", inside) + "%"


# what the apps show


_shapes: OrderedDict[tuple[str, int], tuple[int, int] | None] = OrderedDict()


def _shape(path: str, mtime: int) -> tuple[int, int] | None:
    """A picture's width and height as it is shown, from its header."""
    key = (path, mtime)
    if key in _shapes:
        _shapes.move_to_end(key)
        return _shapes[key]
    try:
        with Image.open(path) as im:
            w, h = im.size
            if im.getexif().get(0x0112) in (5, 6, 7, 8):  # stored on its side
                w, h = h, w
        shape = (w, h) if w > 0 and h > 0 else None
    except (OSError, ValueError, SyntaxError, Image.DecompressionBombError):
        shape = None
    _shapes[key] = shape
    while len(_shapes) > 2000:
        _shapes.popitem(last=False)
    return shape


def _peek(path: str) -> str | None:
    """The first words of a text file, for its tile."""
    try:
        with open(path, "rb") as f:
            text = f.read(PEEK_BYTES).decode("utf-8", "ignore")
    except OSError:
        return None
    if "\x00" in text:
        return None
    text = re.sub(r"\A---\n.*?\n---\n", "", text, flags=re.S)  # a Markdown file's front matter
    text = re.sub(r"^#+\s+|[*`]{1,3}|^>\s?|^\s*[|\-:\s]+$", "", text, flags=re.M)
    lines = [re.sub(r"\s+", " ", line).strip() for line in text.splitlines()]
    text = "\n".join(line for line in lines if line)
    return text[:PEEK_CHARS].rstrip() or None


def shown(rows: list[dict[str, Any]], roots: list[Path]) -> list[dict[str, Any]]:
    """The files that are still there, newest first."""
    out = []
    for row in rows:
        real = shared_files.resolve(row["path"], roots)
        if real is None:
            continue
        try:
            info, mtime = shared_files.describe(real), real.stat().st_mtime_ns
        except OSError:
            continue
        info["at"] = max(t for t in (row["named_at"], row["made_at"]) if t).isoformat()
        info["named"] = row["named_at"] is not None
        info["version"] = f"{mtime:x}"
        root = next(r for r in (r.resolve() for r in roots) if real.is_relative_to(r))
        info["folder"] = "" if real.parent == root else str(real.parent.relative_to(root))
        if info["mime"].startswith("image/") and info["mime"] != "image/svg+xml" and (shape := _shape(str(real), mtime)):
            info["width"], info["height"] = shape
        elif TEXT_NAME.search(real.name) and (peek := _peek(str(real))):
            info["peek"] = peek
        out.append(info)
    return out


class Thumbs:
    """Small copies of pictures for the grid, so a screen of large ones does not go to the phone whole. In memory only."""

    def __init__(self) -> None:
        self.kept: OrderedDict[tuple[str, int, int], bytes] = OrderedDict()
        self.bytes = 0
        self.busy = asyncio.Semaphore(2)

    async def get(self, path: Path, width: int) -> bytes | None:
        """WebP, [width] wide at most; None when it is not a picture that can be read."""
        width = max(THUMB_MIN, min(THUMB_MAX, width))
        try:
            st = path.stat()
        except OSError:
            return None
        key = (str(path), st.st_mtime_ns, width)
        async with self.busy:
            if key in self.kept:
                self.kept.move_to_end(key)
                return self.kept[key]
            made = await asyncio.to_thread(self._make, path, width) if st.st_size <= THUMB_SOURCE_MAX else None
            if made is not None:
                self.kept[key] = made
                self.bytes += len(made)
                while self.bytes > THUMB_CACHE_BYTES:
                    self.bytes -= len(self.kept.popitem(last=False)[1])
            return made

    @staticmethod
    def _make(path: Path, width: int) -> bytes | None:
        try:
            with Image.open(path) as im:
                im.draft("RGB", (width * 2, width * 2))
                im = ImageOps.exif_transpose(im)
                im = im.convert("RGBA" if "A" in im.getbands() or "transparency" in im.info else "RGB")
                im.thumbnail((width, width * 4), Image.Resampling.LANCZOS)
                out = io.BytesIO()
                im.save(out, "WEBP", quality=80, method=2)
                return out.getvalue()
        except (OSError, ValueError, SyntaxError, Image.DecompressionBombError) as exc:
            log.info("no small copy of %s: %s", path.name, exc)
            return None


class ChatFiles:
    """The hub's part: `pool`, `settings`, `runtimes` and `get_session` are the hub's."""

    def _files_init(self) -> None:
        self.shelf = Shelf()
        self.thumbs = Thumbs()
        self.files_lock = asyncio.Lock()
        self.file_looks: set[asyncio.Task] = set()

    async def _files_start(self) -> None:
        """The first look only learns what is there."""
        await asyncio.to_thread(self.shelf.look, self.settings.shared)

    def _files_turn_ended(self, session_id: uuid.UUID) -> None:
        async def go() -> None:
            try:
                await self._find_files(session_id, settle=True)
            except Exception:
                log.exception("looking for the files of %s failed", session_id)

        task = asyncio.create_task(go())
        self.file_looks.add(task)
        task.add_done_callback(self.file_looks.discard)

    async def session_files(self, session_id: uuid.UUID) -> dict[str, Any]:
        """Every file of a chat that is still there, newest first (at most MAX_LISTED; `total` counts all)."""
        await self.get_session(session_id)
        rt = self.runtimes.get(session_id)
        await self._find_files(session_id, settle=not (rt and rt.running))
        rows = await self.pool.fetch(
            """select path, named_at, made_at from session_files where session_id = $1
               order by greatest(named_at, made_at) desc, path""", session_id)
        files = await asyncio.to_thread(shown, [dict(r) for r in rows], self.settings.shared)
        return {"files": files[:MAX_LISTED], "total": len(files)}

    async def _find_files(self, session_id: uuid.UUID, *, settle: bool) -> None:
        """Look for what the chat named and made since the last look. [settle]: it is not working now, so what is judged
        here stays judged; while it works, a later call may still name a file."""
        async with self.files_lock:
            chat = await self.pool.fetchrow("select created_at, files_at from sessions where id = $1", session_id)
            if chat is None:
                return
            now = datetime.now(UTC)
            since = chat["files_at"] or chat["created_at"]
            shelf = await asyncio.to_thread(self.shelf.look, self.settings.shared)
            named = await self._named_files(session_id, since)
            made = await self._made_files(session_id, since.timestamp(), shelf)
            async with self.pool.acquire() as conn, conn.transaction():
                # The chat may have been deleted meanwhile.
                if await conn.fetchval("select 1 from sessions where id = $1 for key share", session_id) is None:
                    return
                await conn.executemany(
                    """insert into session_files (session_id, path, named_at) values ($1, $2, $3)
                       on conflict (session_id, path) do update set named_at = greatest(session_files.named_at, excluded.named_at)""",
                    [(session_id, path, at) for path, at in named.items()])
                await conn.executemany(
                    """insert into session_files (session_id, path, made_at) values ($1, $2, $3)
                       on conflict (session_id, path) do update set made_at = greatest(session_files.made_at, excluded.made_at)""",
                    [(session_id, s.path, datetime.fromtimestamp(s.at, UTC)) for s in made])
                if settle:
                    await conn.execute("update sessions set files_at = $2 where id = $1", session_id, now)

    async def _named_files(self, session_id: uuid.UUID, since: datetime) -> dict[str, datetime]:
        """Files the replies name, in every message of a turn (the chat itself shows only those of its last one)."""
        rows = await self.pool.fetch(
            """select string_agg(payload->>'text', '' order by seq) as text, max(created_at) as at from events
               where session_id = $1 and kind = 'text' and payload->>'role' = 'assistant' and created_at >= $2
               group by payload->>'message_id' order by max(seq)""", session_id, since)
        roots = self.settings.shared

        def find() -> dict[str, datetime]:
            return {f["path"]: r["at"] for r in rows for f in shared_files.mentioned(r["text"], roots, limit=None)}

        return await asyncio.to_thread(find) if rows else {}

    async def _made_files(self, session_id: uuid.UUID, since: float, shelf: dict[str, Entry]) -> list[Suspect]:
        changed = [Suspect.of(path, e) for path, e in shelf.items() if e.at >= since]
        if not changed:
            return []
        turns = await self._turns([session_id], changed)
        own = turns.get(session_id, [])
        # Only what changed while the chat worked, or in the day after (something it left running).
        near = [s for s in changed if any(a - SLACK <= s.at <= b + LEFT_RUNNING for a, b in own)]
        near = sorted(near, key=lambda s: s.at)[-MAX_JUDGED:]
        mine = await self._judge(near, {session_id: own})
        claimed = [s for s in near if mine.get((session_id, s.path))]
        # PATH needs no second opinion: the chat's own call named the file as it was written.
        open_ = [s for s in claimed if mine[(session_id, s.path)] < PATH]
        if not open_:
            return claimed
        others = {i: t for i, t in (await self._turns(None, open_)).items() if i != session_id
                  and any(a - SLACK <= s.at <= b + SLACK for a, b in t for s in open_)}
        theirs: dict[str, int] = {}
        for (_, path), rank in (await self._judge(open_, others, others=True)).items():
            theirs[path] = max(theirs.get(path, 0), rank)

        def keeps(s: Suspect) -> bool:
            own_rank, other = mine[(session_id, s.path)], theirs.get(s.path, 0)
            return own_rank > other or (own_rank == other and own_rank >= NAME)  # both named it as it was written

        return [s for s in claimed if keeps(s)]

    async def _turns(self, sessions: list[uuid.UUID] | None, suspects: list[Suspect]) -> dict[uuid.UUID, list[tuple[float, float]]]:
        """When these chats (None: any chat) worked, around the times the files changed."""
        first, last = min(s.at for s in suspects) - LEFT_RUNNING, max(s.at for s in suspects) + LONGEST_TURN
        marks = await self.pool.fetch(
            """select session_id, kind, created_at from events where kind in ('turn_start', 'turn_end')
               and ($1::uuid[] is null or session_id = any($1)) and created_at between $2 and $3 order by seq""",
            sessions, datetime.fromtimestamp(first - LONGEST_TURN, UTC), datetime.fromtimestamp(last, UTC))
        now, turns = time.time(), {}
        for m in marks:
            of, at = turns.setdefault(m["session_id"], []), m["created_at"].timestamp()
            if m["kind"] == "turn_start":
                of.append((at, now if self._works(m["session_id"]) else at))
            elif of:
                of[-1] = (of[-1][0], at)
        return turns

    def _works(self, session_id: uuid.UUID) -> bool:
        rt = self.runtimes.get(session_id)
        return bool(rt and rt.running)

    async def _judge(self, suspects: list[Suspect], turns: dict[uuid.UUID, list[tuple[float, float]]], *, others: bool = False) -> dict[tuple[uuid.UUID, str], int]:
        """The evidence for each file in each of the chats, where there is any."""
        if not suspects or not turns:
            return {}
        first, last = min(s.at for s in suspects) - LOOK_BACK, max(s.at for s in suspects) + LONGEST_TURN
        # A chat's own calls are read whole: with many files that is far quicker than the database's own search.
        only = None if not others else sorted({_like(n) for s in suspects for n in (s.name, s.folder or f"{s.root}/")})
        rows = await self.pool.fetch(
            """select session_id, created_at, payload::text as payload from events
               where session_id = any($1) and kind = 'tool' and created_at between $2 and $3
               and ($4::text[] is null or payload::text like any($4)) order by seq""",
            list(turns), datetime.fromtimestamp(first, UTC), datetime.fromtimestamp(last, UTC), only)
        working = {i for i in turns if self._works(i)}
        return await asyncio.to_thread(_weigh, suspects, rows, turns, working) if rows else {}


def _weigh(suspects: list[Suspect], rows: list[Any], turns: dict[uuid.UUID, list[tuple[float, float]]], working: set[uuid.UUID]) -> dict[tuple[uuid.UUID, str], int]:
    now = time.time()
    latest: dict[tuple[uuid.UUID, str], tuple[float, float, dict[str, Any]]] = {}
    for r in rows:
        payload = json.loads(r["payload"])
        key, at = (r["session_id"], payload.get("tool_call_id") or ""), r["created_at"].timestamp()
        latest[key] = (latest[key][0] if key in latest else at, at, payload)
    calls: dict[uuid.UUID, list[Call]] = {}
    for (session, _), (first, last, p) in latest.items():
        start = p["started"] / 1000 if isinstance(p.get("started"), (int, float)) else first
        if p.get("status") in ("completed", "failed"):
            end = start + p["ms"] / 1000 if isinstance(p.get("ms"), (int, float)) else last
        else:
            end = now if session in working else last
        given = "\n".join([str(p.get("title") or ""), str(p.get("input") or ""),
                           *(f"{d.get('path')}\n{d.get('patch')}" for d in p.get("diffs") or [] if isinstance(d, dict))])
        calls.setdefault(session, []).append(Call(session, start, end, given, str(p.get("output") or "")))
    out: dict[tuple[uuid.UUID, str], int] = {}
    for session, of in calls.items():
        chat = Calls(of)
        for s in suspects:
            if rank := evidence(s, chat, turns.get(session, [])):
                out[(session, s.path)] = rank
    return out
