"""The owner's passkeys, phones and browsers, sessions, fingerprint checks, app settings and sign-in requests."""

from __future__ import annotations

import asyncio
import base64
import dataclasses
import json
import os
import sys
import uuid
from pathlib import Path

import httpx
import pytest
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

import krewd_server.api as api_module
import krewd_server.browsers as browsers_module
from krewd_server import db, passkeys, tls
from krewd_server.__main__ import tls_marked
from krewd_server.api import create_app
from krewd_server.config import Engine, Settings, load_env_file
from krewd_server.hub import Hub
from krewd_server.security import (challenge_param, device_message, key_digest, pair_payload, presence_message,
                                   register_challenge)

load_env_file()
DATABASE_URL = os.environ.get("KREWD_TEST_DATABASE_URL")
pytestmark = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")
FAKE = Path(__file__).with_name("fake_agent.py")
SETUP = "setup-token"


def b64(data: bytes) -> str:
    return base64.b64encode(data).decode()


# owner passkeys

RP_ID = "owner.example.com"
CERT = "7d4f9ce39a3ba7d14e972ffd7483192f0182dfb5ec6782522d913ba9ee44ddac"


def _cbor(v) -> bytes:
    def head(major: int, n: int) -> bytes:
        if n < 24:
            return bytes([major << 5 | n])
        for info, size in ((24, 1), (25, 2), (26, 4)):
            if n < 1 << (8 * size):
                return bytes([major << 5 | info]) + n.to_bytes(size, "big")
        raise ValueError
    if isinstance(v, int):
        return head(0, v) if v >= 0 else head(1, -1 - v)
    if isinstance(v, bytes):
        return head(2, len(v)) + v
    if isinstance(v, str):
        return head(3, len(v.encode())) + v.encode()
    if isinstance(v, dict):
        return head(5, len(v)) + b"".join(_cbor(k) + _cbor(x) for k, x in v.items())
    raise TypeError(v)


class FakePasskey:
    """A phone passkey as Android's Credential Manager answers for the Krewd app (origin = its signing certificate)."""

    def __init__(self, rp_id: str = RP_ID, cert: str = CERT) -> None:
        self.private = ec.generate_private_key(ec.SECP256R1())
        self.id = os.urandom(16)
        self.rp_hash = __import__("hashlib").sha256(rp_id.encode()).digest()
        self.origin = passkeys.apk_origin(cert)

    def client_data(self, kind: str, challenge: bytes) -> bytes:
        return json.dumps({"type": kind, "challenge": passkeys.b64url(challenge), "origin": self.origin}).encode()

    def registration(self, nonce: str) -> dict:
        nums = self.private.public_key().public_numbers()
        cose = _cbor({1: 2, 3: -7, -1: 1, -2: nums.x.to_bytes(32, "big"), -3: nums.y.to_bytes(32, "big")})
        auth = self.rp_hash + bytes([0x45]) + (0).to_bytes(4, "big") + bytes(16) + len(self.id).to_bytes(2, "big") + self.id + cose
        att = _cbor({"fmt": "none", "attStmt": {}, "authData": auth})
        return {"client_data": b64(self.client_data("webauthn.create", register_challenge(nonce))), "attestation_object": b64(att)}

    def sign(self, challenge: bytes) -> dict:
        auth = self.rp_hash + bytes([0x05]) + (0).to_bytes(4, "big")  # Google Password Manager keeps the counter at 0
        cd = self.client_data("webauthn.get", challenge)
        sig = self.private.sign(auth + __import__("hashlib").sha256(cd).digest(), ec.ECDSA(hashes.SHA256()))
        return {"credential_id": passkeys.b64url(self.id), "client_data": b64(cd), "authenticator_data": b64(auth), "signature": b64(sig)}


class FakeKey(FakePasskey):
    """A passkey on a security key (YubiKey): its counter goes up with every signature."""

    def __init__(self) -> None:
        super().__init__()
        self.counter = 0

    def sign(self, challenge: bytes) -> dict:
        self.counter += 1
        auth = self.rp_hash + bytes([0x05]) + self.counter.to_bytes(4, "big")
        cd = self.client_data("webauthn.get", challenge)
        sig = self.private.sign(auth + __import__("hashlib").sha256(cd).digest(), ec.ECDSA(hashes.SHA256()))
        return {"credential_id": passkeys.b64url(self.id), "client_data": b64(cd), "authenticator_data": b64(auth), "signature": b64(sig)}


class FakePhone:
    def __init__(self) -> None:
        self.id = str(uuid.uuid4())
        self.device = ec.generate_private_key(ec.SECP256R1())
        self.presence = ec.generate_private_key(ec.SECP256R1())

    @staticmethod
    def spki(key) -> bytes:
        return key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)

    def sign(self, key, message: bytes) -> str:
        return b64(key.sign(message, ec.ECDSA(hashes.SHA256())))


class FakeBrowser:
    def __init__(self, port: int) -> None:
        self.port = port
        self.url = "https://login.example.com/signin"
        self.filled: list = []

    async def tabs(self):
        return [{"id": "tab1", "url": self.url, "title": "Sign in"}]

    async def page_url(self, target_id: str) -> str:
        return self.url

    async def fill_secret(self, target_id, fields, submit):
        self.filled.append((fields, submit))
        self.url = "https://login.example.com/home"

    async def close(self):
        pass

    async def watch(self, on_activity, on_connect=None, on_closed=None):
        pass


