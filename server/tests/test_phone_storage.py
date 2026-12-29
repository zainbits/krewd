"""Exercise the paired API and the one-use file queue with temporary storage."""
import asyncio
import hashlib
import uuid
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest

from krewd_server import tls
from krewd_server.phone import PhoneError
from krewd_server.phone_storage import PhoneStorage, StorageCommand, relative
from test_phone import DATABASE_URL, FakeKey, FakePhone, SETUP, hub, lan, local, pair, served  # noqa: F401


@pytest.mark.parametrize("path", ["/tmp", "..", "a/../b", "a//b", "a/.", "a\\b", "Android/data", "ANDROID", ""])
def test_relative_only(path):
    with pytest.raises(PhoneError):
        relative(path)


async def test_transfer_checks_source_and_claim(tmp_path):
    folder = tmp_path / "shared"
    folder.mkdir()
    outside = tmp_path / "private"
    outside.write_bytes(b"private")
    (folder / "link").symlink_to(outside)
    storage = PhoneStorage(SimpleNamespace(settings=SimpleNamespace(shared=[folder]), emit=AsyncMock()))
    phone, sid = uuid.uuid4(), uuid.uuid4()
    storage.register(phone, True)
    with pytest.raises(PhoneError):
        await storage.run(StorageCommand(op="put", source=str(folder / "link"), path="out"), sid)
    file = folder / "example"
    file.write_bytes(b"abc")
    ready = asyncio.Event()
    storage.hub.emit.side_effect = lambda *_: ready.set()
    body = StorageCommand(op="put", source=str(file), path="Documents/example")
    task = asyncio.create_task(storage.run(body, sid))
    await asyncio.wait_for(ready.wait(), 3)
    job = storage.job["id"]
    storage.hub.emit.assert_awaited_once_with(sid, "storage_request", {"id": str(job)})
    with pytest.raises(PhoneError):
        storage.claim(uuid.uuid4(), job)
    with pytest.raises(PhoneError):
        await storage.run(StorageCommand(op="list", path=""), sid)
    cmd = storage.claim(phone, job)
    assert cmd["size"] == 3 and cmd["sha256"] == hashlib.sha256(b"abc").hexdigest()
    with pytest.raises(PhoneError):
        storage.claim(phone, job)
    storage.register(phone, False)
    with pytest.raises(PhoneError):
        await task
    with pytest.raises(PhoneError):
        storage.complete(phone, job, {})


@pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")
async def test_only_local_commands_and_paired_receiver(hub, served):
    app, _ = served
    pin = tls.pin(hub.settings.tls_cert)
    async with lan(app, SETUP) as c:
        session = (await pair(c, FakePhone(), FakeKey(), pin, first=True, name="Phone")).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("files", "fake")
    path = "/api/phone/storage"
    body = {"op": "list", "path": "", "session_id": chat["id"]}
    async with local(app, token) as agent, lan(app, session) as phone:
        assert (await agent.post(path + "/register?enabled=true")).status_code == 403
        assert (await agent.post(path + "/command", json=body)).status_code == 409
        assert (await phone.post(path + "/register?enabled=true")).is_success
        assert (await phone.post(path + "/command", json=body)).status_code == 403
        request = asyncio.create_task(agent.post(path + "/command", json=body))
        async with asyncio.timeout(4):
            while True:
                events = await hub.events(0, uuid.UUID(chat["id"]))
                if ids := [e["payload"]["id"] for e in events if e["kind"] == "storage_request"]:
                    break
                await asyncio.sleep(0.02)
        job = path + "/" + ids[0]
        assert (await agent.post(job + "/claim")).status_code == 403
        assert (await phone.post(job + "/claim")).json()["op"] == "list"
        assert (await phone.post(job + "/claim")).status_code == 409
        result = {"ok": True, "text": "Documents"}
        assert (await phone.post(job + "/result", json=result)).is_success
        assert (await request).json() == result
        assert (await phone.post(job + "/claim")).status_code == 404
