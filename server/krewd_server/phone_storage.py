"""Paired file commands and their owner-facing chat history."""
from __future__ import annotations

import asyncio
import hashlib
import logging
import uuid
from pathlib import Path
from typing import Literal

from pydantic import BaseModel, Field

from . import files
from .phone import PhoneError


class StorageCommand(BaseModel):
    op: Literal["list", "mkdir", "move", "put"]
    path: str = Field(max_length=2048)
    source: str | None = Field(default=None, max_length=4096)
    offset: int = Field(default=0, ge=0, le=1_000_000)
    session_id: uuid.UUID | None = None
    agent_session: str | None = Field(default=None, max_length=200)


class StorageResult(BaseModel):
    ok: bool
    text: str = Field(max_length=100_000)


def relative(path: str, root: bool = False) -> str:
    if root and path in ("", "."):
        return ""
    parts = path.split("/")
    if any(p in ("", ".", "..") or "\\" in p or "\x00" in p for p in parts) or parts[0].casefold() == "android":
        raise PhoneError("Use a shared-storage relative path outside Android, e.g. Documents/Models", 422)
    return path


def describe(path: Path) -> dict:
    with path.open("rb") as f:
        return {"size": path.stat().st_size, "sha256": hashlib.file_digest(f, "sha256").hexdigest()}


log = logging.getLogger(__name__)

ACTIONS = {
    "put": ("Saving", "Saved and verified"),
    "move": ("Moving", "Moved"),
    "mkdir": ("Preparing folder", "Folder ready"),
}


class PhoneStorage:
    def __init__(self, hub):
        self.hub = hub
        self.device = None
        self.job = None

    def register(self, device, enabled):
        if enabled and self.device not in (None, device):
            raise PhoneError("Disable file management on the other phone first")
        if enabled or self.device == device:
            self.device = device if enabled else None
        if self.job and self.job["device"] != self.device and not self.job["answer"].done():
            self.job["claimed"].set()
            self.job["answer"].set_exception(PhoneError("Phone storage disconnected"))

    def current(self, device, job_id):
        if not self.job or self.job["id"] != job_id or self.job["device"] != device or device != self.device:
            raise PhoneError("No matching file request", 404)
        return self.job

    def claim(self, device, job_id):
        job = self.current(device, job_id)
        if job["claimed"].is_set():
            raise PhoneError("Already claimed")
        job["claimed"].set()
        return job["command"]

    def complete(self, device, job_id, result):
        job = self.current(device, job_id)
        if not job["claimed"].is_set() or job["answer"].done():
            raise PhoneError("File request is not running")
        job["answer"].set_result(result)

    async def run(self, body: StorageCommand, sid):
        device = self.device
        if not device:
            raise PhoneError("Open Krewd on the phone and enable Settings > Phone storage")
        command = {"op": body.op, "path": relative(body.path, body.op == "list"), "offset": body.offset}
        if body.op == "move":
            command["source"] = relative(body.source or "")
        if body.op == "put":
            real = files.resolve(body.source or "", self.hub.settings.shared)
            if not real:
                raise PhoneError("Source must be a file in a Krewd shared folder", 422)
            command.update(source=str(real), **await asyncio.to_thread(describe, real))
        if self.job or device != self.device:
            raise PhoneError("Phone storage busy or disconnected")
        job_id = uuid.uuid4()
        answer = asyncio.get_running_loop().create_future()
        claimed = asyncio.Event()
        self.job = {"id": job_id, "device": device, "command": command, "answer": answer, "claimed": claimed}
        # Keep read-only checks silent. Only a phone destination and a short status belong in
        # history. Never include directory listings, server paths, checksums or raw device errors.
        activity = {"id": str(job_id), "path": command["path"], "op": body.op}
        state, label = "failed", "Unconfirmed · Check the destination"
        try:
            if body.op in ACTIONS:
                await self.hub.emit(sid, "storage_activity", {**activity, "state": "running", "label": ACTIONS[body.op][0]})
            await self.hub.emit(sid, "storage_request", {"id": str(job_id)})
            await asyncio.wait_for(claimed.wait(), 20)
            result = await asyncio.wait_for(answer, 900)
            if body.op in ACTIONS:
                if result["ok"]:
                    state, label = "done", ACTIONS[body.op][1]
                else:
                    label = {
                        "Destination already exists": "Skipped · Already exists",
                        "Not enough free space": "Insufficient space",
                        "Transfer verification failed": "Verification failed",
                        "Storage access turned off": "Storage access turned off",
                    }.get(result["text"], "Failed · Check phone storage")
            return result
        except TimeoutError:
            raise PhoneError("Phone did not confirm. Open Krewd and check the destination before retrying.", 504) from None
        finally:
            try:
                if body.op in ACTIONS:
                    await self.hub.emit(sid, "storage_activity", {**activity, "state": state, "label": label})
            except Exception:
                # A completed move must never look like a failed command just because history failed.
                log.exception("Could not record phone storage result for %s", job_id)
            finally:
                self.job = None
                if not answer.done():
                    answer.cancel()
