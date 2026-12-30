"""Manual cleanup of managed chat outputs. Never infer deletion rights from a reply or a tool call."""

import asyncio
import hashlib
import os
import stat
import time
import uuid
from pathlib import Path

from .chat_files import MAX_SCAN, SKIP_DIRS, listable

LIMIT = 500


def root_for(settings) -> Path | None:
    root = settings.workdir / "outputs"
    return root if root in settings.shared else None


def _raise(error):
    raise error


def scan(root: Path, days: int, selected: set[str] | None = None) -> dict:
    """Recompute each version inside the directory being visited. Never accept a path from a client."""
    now = time.time_ns()
    cutoff = now - days * 86400_000_000_000
    files = []
    removed = failed = total = visited = 0
    more = False
    try:
        base = os.open(root, os.O_DIRECTORY | os.O_NOFOLLOW)
    except FileNotFoundError:
        return {"files": [], "more": False, "deleted": 0, "failed": 0, "bytes": 0}
    try:
        device = os.fstat(base).st_dev
        if not os.path.exists(root / "chats"):
            return {"files": [], "more": False, "deleted": 0, "failed": 0, "bytes": 0}
        for folder, dirs, names, fd in os.fwalk("chats", dir_fd=base, follow_symlinks=False, onerror=_raise):
            parts = Path(folder).parts
            if os.fstat(fd).st_dev != device or ".git" in dirs or ".git" in names:
                dirs.clear()
                continue
            if len(parts) == 1:
                dirs[:] = [d for d in dirs if _chat_id(d)]
                continue
            dirs[:] = [d for d in dirs if not d.startswith(".") and d.lower() not in SKIP_DIRS]
            for name in names:
                visited += 1
                if visited > MAX_SCAN:
                    more = True
                    break
                if not listable(name):
                    continue
                try:
                    st = os.stat(name, dir_fd=fd, follow_symlinks=False)
                except FileNotFoundError:
                    continue
                if not stat.S_ISREG(st.st_mode) or st.st_nlink != 1 or st.st_mtime_ns >= cutoff:
                    continue
                version = (days, folder, name, st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns)
                key = hashlib.sha256(repr(version).encode()).hexdigest()
                if selected is None:
                    files.append(dict(key=key, chat=parts[1], name=str(Path(*parts[2:], name)),
                                      bytes=st.st_size, age=(now - st.st_mtime_ns) // 86400_000_000_000))
                elif key in selected:
                    try:
                        os.unlink(name, dir_fd=fd)
                    except OSError:
                        failed += 1
                    else:
                        removed += 1
                        total += st.st_size
            if more:
                break
    finally:
        os.close(base)
    files.sort(key=lambda f: (-f["bytes"], f["chat"], f["name"]))
    return dict(files=files[:LIMIT], more=more or len(files) > LIMIT, deleted=removed, failed=failed, bytes=total)


def _chat_id(name: str) -> bool:
    try:
        return str(uuid.UUID(name)) == name
    except ValueError:
        return False


async def report(hub, days: int, selected: set[str] | None = None) -> dict:
    root = root_for(hub.settings)
    if root is None:
        return {"enabled": False, "files": [], "more": False, "deleted": 0, "bytes": 0, "failed": 0}
    async with hub.files_lock:
        result = await asyncio.to_thread(scan, root, days, selected)
    ids = {uuid.UUID(f["chat"]) for f in result["files"]}
    if ids:
        rows = await hub.pool.fetch("select id, title from sessions where id = any($1::uuid[])", list(ids))
        titles = {str(r["id"]): r["title"] or "Untitled" for r in rows}
        for f in result["files"]:
            f["title"] = titles.get(f["chat"], "Deleted chat") + " · " + f["chat"][:8]
    return {"enabled": True, **result}