@pytest.fixture
async def hub(tmp_path, monkeypatch):
    monkeypatch.setattr(browsers_module, "Browser", FakeBrowser)
    monkeypatch.setattr(api_module.asyncio, "sleep", _no_sleep)
    pool = await db.connect(DATABASE_URL)
    await pool.execute(
        "drop table if exists waits, session_files, projects, board, board_cards, board_history, reminders, alerts, needs_items, push_tokens, browser_tabs, proposals, session_agents, routine_triggers, routine_runs, routine_versions, routine_notes_history, routines, messages, events,"
        " approvals, sessions, engines, devices, app_prefs, schema_version cascade"
    )
    cert, key = tmp_path / "tls.crt", tmp_path / "tls.key"
    tls.ensure_certificate(cert, key, ["127.0.0.1"])
    (tmp_path / "token").write_text(SETUP + "\n")
    settings = Settings(
        database_url=DATABASE_URL, host="127.0.0.1", port=0, workdir=tmp_path, token_file=tmp_path / "token",
        state_dir=tmp_path / "state", engines={"fake": Engine(id="fake", name="Fake", command=[sys.executable, str(FAKE)])},
        default_engine="fake", data_dir=tmp_path / "data", max_upload_mb=1, tls_cert=cert, tls_key=key,
    )
    hub = Hub(settings, pool)
    await hub.start()
    yield hub
    await hub.close()
    await pool.close()


_real_sleep = api_module.asyncio.sleep


async def _no_sleep(seconds):
    await _real_sleep(0)


@pytest.fixture
def app(hub):
    hub.settings = dataclasses.replace(hub.settings, passkey_rp_id=RP_ID, passkey_certs=(CERT,))
    return create_app(hub, SETUP, lifespan_hub=False)


def lan(app, auth: str | None = None) -> httpx.AsyncClient:
    """The phone over Krewd's own HTTPS on the home network."""
    headers = {"Authorization": f"Bearer {auth}"} if auth else {}
    return httpx.AsyncClient(transport=httpx.ASGITransport(app=tls_marked(app), client=("192.168.0.20", 5000)),
                             base_url="https://krewd", headers=headers)


def local(app, auth: str) -> httpx.AsyncClient:
    return httpx.AsyncClient(transport=httpx.ASGITransport(app=app, client=("127.0.0.1", 5000)), base_url="http://krewd",
                             headers={"Authorization": f"Bearer {auth}"})


async def nonce(c: httpx.AsyncClient, purpose: str) -> dict:
    r = await c.post("/api/security/nonce", json={"purpose": purpose})
    assert r.status_code == 200, r.text
    return r.json()


async def pair(c, phone: FakePhone, key: FakeKey, pin: str, first: bool, name: str = "Phone") -> httpx.Response:
    n = (await nonce(c, "pair"))["nonce"]
    payload = pair_payload(phone.id, phone.spki(phone.device), phone.spki(phone.presence), pin)
    body = {
        "nonce": n, "device_id": phone.id, "name": name, "pin_seen": pin,
        "device_key": b64(phone.spki(phone.device)), "presence_key": b64(phone.spki(phone.presence)),
        "device_sig": phone.sign(phone.device, device_message("pair", n, pin)),
        "passkey": key.sign(challenge_param("pair", n, payload)),
    }
    if first:
        body["passkey_registration"] = key.registration(n)
    return await c.post("/api/security/pair", json=body)


async def session(c, phone: FakePhone, pin: str) -> httpx.Response:
    n = (await nonce(c, "session"))["nonce"]
    return await c.post("/api/security/session", json={
        "device_id": phone.id, "nonce": n, "pin_seen": pin, "sig": phone.sign(phone.device, device_message("session", n, pin)),
    })


async def presence(c, phone: FakePhone, method: str, path: str, body: bytes) -> str:
    n = (await nonce(c, "presence"))["nonce"]
    return n + "." + phone.sign(phone.presence, presence_message(n, method, path, body))


async def test_first_phone_pairs_with_the_setup_token_which_then_stays_on_the_machine(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app) as anon:
        assert (await pair(anon, phone, key, pin, first=True)).status_code == 401  # no setup token
    async with lan(app, SETUP) as c:
        assert (await c.get("/api/state")).status_code == 200  # setup: the token works anywhere
        wrong = await pair(c, phone, key, "sha256/someone-in-between=", first=True)
        assert wrong.status_code == 403 and "certificate" in wrong.json()["detail"]
        made = await pair(c, phone, key, pin, first=True)
        assert made.status_code == 201, made.text
        assert (await c.get("/api/state")).status_code == 401  # the setup token is gone
    owner = hub.settings.token_file.parent / "owner.json"
    assert owner.stat().st_mode & 0o777 == 0o600 and json.loads(owner.read_text())["keys"][0]["counter"] == key.counter
    new_token = hub.settings.token_file.read_text().strip()
    assert new_token != SETUP
    async with local(app, new_token) as c:  # the krewd command on the machine itself
        assert (await c.get("/api/state")).status_code == 200
    async with lan(app, new_token) as c:  # but never from the network
        assert (await c.get("/api/state")).status_code == 401
    async with lan(app, made.json()["session"]) as c:
        assert (await c.get("/api/state")).status_code == 200
        state = (await c.get("/api/security")).json()
        assert state["paired"] and state["devices"][0]["current"] and state["you"] == "device"
    async with lan(app) as c:
        again = await session(c, phone, pin)
        assert again.status_code == 200
        assert (await session(c, phone, "sha256/other=")).status_code == 403
    async with lan(app, again.json()["session"]) as c:
        assert (await c.get("/api/state")).status_code == 200
    # The connect code no longer carries the token.
    from krewd_server.__main__ import connect_link
    assert "&t=" not in connect_link(hub.settings, new_token)


