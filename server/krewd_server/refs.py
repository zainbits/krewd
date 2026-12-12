"""References placed inside a message's text: the owner's attached files and @ chats, where they put them.

A message's text may hold `[[file:N]]` and `[[chat:N]]`: the N-th (from 0) of that message's own `attachments` or
`chats`. The apps show each as a picture, file or chat chip in the line; the agent reads the file's path or the
chat's title and id in its place, so "compare with [picture] and do it like this" reads as one sentence. Anything
not placed in the text is listed after it, as before.
"""

from __future__ import annotations

import re
from typing import Any

REF = re.compile(r"\[\[(file|chat):(\d{1,3})\]\]")


def remap(text: str, files: int, chats: dict[int, int]) -> str:
    """The text as stored: file refs past the [files] sent and chat refs to chats that were dropped (unknown, this
    chat itself, a repeat) are taken out; [chats] maps each sent chat's index to its index in the kept list."""

    def one(m: re.Match[str]) -> str:
        kind, n = m.group(1), int(m.group(2))
        if kind == "file":
            return m.group(0) if n < files else ""
        return f"[[chat:{chats[n]}]]" if n in chats else ""

    return REF.sub(one, text)


def shift_chats(text: str, by: int) -> str:
    """The text for a chat list that got [by] chats in front of the owner's (a side session's parent)."""
    return REF.sub(lambda m: f"[[chat:{int(m.group(2)) + by}]]" if m.group(1) == "chat" else m.group(0), text)


def _swap(text: str, files: list[dict[str, Any]] | None, chats: list[dict[str, Any]] | None, file, chat) -> str:
    files, chats = files or [], chats or []

    def one(m: re.Match[str]) -> str:
        kind, n = m.group(1), int(m.group(2))
        items = files if kind == "file" else chats
        if n >= len(items):
            return m.group(0)
        return file(items[n]) if kind == "file" else chat(items[n])

    return REF.sub(one, text)


def inline(text: str, files: list[dict[str, Any]] | None, chats: list[dict[str, Any]] | None) -> str:
    """As the agent reads it: a file's path, a chat's title and id, each where the owner put it."""
    return _swap(text, files, chats, lambda f: str(f.get("path") or f.get("name") or ""),
                 lambda c: f"\"{c.get('title') or 'Untitled'}\" (chat id {c.get('id')})")


def plain(text: str, files: list[dict[str, Any]] | None, chats: list[dict[str, Any]] | None) -> str:
    """For a preview line or a title: names in place of the refs."""
    return _swap(text, files, chats, lambda f: str(f.get("name") or "file"), lambda c: str(c.get("title") or "chat"))


def strip(text: str) -> str:
    """The text without its refs (before the files have names, such as a new chat's title)."""
    return re.sub(r"[ \t]{2,}", " ", REF.sub("", text)).strip()
