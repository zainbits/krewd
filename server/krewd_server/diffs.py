"""File changes from ACP tool calls, kept as unified hunks the apps colour.

An ACP agent reports an edit as `{"type": "diff", "path", "oldText", "newText"}` items in a tool call's content.
What the two texts hold differs by agent and by moment:

- the two sides of one hunk, context lines included (Claude Code once the edit ran, with the hunk's first line in
  `locations`; Codex, without line numbers);
- only the replaced text and its replacement (Claude Code before the edit runs);
- a whole file: `oldText` null for a new file, or both sides of an overwrite.

Krewd turns each item into hunks of ` `, `-` and `+` lines under a header: `@@ -12,7 +12,9 @@` when it knows where
the hunk is in the file, a bare `@@ @@` when it does not. The apps never diff anything: they read these lines.
Line numbers the agent did not send are looked up in the file itself ([locate]), which works because Krewd runs on
the machine the agents edit.

Everything is bounded: a change is diffed only up to [MAX_INPUT_LINES], and one tool call keeps at most
[MAX_LINES] lines and [MAX_CHARS] characters of patch (the rest is counted in `cut`), because every copy of a tool
call is a row in `events`.
"""

from __future__ import annotations

import os
import re
from dataclasses import dataclass, field
from difflib import SequenceMatcher
from typing import Any

MAX_LINES = 1200  # patch lines one tool call keeps
MAX_CHARS = 60_000  # and characters
MAX_INPUT_LINES = 6000  # old + new lines of one item that are still diffed (difflib is quadratic at worst)
MAX_LINE_CHARS = 2000  # a longer line (minified code) is cut: the apps would not colour or show it whole anyway
LOCATE_MAX_BYTES = 1_000_000  # files bigger than this are not read for line numbers
CONTEXT = 3

_HEADER = re.compile(r"^@@(?: -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))?)? @@")


@dataclass
class Hunk:
    rows: list[tuple[str, str]] = field(default_factory=list)  # (sign, text), sign one of " ", "-", "+"
    old_start: int | None = None
    new_start: int | None = None

    def count(self, signs: str) -> int:
        return sum(1 for sign, _ in self.rows if sign in signs)

    def header(self) -> str:
        if self.old_start is None or self.new_start is None:
            return "@@ @@"
        return f"@@ -{self.old_start},{self.count(' -')} +{self.new_start},{self.count(' +')} @@"


def _lines(text: str | None) -> list[str]:
    if not text:
        return []
    lines = text.split("\n")
    if lines[-1] == "":  # the text ended with a line break
        lines.pop()
    return [line.rstrip("\r")[:MAX_LINE_CHARS] for line in lines]


def _hunks(old: list[str], new: list[str], old_base: int | None, new_base: int | None) -> list[Hunk]:
    """The changed parts of old -> new with [CONTEXT] lines around them. A base is the file line of the first line
    of that side (None: unknown)."""
    if not old:
        rows = [("+", line) for line in new]
        return [Hunk(rows, old_base, new_base)] if rows else []
    if not new:
        return [Hunk([("-", line) for line in old], old_base, new_base)]
    found: list[Hunk] = []
    for group in SequenceMatcher(None, old, new, autojunk=False).get_grouped_opcodes(CONTEXT):
        hunk = Hunk(
            old_start=None if old_base is None else old_base + group[0][1],
            new_start=None if new_base is None else new_base + group[0][3],
        )
        for tag, a1, a2, b1, b2 in group:
            if tag == "equal":
                hunk.rows += [(" ", line) for line in old[a1:a2]]
                continue
            hunk.rows += [("-", line) for line in old[a1:a2]]
            hunk.rows += [("+", line) for line in new[b1:b2]]
        found.append(hunk)
    return found


def parse(patch: str) -> list[Hunk]:
    hunks: list[Hunk] = []
    for line in patch.split("\n") if patch else []:
        if line.startswith("@@"):
            m = _HEADER.match(line)
            numbered = m is not None and m.group(1) is not None
            hunks.append(Hunk(old_start=int(m.group(1)) if numbered else None, new_start=int(m.group(3)) if numbered else None))
        elif hunks and line[:1] in (" ", "-", "+"):
            hunks[-1].rows.append((line[0], line[1:]))
    return hunks


def render(hunks: list[Hunk]) -> str:
    out: list[str] = []
    for hunk in hunks:
        out.append(hunk.header())
        out += [sign + text for sign, text in hunk.rows]
    return "\n".join(out)