async def test_new_phones_need_an_owner_key_and_forged_rows_are_refused(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    key, first, second = FakeKey(), FakePhone(), FakePhone()
    async with lan(app, SETUP) as c:
        assert (await pair(c, first, key, pin, first=True)).status_code == 201
    async with lan(app) as c:
        assert (await pair(c, second, FakeKey(), pin, first=False)).status_code == 403  # another key
        assert (await pair(c, second, key, pin, first=False, name="New phone")).status_code == 201
        assert (await session(c, second, pin)).status_code == 200
        # A copied key whose counter goes back.
        key.counter = 0
        assert "counter" in (await pair(c, FakePhone(), key, pin, first=False)).json()["detail"]
        # A phone written straight into the database, without the key's signature.
        forged = FakePhone()
        await hub.pool.execute(
            "insert into devices (id, name, device_key, presence_key, proof) values ($1, 'x', $2, $3, $4)",
            uuid.UUID(forged.id), forged.spki(forged.device), forged.spki(forged.presence),
            {"nonce": "n", "pin_seen": pin, "passkey": {"credential_id": passkeys.b64url(key.id), "client_data": b64(b"{}"),
                                                         "authenticator_data": b64(b"0" * 37), "signature": b64(b"0" * 70)}},
        )
        assert (await session(c, forged, pin)).status_code == 403


async def test_keys_and_phone_removal_need_the_fingerprint_or_the_key(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    key, phone, other = FakeKey(), FakePhone(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True)).json()["session"]
    async with lan(app) as c:
        assert (await pair(c, other, key, pin, first=False)).status_code == 201
    async with lan(app, sess) as c:
        body = json.dumps({"name": "GW", "key": "secret-key-123"}).encode()
        headers = {"Content-Type": "application/json"}
        assert (await c.post("/api/profiles", content=body, headers=headers)).status_code == 403
        bad = await presence(c, phone, "POST", "/api/profiles", b"another body")
        assert (await c.post("/api/profiles", content=body, headers={**headers, "X-Krewd-Presence": bad})).status_code == 403
        good = await presence(c, phone, "POST", "/api/profiles", body)
        # Past the fingerprint check (what follows is the profile's own answer: not managed here, or incomplete).
        assert (await c.post("/api/profiles", content=body, headers={**headers, "X-Krewd-Presence": good})).status_code not in (401, 403)
        n = (await nonce(c, "revoke"))["nonce"]
        assert (await c.post(f"/api/security/devices/{other.id}/revoke", json={"nonce": n, "passkey": FakeKey().sign(challenge_param("revoke", n, other.id))})).status_code == 403
        n = (await nonce(c, "revoke"))["nonce"]
        done = await c.post(f"/api/security/devices/{other.id}/revoke", json={"nonce": n, "passkey": key.sign(challenge_param("revoke", n, other.id))})
        assert done.status_code == 200
    async with lan(app) as c:
        assert (await session(c, other, pin)).status_code == 401


async def test_reset_from_the_machine_goes_back_to_setup(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    phone = FakePhone()
    async with lan(app, SETUP) as c:
        assert (await pair(c, phone, FakeKey(), pin, first=True)).status_code == 201
    token = hub.settings.token_file.read_text().strip()
    async with lan(app, token) as c:
        assert (await c.post("/api/security/reset")).status_code == 401
    async with local(app, token) as c:
        assert (await c.post("/api/security/reset")).status_code == 200
    fresh = hub.settings.token_file.read_text().strip()
    assert fresh != token
    async with lan(app) as c:
        assert (await session(c, phone, pin)).status_code == 401
    async with lan(app, fresh) as c:
        assert (await c.get("/api/security")).json()["paired"] is False
        assert (await pair(c, FakePhone(), FakeKey(), pin, first=True)).status_code == 201


async def test_app_settings_are_kept_on_the_server(hub, app):
    async with local(app, SETUP) as c:
        assert (await c.put("/api/prefs/engine.claude", json={"value": {"config": {"model": "x"}}})).status_code == 200
        assert (await c.put("/api/prefs/browser_high_quality", json={"value": True})).status_code == 200
        assert (await c.get("/api/prefs")).json() == {"engine.claude": {"config": {"model": "x"}}, "browser_high_quality": True}
        assert (await c.put("/api/prefs/browser_high_quality", json={"value": None})).status_code == 200
        assert "browser_high_quality" not in (await c.get("/api/prefs")).json()
        assert (await c.put("/api/prefs/Bad Key", json={"value": 1})).status_code == 422


async def test_sign_in_requests_go_from_the_phone_into_the_page_and_nowhere_else(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True)).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("sign in for me", "fake")
    hub.tab_owner["tab1"] = uuid.UUID(chat["id"])
    async with local(app, token) as agent:
        asked = await agent.post("/api/secrets", json={"tab_id": "tab1", "reason": "Sign in to Example",
                                                        "fields": [{"kind": "email"}, {"kind": "password"}]})
        assert asked.status_code == 201, asked.text
        req = asked.json()
        assert req["site"] == "login.example.com" and [f["name"] for f in req["fields"]] == ["email", "password"]
        assert (await agent.get(f"/api/secrets/{req['id']}/wait?timeout=0")).json()["status"] == "pending"
        # The agent (local token) cannot fill it: only a paired phone with the fingerprint.
        assert (await agent.post(f"/api/secrets/{req['id']}/fill", json={"values": {}})).status_code == 403
    secret = "hunter2-very-secret"
    body = json.dumps({"values": {"email": "me@example.com", "password": secret}}).encode()
    path = f"/api/secrets/{req['id']}/fill"
    async with lan(app, sess) as c:
        assert [r["id"] for r in (await c.get("/api/secrets")).json()] == [req["id"]]
        no_finger = await c.post(path, content=body, headers={"Content-Type": "application/json"})
        assert no_finger.status_code == 403
        finger = await presence(c, phone, "POST", path, body)
        filled = await c.post(path, content=body, headers={"Content-Type": "application/json", "X-Krewd-Presence": finger})
        assert filled.status_code == 200, filled.text
        assert filled.json()["status"] == "filled" and filled.json()["url"] == "https://login.example.com/home"
        again = await presence(c, phone, "POST", path, body)
        assert (await c.post(path, content=body, headers={"Content-Type": "application/json", "X-Krewd-Presence": again})).status_code == 409
    browser = app.state.security  # noqa: F841 - the fake browser saw the values; nothing else did
    rows = await hub.pool.fetch("select payload::text as p from events where kind = 'secret'")
    assert rows and not any(secret in r["p"] or "me@example.com" in r["p"] for r in rows)
    async with local(app, token) as agent:
        done = (await agent.get(f"/api/secrets/{req['id']}/wait?timeout=1")).json()
        assert done["status"] == "filled" and secret not in json.dumps(done)


async def test_a_secret_for_a_command_goes_once_to_the_asking_process_and_nowhere_else(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True)).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("log the cli in", "fake")
    async with local(app, token) as agent:
        asked = await agent.post("/api/secrets", json={"command": "gh auth login --with-token", "reason": "GitHub CLI",
                                                        "session_id": chat["id"]})
        assert asked.status_code == 201, asked.text
        req = asked.json()
        claim = req.pop("claim")
        assert req["command"] == "gh auth login --with-token" and [f["kind"] for f in req["fields"]] == ["password"]
        assert claim not in json.dumps((await agent.get("/api/secrets")).json())
        # Nothing to take before the owner fills it.
        assert (await agent.post(f"/api/secrets/{req['id']}/take", json={"claim": claim})).status_code == 409
    secret = "ghp_very-secret-token"
    body = json.dumps({"values": {"password": secret}}).encode()
    path = f"/api/secrets/{req['id']}/fill"
    async with lan(app, sess) as c:
        finger = await presence(c, phone, "POST", path, body)
        filled = await c.post(path, content=body, headers={"Content-Type": "application/json", "X-Krewd-Presence": finger})
        assert filled.status_code == 200 and filled.json()["status"] == "filled", filled.text
        # A phone or browser never takes it back.
        assert (await c.post(f"/api/secrets/{req['id']}/take", json={"claim": claim})).status_code == 403
    async with local(app, token) as agent:
        assert (await agent.post(f"/api/secrets/{req['id']}/take", json={"claim": "wrong"})).status_code == 404
        took = await agent.post(f"/api/secrets/{req['id']}/take", json={"claim": claim})
        assert took.status_code == 200 and took.json() == {"values": {"password": secret}}
        # Once only: a retry has to ask the owner again.
        assert (await agent.post(f"/api/secrets/{req['id']}/take", json={"claim": claim})).status_code == 409
    rows = await hub.pool.fetch("select payload::text as p from events where kind = 'secret'")
    assert rows and not any(secret in r["p"] or claim in r["p"] for r in rows)


async def test_an_admin_command_runs_on_the_server_after_approval_and_the_password_goes_only_to_sudo(hub, app, tmp_path,
                                                                                                    monkeypatch):
    from krewd_server import sudo_runs

    # A stand-in for sudo: checks its options, that the password is its first input line, then runs the command.
    seen = tmp_path / "seen"
    fake = tmp_path / "sudo"
    fake.write_text(f"""#!/bin/sh
[ "$1 $2 $3 $4 $5" = "-S -k -p  --" ] || {{ echo bad options; exit 9; }}
shift 5
read pw
printf %s "$pw" > {seen}
exec "$@"
""")
    fake.chmod(0o700)
    monkeypatch.setattr(sudo_runs, "SUDO", str(fake))
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True)).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("install a tool", "fake")
    async with local(app, token) as agent:
        assert (await agent.post("/api/secrets", json={"sudo": True, "argv": ["-i"], "session_id": chat["id"]})).status_code == 422
        asked = await agent.post("/api/secrets", json={"sudo": True, "argv": ["sudo", "sh", "-c", "echo hi; pwd; exit 3"],
                                                        "cwd": str(tmp_path), "reason": "test", "session_id": chat["id"]})
        assert asked.status_code == 201, asked.text
        req = asked.json()
        claim = req.pop("claim")
        assert req["sudo"] and req["command"] == "sh -c 'echo hi; pwd; exit 3'" and req["cwd"] == str(tmp_path)
        assert req["warnings"] and "sh" in req["warnings"][0]
        assert [f["kind"] for f in req["fields"]] == ["password"]
        # Not run before the owner approves, and never handed out like a command secret.
        assert (await agent.post(f"/api/secrets/{req['id']}/output", json={"claim": claim})).status_code == 409
        assert (await agent.post(f"/api/secrets/{req['id']}/take", json={"claim": claim})).status_code == 404
    password = "machine-pass-123"
    body = json.dumps({"values": {"password": password}}).encode()
    path = f"/api/secrets/{req['id']}/fill"
    async with lan(app, sess) as c:
        finger = await presence(c, phone, "POST", path, body)
        filled = await c.post(path, content=body, headers={"Content-Type": "application/json", "X-Krewd-Presence": finger})
        assert filled.status_code == 200 and filled.json()["status"] == "filled", filled.text
        assert (await c.post(f"/api/secrets/{req['id']}/output", json={"claim": claim})).status_code == 403
    async with local(app, token) as agent:
        assert (await agent.post(f"/api/secrets/{req['id']}/output", json={"claim": "wrong"})).status_code == 404
        text, after = "", 0
        for _ in range(50):
            out = (await agent.post(f"/api/secrets/{req['id']}/output", json={"claim": claim, "after": after, "wait": 2})).json()
            text, after = text + out["text"], out["next"]
            if out["finished"]:
                break
        assert out["finished"] and out["returncode"] == 3 and text == f"hi\n{tmp_path}\n"
    assert seen.read_text() == password
    rows = await hub.pool.fetch("select payload::text as p from events where kind = 'secret'")
    assert rows and not any(password in r["p"] or claim in r["p"] for r in rows)