def build(content: list[dict[str, Any]] | None, locations: list[dict[str, Any]] | None = None) -> list[dict[str, Any]]:
    """The file changes in a tool call's ACP content, one entry per file in the order they appear:
    `{"path", "patch", "adds", "dels"}` plus `op` ("add" or "delete") for a whole file, `cut` (patch lines left out
    for size) and `big` (too large to diff; no patch)."""
    items = [i for i in content or [] if isinstance(i, dict) and i.get("type") == "diff" and isinstance(i.get("path"), str)]
    if not items:
        return []
    # A line per hunk (Claude Code): `locations` then names the file once per diff item, in the same order.
    lines_by_path: dict[str, list[int]] = {}
    for loc in locations or []:
        if isinstance(loc, dict) and isinstance(loc.get("path"), str) and isinstance(loc.get("line"), int) and loc["line"] > 0:
            lines_by_path.setdefault(loc["path"], []).append(loc["line"])
    per_path: dict[str, int] = {}
    for item in items:
        per_path[item["path"]] = per_path.get(item["path"], 0) + 1

    entries: dict[str, dict[str, Any]] = {}
    hunks_of: dict[str, list[Hunk]] = {}
    seen: dict[str, int] = {}
    for item in items:
        path = item["path"]
        entry = entries.setdefault(path, {"path": path, "patch": "", "adds": 0, "dels": 0})
        hunks = hunks_of.setdefault(path, [])
        nth = seen.get(path, 0)
        seen[path] = nth + 1
        old_text, new_text = item.get("oldText"), item.get("newText")
        old = _lines(old_text if isinstance(old_text, str) else None)
        new = _lines(new_text if isinstance(new_text, str) else None)
        meta = item.get("_meta") if isinstance(item.get("_meta"), dict) else {}
        kind = meta.get("kind")
        if old_text is None or kind == "add":
            entry["op"] = "add"
            old, old_base, new_base = [], 1, 1
        elif kind == "delete":
            entry["op"] = "delete"
            new, old_base, new_base = [], 1, 1
        else:
            lines = lines_by_path.get(path, [])
            if len(lines) == per_path[path]:
                new_base = lines[nth]
                # Hunks of one edit come in file order: lines added or removed above shift the old side.
                old_base = new_base - sum(h.count("+") - h.count("-") for h in hunks)
                if old_base < 1:
                    old_base = new_base = None
            else:
                old_base = new_base = None
        if old and new and len(old) + len(new) > MAX_INPUT_LINES:
            entry["big"] = True
            continue
        hunks += _hunks(old, new, old_base, new_base)

    lines_left, chars_left = MAX_LINES, MAX_CHARS
    result: list[dict[str, Any]] = []
    for path, entry in entries.items():
        hunks = hunks_of[path]
        entry["adds"] = sum(h.count("+") for h in hunks)
        entry["dels"] = sum(h.count("-") for h in hunks)
        if not hunks and "op" not in entry and not entry.get("big"):
            continue  # nothing changed in this file (a rename alone)
        kept: list[Hunk] = []
        cut = 0
        for hunk in hunks:
            room = Hunk(old_start=hunk.old_start, new_start=hunk.new_start)
            for sign, text in hunk.rows:
                if lines_left > 0 and chars_left >= len(text) + 2:
                    room.rows.append((sign, text))
                    lines_left -= 1
                    chars_left -= len(text) + 2
                else:
                    lines_left = 0  # once something is left out, everything after it is
                    cut += 1
            if room.rows:
                kept.append(room)
        entry["patch"] = render(kept)
        if cut:
            entry["cut"] = cut
        result.append(entry)
    return result


def unnumbered(entries: list[dict[str, Any]] | None) -> bool:
    return any("@@ @@" in (e.get("patch") or "") for e in entries or [])


def _read_lines(path: str) -> list[str] | None:
    try:
        if not os.path.isabs(path) or not os.path.isfile(path) or os.path.getsize(path) > LOCATE_MAX_BYTES:
            return None
        with open(path, "rb") as f:
            data = f.read(LOCATE_MAX_BYTES + 1)
    except OSError:
        return None
    if len(data) > LOCATE_MAX_BYTES or b"\0" in data[:8192]:
        return None
    return _lines(data.decode("utf-8", errors="replace"))


def _find_once(lines: list[str], block: list[str]) -> int | None:
    """Where [block] is in [lines], if it is there exactly once."""
    found: int | None = None
    first, size = block[0], len(block)
    for i in range(len(lines) - size + 1):
        if lines[i] == first and lines[i : i + size] == block:
            if found is not None:
                return None
            found = i
    return found


def locate(entries: list[dict[str, Any]], side: str) -> list[dict[str, Any]]:
    """Fill in the line numbers of hunks that have none by finding them in the file: their new lines once the edit
    is done ([side] "new"), their old lines before it runs ("old", for an approval). A hunk that is not there
    exactly once stays without numbers. Reads files, so call it off the event loop."""
    out: list[dict[str, Any]] = []
    for entry in entries:
        if "@@ @@" not in (entry.get("patch") or ""):
            out.append(entry)
            continue
        hunks = parse(entry["patch"])
        lines = _read_lines(entry["path"])
        shift = 0  # lines added minus removed by the hunks above
        for hunk in hunks:
            if lines is not None and hunk.new_start is None:
                block = [text[:MAX_LINE_CHARS] for sign, text in hunk.rows if sign in (" +" if side == "new" else " -")]
                at = _find_once(lines, block) if block else None
                if at is not None:
                    if side == "new":
                        hunk.new_start, hunk.old_start = at + 1, max(1, at + 1 - shift)
                    else:
                        hunk.old_start, hunk.new_start = at + 1, max(1, at + 1 + shift)
            shift += hunk.count("+") - hunk.count("-")
        out.append({**entry, "patch": render(hunks)})
    return out


def trim(entries: list[dict[str, Any]], keep_chars: int) -> tuple[list[dict[str, Any]], bool]:
    """Drop the patches longer than [keep_chars] (a chat's Trim): the file and its counts stay."""
    changed = False
    out: list[dict[str, Any]] = []
    for entry in entries:
        patch = entry.get("patch") or ""
        if len(patch) > keep_chars:
            entry = {**entry, "patch": "", "trimmed": True}
            entry.pop("cut", None)
            changed = True
        out.append(entry)
    return out, changed