async def test_questions_are_answered_from_a_paired_phone_and_kept_in_the_chat(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True)).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("ask me", "fake")
    async with local(app, token) as agent:
        asked = await agent.post("/api/asks", json={"question": "Which branch?", "session_id": chat["id"], "timeout": 60})
        assert asked.status_code == 201, asked.text
        ask = asked.json()
        assert (await agent.get(f"/api/asks/{ask['id']}/wait?timeout=0")).json()["status"] == "pending"
        # The agents' token cannot answer its own question.
        assert (await agent.post(f"/api/asks/{ask['id']}/answer", json={"text": "main"})).status_code == 403
    async with lan(app, sess) as c:
        assert [a["id"] for a in (await c.get("/api/asks")).json()] == [ask["id"]]
        answered = await c.post(f"/api/asks/{ask['id']}/answer", json={"text": "release/2.1"})
        assert answered.status_code == 200 and answered.json()["status"] == "answered"
        assert (await c.post(f"/api/asks/{ask['id']}/answer", json={"text": "again"})).status_code == 409
        assert (await c.get("/api/asks")).json() == []
    async with local(app, token) as agent:
        assert (await agent.get(f"/api/asks/{ask['id']}/wait?timeout=1")).json()["answer"] == "release/2.1"
    events = await hub.events(0, uuid.UUID(chat["id"]))
    assert [e["payload"]["answer"] for e in events if e["kind"] == "ask"][-1] == "release/2.1"
    alerts = await hub.pool.fetch("select kind from alerts where session_id = $1", uuid.UUID(chat["id"]))
    assert "ask" in [a["kind"] for a in alerts]


async def test_a_location_question_is_answered_with_the_shared_position(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    key, phone = FakeKey(), FakePhone()
    async with lan(app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True)).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("hotels near me", "fake")
    async with local(app, token) as agent:
        asked = await agent.post("/api/asks", json={"question": "To find hotels near you", "kind": "location",
                                                     "session_id": chat["id"], "timeout": 60})
        assert asked.status_code == 201, asked.text
        ask = asked.json()
        assert ask["kind"] == "location"
        where = {"latitude": 18.5204303, "longitude": 73.8567437, "accuracy": 12.4, "time": 1_766_048_000,
                 "address": "Shivaji Nagar, Pune", "source": "phone"}
        assert (await agent.post(f"/api/asks/{ask['id']}/answer", json={"location": where})).status_code == 403
    async with lan(app, sess) as c:
        assert (await c.post(f"/api/asks/{ask['id']}/answer", json={"text": "Pune"})).status_code == 422
        bad = dict(where, latitude=91)
        assert (await c.post(f"/api/asks/{ask['id']}/answer", json={"location": bad})).status_code == 422
        answered = await c.post(f"/api/asks/{ask['id']}/answer", json={"location": where})
        assert answered.status_code == 200, answered.text
        body = answered.json()
        assert body["status"] == "answered" and body["location"]["address"] == "Shivaji Nagar, Pune"
        assert body["answer"].startswith("Latitude 18.520430, longitude 73.856744 (accurate to about 12 m)")
        assert "Address: Shivaji Nagar, Pune" in body["answer"] and "query=18.520430,73.856744" in body["answer"]
        assert "without asking" not in body["answer"]
    alerts = await hub.pool.fetch("select title from alerts where session_id = $1 and kind = 'ask'", uuid.UUID(chat["id"]))
    assert any("location" in a["title"] for a in alerts)
    # A text question still needs text.
    async with local(app, token) as agent:
        q = (await agent.post("/api/asks", json={"question": "Which?", "session_id": chat["id"], "timeout": 60})).json()
    async with lan(app, sess) as c:
        assert (await c.post(f"/api/asks/{q['id']}/answer", json={"location": where})).status_code == 422


async def test_saved_prompts_are_kept_on_the_server_for_every_client(hub, app):
    async with local(app, SETUP) as c:
        assert (await c.get("/api/prompts")).json() == {"prompts": []}
        assert (await c.post("/api/prompts", json={"text": "  first  "})).json() == {"prompts": ["first"]}
        await c.post("/api/prompts", json={"text": "second"})
        assert (await c.post("/api/prompts", json={"text": "first"})).json() == {"prompts": ["first", "second"]}
        assert (await c.get("/api/prefs")).json()["saved_prompts"] == ["first", "second"]
        assert (await c.post("/api/prompts", json={"text": "   "})).status_code == 422
        for i in range(20):
            await c.post("/api/prompts", json={"text": f"p{i}"})
        prompts = (await c.get("/api/prompts")).json()["prompts"]
        assert len(prompts) == 12 and prompts[0] == "p19"
        assert (await c.post("/api/prompts/remove", json={"text": "p19"})).json()["prompts"][0] == "p18"
        # Two clients adding at once both land.
        await asyncio.gather(*(c.post("/api/prompts", json={"text": t}) for t in ("x", "y")))
        assert {"x", "y"} <= set((await c.get("/api/prompts")).json()["prompts"])
    events = await hub.events(0, None)
    assert [e for e in events if e["kind"] == "prompts"][-1]["payload"]["prompts"][:2] in (["x", "y"], ["y", "x"])


@pytest.fixture
def pk_app(app):
    return app


async def pair_pk(c, phone: FakePhone, pk: FakePasskey, pin: str, first: bool) -> httpx.Response:
    n = (await nonce(c, "pair"))["nonce"]
    payload = pair_payload(phone.id, phone.spki(phone.device), phone.spki(phone.presence), pin)
    body = {
        "nonce": n, "device_id": phone.id, "name": "Pixel", "pin_seen": pin,
        "device_key": b64(phone.spki(phone.device)), "presence_key": b64(phone.spki(phone.presence)),
        "device_sig": phone.sign(phone.device, device_message("pair", n, pin)),
        "passkey": pk.sign(challenge_param("pair", n, payload)),
    }
    if first:
        body["passkey_registration"] = pk.registration(n)
    return await c.post("/api/security/pair", json=body)


async def test_a_phone_passkey_sets_krewd_up_and_pairs_phones(hub, pk_app):
    pin = tls.pin(hub.settings.tls_cert)
    pk, phone, second = FakePasskey(), FakePhone(), FakePhone()
    async with lan(pk_app, SETUP) as c:
        n = await nonce(c, "pair")
        assert n["passkey_rp_id"] == RP_ID and n["keys"] == []
        assert (await pair_pk(c, phone, FakePasskey(cert="00" * 32), pin, first=True)).status_code == 403  # another app
        assert (await pair_pk(c, phone, FakePasskey(rp_id="evil.example"), pin, first=True)).status_code == 403
        assert (await pair_pk(c, phone, pk, pin, first=True)).status_code == 201
    async with lan(pk_app) as c:
        assert (await pair_pk(c, second, FakePasskey(), pin, first=False)).status_code == 403  # not an owner key
        assert (await pair_pk(c, second, pk, pin, first=False)).status_code == 201  # synced passkey, counter stays 0
        assert (await session(c, second, pin)).status_code == 200
    async with local(pk_app, hub.settings.token_file.read_text().strip()) as c:
        state = (await c.get("/api/security")).json()
        assert [k["kind"] for k in state["keys"]] == ["passkey"]
        assert {d["key"] for d in state["devices"]} == {state["keys"][0]["id"]}
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=pk_app), base_url="http://krewd") as c:
        links = (await c.get("/.well-known/assetlinks.json")).json()
        assert links[0]["target"]["package_name"] == "app.krewd"
        assert links[0]["target"]["sha256_cert_fingerprints"][0].startswith("7D:4F:9C")


async def test_a_second_passkey_added_and_removed_with_an_owner_key(hub, pk_app):
    pin = tls.pin(hub.settings.tls_cert)
    key, pk, phone, other = FakeKey(), FakePasskey(), FakePhone(), FakePhone()
    async with lan(pk_app, SETUP) as c:
        sess = (await pair(c, phone, key, pin, first=True)).json()["session"]
    async with lan(pk_app, sess) as c:
        # Adding a passkey needs a signature from a key already registered.
        n = (await nonce(c, "add-key"))["nonce"]
        reg = pk.registration(n)
        blob = base64.b64decode(reg["attestation_object"])
        wrong = {"nonce": n, "kind": "passkey", "name": "Pixel passkey", "passkey_registration": reg,
                 "passkey": FakeKey().sign(challenge_param("add-key", n, key_digest(blob)))}
        assert (await c.post("/api/security/keys", json=wrong)).status_code == 403
        n = (await nonce(c, "add-key"))["nonce"]
        reg = pk.registration(n)
        body = {"nonce": n, "kind": "passkey", "name": "Pixel passkey", "passkey_registration": reg,
                "passkey": key.sign(challenge_param("add-key", n, key_digest(base64.b64decode(reg["attestation_object"]))))}
        added = await c.post("/api/security/keys", json=body)
        assert added.status_code == 201, added.text
        pk_id = added.json()["id"]
        assert [k["kind"] for k in (await c.get("/api/security")).json()["keys"]] == ["passkey", "passkey"]
    async with lan(pk_app) as c:
        # Both keys pair phones now.
        assert (await pair_pk(c, other, pk, pin, first=False)).status_code == 201
        assert (await pair(c, FakePhone(), key, pin, first=False)).status_code == 201
    async with lan(pk_app, sess) as c:
        # Revoking a phone with the passkey.
        third = FakePhone()
        async with lan(pk_app) as c2:
            assert (await pair(c2, third, key, pin, first=False)).status_code == 201
        n = (await nonce(c, "revoke"))["nonce"]
        r = await c.post(f"/api/security/devices/{third.id}/revoke", json={"nonce": n, "passkey": pk.sign(challenge_param("revoke", n, third.id))})
        assert r.status_code == 200
        # Removing the passkey (signed by the security key): the phone added with it goes too.
        n = (await nonce(c, "remove-key"))["nonce"]
        r = await c.post(f"/api/security/keys/{pk_id}/remove", json={"nonce": n, "passkey": key.sign(challenge_param("remove-key", n, pk_id))})
        assert r.status_code == 200, r.text
        assert r.json()["phones_removed"] == [other.id]
        state = (await c.get("/api/security")).json()
        assert [k["id"] for k in state["keys"]] != [pk_id] and len(state["keys"]) == 1
        # The last key stays.
        last_id = state["keys"][0]["id"]
        n = (await nonce(c, "remove-key"))["nonce"]
        r = await c.post(f"/api/security/keys/{last_id}/remove", json={"nonce": n, "passkey": key.sign(challenge_param("remove-key", n, last_id))})
        assert r.status_code == 409
    async with lan(pk_app) as c:
        assert (await session(c, other, pin)).status_code == 401
        assert (await session(c, phone, pin)).status_code == 200


# browsers (the web app)

WEB = "https://krewd.home.owner.example.com"


class FakeWebPasskey(FakePasskey):
    """A WebAuthn credential used from the web app in a browser: its origin is the page's, not the app's."""

    def __init__(self, private=None, origin: str = WEB) -> None:
        super().__init__()
        if private is not None:
            self.private = private
        self.origin = origin

    def registration_for(self, challenge: bytes) -> dict:
        nums = self.private.public_key().public_numbers()
        cose = _cbor({1: 2, 3: -7, -1: 1, -2: nums.x.to_bytes(32, "big"), -3: nums.y.to_bytes(32, "big")})
        auth = self.rp_hash + bytes([0x45]) + (0).to_bytes(4, "big") + bytes(16) + len(self.id).to_bytes(2, "big") + self.id + cose
        att = _cbor({"fmt": "none", "attStmt": {}, "authData": auth})
        return {"client_data": b64(self.client_data("webauthn.create", challenge)), "attestation_object": b64(att)}

    def spki(self) -> bytes:
        return self.private.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def proxied(app, auth: str | None = None) -> httpx.AsyncClient:
    """The web app in a browser, through the HTTPS proxy in front of Krewd (Caddy), which connects from loopback."""
    headers = {"Authorization": f"Bearer {auth}"} if auth else {}
    return httpx.AsyncClient(transport=httpx.ASGITransport(app=app, client=("127.0.0.1", 5000)),
                             base_url="https://krewd.home.owner.example.com", headers=headers)


@pytest.fixture
def web_app(hub, tmp_path):
    dist = tmp_path / "web"
    (dist / "assets").mkdir(parents=True)
    (dist / "index.html").write_text("<!doctype html><title>Krewd</title>")
    (dist / "assets" / "app-1234.js").write_text("console.log('krewd')")
    hub.settings = dataclasses.replace(hub.settings, passkey_rp_id=RP_ID, passkey_certs=(CERT,), web_origins=(WEB,), web_dir=dist)
    return create_app(hub, SETUP, lifespan_hub=False)


async def pair_browser(c, browser: FakePhone, owner: FakePasskey, touch: FakeWebPasskey, name: str = "Chrome on Mac") -> httpx.Response:
    from krewd_server.security import presence_register_challenge
    n = (await nonce(c, "pair"))["nonce"]
    payload = pair_payload(browser.id, browser.spki(browser.device), touch.spki(), "")
    return await c.post("/api/security/pair", json={
        "kind": "browser", "nonce": n, "device_id": browser.id, "name": name, "pin_seen": "",
        "device_key": b64(browser.spki(browser.device)), "presence_key": b64(touch.spki()),
        "device_sig": browser.sign(browser.device, device_message("pair", n, "")),
        "presence_registration": touch.registration_for(presence_register_challenge(n, browser.id)),
        "passkey": owner.sign(challenge_param("pair", n, payload)),
    })


async def touch_presence(c, touch: FakeWebPasskey, method: str, path: str, body: bytes) -> str:
    n = (await nonce(c, "presence"))["nonce"]
    answer = touch.sign(__import__("hashlib").sha256(presence_message(n, method, path, body)).digest())
    return n + "." + b64(json.dumps(answer).encode())


async def test_a_browser_pairs_with_an_owner_passkey_and_uses_touch_id_for_presence(hub, web_app):
    pin = tls.pin(hub.settings.tls_cert)
    phone_pk, phone = FakePasskey(), FakePhone()
    async with lan(web_app, SETUP) as c:
        assert (await pair_pk(c, phone, phone_pk, pin, first=True)).status_code == 201
    owner_on_web = FakeWebPasskey(private=phone_pk.private)
    owner_on_web.id = phone_pk.id
    browser, touch = FakePhone(), FakeWebPasskey()
    async with proxied(web_app) as c:
        assert (await nonce(c, "pair"))["browsers"] is True
        # The owner passkey used from another site, a presence credential made elsewhere, or by another page: refused.
        evil = FakeWebPasskey(private=phone_pk.private, origin="https://evil.example")
        evil.id = phone_pk.id
        assert (await pair_browser(c, browser, evil, touch)).status_code == 403
        assert (await pair_browser(c, browser, owner_on_web, FakeWebPasskey(origin="https://evil.example"))).status_code == 403
        assert (await pair_browser(c, browser, FakeWebPasskey(), touch)).status_code == 403  # not an owner key
        paired = await pair_browser(c, browser, owner_on_web, touch)
        assert paired.status_code == 201, paired.text
        sess = paired.json()["session"]
        assert (await session(c, browser, "")).status_code == 200
    async with proxied(web_app, sess) as c:
        state = (await c.get("/api/security")).json()
        assert {(d["name"], d["kind"], d["current"]) for d in state["devices"]} == {("Pixel", "phone", False), ("Chrome on Mac", "browser", True)}
        body = json.dumps({"name": "GW", "key": "secret-key-123"}).encode()
        headers = {"Content-Type": "application/json"}
        assert (await c.post("/api/profiles", content=body, headers=headers)).status_code == 403
        wrong_body = await touch_presence(c, touch, "POST", "/api/profiles", b"other")
        assert (await c.post("/api/profiles", content=body, headers={**headers, "X-Krewd-Presence": wrong_body})).status_code == 403
        other_cred = await touch_presence(c, FakeWebPasskey(), "POST", "/api/profiles", body)
        assert (await c.post("/api/profiles", content=body, headers={**headers, "X-Krewd-Presence": other_cred})).status_code == 403
        good = await touch_presence(c, touch, "POST", "/api/profiles", body)
        assert (await c.post("/api/profiles", content=body, headers={**headers, "X-Krewd-Presence": good})).status_code not in (401, 403)
        # A phone's kind of presence answer (a raw P-256 signature) does not count for a browser.
        n = (await nonce(c, "presence"))["nonce"]
        raw = n + "." + browser.sign(browser.presence, presence_message(n, "POST", "/api/profiles", body))
        assert (await c.post("/api/profiles", content=body, headers={**headers, "X-Krewd-Presence": raw})).status_code in (403, 422)


async def test_browsers_cannot_set_krewd_up_or_pair_without_web_origins(hub, web_app, app):
    owner, browser, touch = FakeWebPasskey(), FakePhone(), FakeWebPasskey()
    async with proxied(web_app, SETUP) as c:
        assert (await pair_browser(c, browser, owner, touch)).status_code == 409  # set up from the phone first
    pin = tls.pin(hub.settings.tls_cert)
    phone_pk = FakePasskey()
    async with lan(web_app, SETUP) as c:
        assert (await pair_pk(c, FakePhone(), phone_pk, pin, first=True)).status_code == 201
    hub.settings = dataclasses.replace(hub.settings, web_origins=())
    plain = create_app(hub, SETUP, lifespan_hub=False)
    owner_on_web = FakeWebPasskey(private=phone_pk.private)
    owner_on_web.id = phone_pk.id
    async with proxied(plain) as c:
        assert (await nonce(c, "pair"))["browsers"] is False
        assert (await pair_browser(c, browser, owner_on_web, touch)).status_code == 409


async def test_the_web_app_is_served_with_strict_headers_and_the_api_stays_the_api(hub, web_app):
    async with proxied(web_app) as c:
        page = await c.get("/")
        assert page.status_code == 200 and "Krewd" in page.text
        assert "script-src 'self';" in page.headers["content-security-policy"]
        assert page.headers["cache-control"] == "no-cache" and page.headers["x-frame-options"] == "DENY"
        assert (await c.get("/chat/0b0e8c1e-0000-4000-8000-000000000000")).text == page.text  # the app's own pages
        asset = await c.get("/assets/app-1234.js")
        assert asset.status_code == 200 and "immutable" in asset.headers["cache-control"]
        assert (await c.get("/assets/missing.js")).status_code == 404
        # A packed copy from the build goes to a browser that takes gzip, as the same file.
        import gzip
        (hub.settings.web_dir / "assets" / "app-1234.js.gz").write_bytes(gzip.compress(b"console.log('krewd')"))
        packed = await c.get("/assets/app-1234.js", headers={"Accept-Encoding": "gzip"})
        assert packed.headers["content-encoding"] == "gzip" and packed.text == asset.text
        assert packed.headers["content-type"] == asset.headers["content-type"] and "immutable" in packed.headers["cache-control"]
        plain = await c.get("/assets/app-1234.js", headers={"Accept-Encoding": "identity"})
        assert "content-encoding" not in plain.headers and plain.text == asset.text
        # Paths that climb out of the app's folder never reach a file there: the app's page or 404.
        for path in ("/../../etc/passwd", "/assets/%2e%2e/%2e%2e/%2e%2e/etc/passwd", "/%2e%2e/%2e%2e/etc/hosts"):
            r = await c.get(path)
            assert r.status_code == 404 or r.text == page.text, path
        assert (await c.get("/api/nothing-here")).status_code == 404
        assert (await c.get("/api/sessions")).status_code == 401
        assert (await c.get("/api/health")).json()["ok"] is True
        assert (await c.get("/.well-known/assetlinks.json")).status_code == 200


async def test_a_paired_browser_adds_a_security_key_passkey_and_a_phone_moves_to_it(hub, web_app):
    pin = tls.pin(hub.settings.tls_cert)
    phone_pk, phone = FakePasskey(), FakePhone()
    async with lan(web_app, SETUP) as c:
        assert (await pair_pk(c, phone, phone_pk, pin, first=True)).status_code == 201
    owner_on_web = FakeWebPasskey(private=phone_pk.private)
    owner_on_web.id = phone_pk.id
    browser, touch = FakePhone(), FakeWebPasskey()
    async with proxied(web_app) as c:
        sess = (await pair_browser(c, browser, owner_on_web, touch)).json()["session"]
    yubi = FakeWebPasskey()

    async def offer(c, signer, made: FakeWebPasskey):
        n = (await nonce(c, "add-key"))["nonce"]
        reg = {**made.registration_for(register_challenge(n)), "transports": ["usb", "nfc", "telepathy"]}
        body = {"nonce": n, "kind": "passkey", "name": "Security key passkey", "passkey_registration": reg}
        if signer:
            body["passkey"] = signer.sign(challenge_param("add-key", n, key_digest(base64.b64decode(reg["attestation_object"]))))
        return await c.post("/api/security/keys", json=body)

    async with proxied(web_app, sess) as c:
        assert (await offer(c, None, yubi)).status_code == 403  # no owner key signed it
        assert (await offer(c, FakeWebPasskey(), yubi)).status_code == 403  # not an owner key
        assert (await offer(c, owner_on_web, FakeWebPasskey(origin="https://evil.example"))).status_code == 403  # made elsewhere
        added = await offer(c, owner_on_web, yubi)
        assert added.status_code == 201, added.text
        assert added.json()["transports"] == ["nfc", "usb"]
        yubi_id = added.json()["id"]
    # The phone moves to the security key passkey in place (same id and keys, used from the app); then the phone
    # passkey goes, taking only the browser added with it.
    in_app = FakeWebPasskey(private=yubi.private, origin=FakePasskey().origin)
    in_app.id = yubi.id
    async with lan(web_app) as c:
        assert (await pair_pk(c, phone, in_app, pin, first=False)).status_code == 201
        sess = (await session(c, phone, pin)).json()["session"]
    async with lan(web_app, sess) as c:
        state = (await c.get("/api/security")).json()
        assert {d["id"]: d["key"] for d in state["devices"] if d["kind"] == "phone"} == {phone.id: yubi_id}
        old = next(k["id"] for k in state["keys"] if k["id"] != yubi_id)
        n = (await nonce(c, "remove-key"))["nonce"]
        r = await c.post(f"/api/security/keys/{old}/remove", json={"nonce": n, "passkey": in_app.sign(challenge_param("remove-key", n, old))})
        assert r.status_code == 200 and r.json()["phones_removed"] == [browser.id], r.text
    async with lan(web_app) as c:
        assert (await session(c, phone, pin)).status_code == 200


async def test_resolving_one_question_keeps_the_other_in_session_state(hub, app):
    pin = tls.pin(hub.settings.tls_cert)
    async with lan(app, SETUP) as c:
        session = (await pair(c, FakePhone(), FakeKey(), pin, first=True)).json()["session"]
    token = hub.settings.token_file.read_text().strip()
    chat = await hub.create_session("questions", "fake")
    async with local(app, token) as agent, lan(app, session) as phone:
        one, two = [(await agent.post("/api/asks", json={"question": q, "session_id": chat["id"]})).json()
                    for q in ("First?", "Second?")]
        assert (await phone.post(f"/api/asks/{one['id']}/answer", json={"text": "ok"})).is_success
        sessions = (await phone.get("/api/snapshot")).json()["sessions"]
        assert next(s for s in sessions if s["id"] == chat["id"])["actions"] == [
            {"kind": "question", "id": two["id"], "text": "Second?"}]
