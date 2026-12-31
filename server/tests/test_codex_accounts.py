"""Several Codex sign-ins (codex_accounts.py): homes, links, adopting a sign-in, switching, signing out, removing."""

from __future__ import annotations

import asyncio
import json
import os
import stat
import uuid
from pathlib import Path

import pytest

from krewd_server.codex_accounts import MAIN, AccountError, CodexAccounts, usage_of
from krewd_server.config import Engine
from krewd_server.profiles import check
from test_profiles import add_gw, client, fake_claude, fake_codex, gateway, managed, reply_to  # noqa: F401 (fixtures)

CX = Engine(id="cx", name="Codex", command=["true"], gateway="codex")


@pytest.fixture
def accounts(tmp_path):
    main = tmp_path / "main"
    (main / "skills" / "mine").mkdir(parents=True)
    (main / "config.toml").write_text("model = 'x'\n")
    return CodexAccounts(tmp_path / "accounts", main)


# homes (no database)


def test_an_account_shares_everything_but_its_sign_in(accounts, tmp_path):
    main, one = tmp_path / "main", accounts.new_id()
    accounts.link(CX, one)
    home = accounts.home(CX, one)
    assert stat.S_IMODE(home.stat().st_mode) == 0o700
    (home / "sessions" / "chat.jsonl").write_text("{}")
    assert (main / "sessions" / "chat.jsonl").exists() and (home / "skills" / "mine").is_dir()
    assert not (home / "auth.json").exists() and not (home / "rules").exists()
    assert accounts.env(CX, one) == {"CODEX_HOME": str(home), "CODEX_SQLITE_HOME": str(main)}
    assert accounts.env(CX, MAIN) == {"CODEX_HOME": str(main)}
    # What appears or goes in the main home later follows at the next start.
    (main / "rules").mkdir()
    (main / "config.toml").unlink()
    accounts.link(CX, one)
    assert (home / "rules").is_symlink() and not os.path.lexists(home / "config.toml")


def test_the_default_home_is_codex_own(tmp_path, monkeypatch):
    accounts = CodexAccounts(tmp_path / "accounts")
    assert accounts.env(CX, MAIN) == {}  # nothing changes for a machine with one account
    monkeypatch.delenv("CODEX_HOME")
    assert accounts.main_home(CX) == Path.home() / ".codex"
    assert accounts.main_home(Engine(id="cx", name="C", command=["x"], env={"CODEX_HOME": "/other"})) == Path("/other")


def test_a_file_codex_saved_over_a_link_is_kept_aside(accounts, tmp_path):
    one = accounts.new_id()
    accounts.link(CX, one)
    home = accounts.home(CX, one)
    (home / "config.toml").unlink()
    (home / "config.toml").write_text("model = 'other'\n")
    accounts.link(CX, one)
    assert (home / "config.toml").read_text() == "model = 'x'\n"
    assert (home / "config.toml.own").read_text() == "model = 'other'\n"


def test_chats_of_an_account_home_are_never_dropped(accounts):
    one = accounts.new_id()
    own = accounts.home(CX, one) / "sessions"
    own.mkdir(parents=True)
    (own / "chat.jsonl").write_text("{}")
    with pytest.raises(AccountError):
        accounts.link(CX, one)
    assert (own / "chat.jsonl").exists()


def test_removing_an_account_leaves_what_it_shared(accounts, tmp_path):
    one = accounts.new_id()
    accounts.link(CX, one)
    accounts.remember("cx", one, {"email": "b@example.com", "key": "b"})
    (accounts.home(CX, one) / "sessions" / "chat.jsonl").write_text("{}")
    accounts.activate("cx", one)
    for refused in (one, MAIN):
        with pytest.raises(AccountError):
            accounts.remove(CX, refused)
    accounts.activate("cx", MAIN)
    accounts.remove(CX, one)
    assert not accounts.home(CX, one).exists() and (tmp_path / "main" / "sessions" / "chat.jsonl").exists()
    assert (tmp_path / "main" / "skills" / "mine").is_dir()


def test_the_list_survives_a_restart_and_a_bad_one_is_kept_aside(accounts, tmp_path):
    one = accounts.new_id()
    accounts.remember("cx", one, {"email": "b@example.com", "plan": "plus", "key": "b", "usage": {"windows": []}})
    accounts.activate("cx", one)
    again = CodexAccounts(tmp_path / "accounts", tmp_path / "main")
    assert again.active("cx") == one and [a["id"] for a in again.all("cx")] == [MAIN, one]
    assert again.get("cx", one) == {"id": one, "email": "b@example.com", "plan": "plus", "key": "b"}
    file = tmp_path / "accounts" / "cx" / "accounts.json"
    assert stat.S_IMODE(file.stat().st_mode) == 0o600
    file.write_text("{broken")
    accounts.link(CX, one)
    found = CodexAccounts(tmp_path / "accounts")
    assert [a["id"] for a in found.all("cx")] == [MAIN, one] and found.active("cx") == MAIN
    assert file.with_name("accounts.json.unreadable").read_text() == "{broken"
    for bad in ("../../etc", "a1", "new-12345678"):
        with pytest.raises(AccountError):
            again.home(CX, bad)


def test_usage_windows():
    assert usage_of({"rateLimits": {"secondary": {"usedPercent": 7, "windowDurationMins": 10080},
                                    "primary": {"usedPercent": 41.6, "windowDurationMins": 300, "resetsAt": 0}}}) == {
        "windows": [{"minutes": 300, "used_percent": 42, "resets_at": None}, {"minutes": 10080, "used_percent": 7, "resets_at": None}]}
    assert usage_of({"rateLimits": {"primary": None}}) is None and usage_of({}) is None


# the hub and API (need a database)


async def codex(c) -> dict:
    """The Codex agent's entry once nothing is being checked any more."""
    for _ in range(100):
        agent = next(a for a in (await c.get("/api/agents")).json()["agents"] if a["engine"] == "cx")
        if not agent["checking"]:
            return agent
        await asyncio.sleep(0.05)
    raise AssertionError("still checking")


async def sign_in(c, tmp_path, email: str) -> dict:
    (tmp_path / "next-account").write_text(email)
    assert (await c.post("/api/agents/cx/login")).json()["state"] == "waiting"
    for _ in range(100):
        agent = await codex(c)
        if agent["flow"]["state"] not in ("waiting", "finishing"):
            assert agent["flow"]["state"] == "done", agent["flow"]
            assert agent["flow"]["account"] == f"{email} (plus)"
            return agent
        await asyncio.sleep(0.05)
    raise AssertionError("the sign-in did not finish")


def emails(agent: dict) -> list[tuple[str | None, bool, bool]]:
    return [(a["email"], a["active"], a["logged_in"]) for a in agent["accounts"]]


async def test_accounts_are_added_switched_and_chats_follow(managed, tmp_path):  # noqa: F811
    async with client(managed) as c:
        first = await sign_in(c, tmp_path, "one@example.com")  # the first one is the machine's own
        assert emails(first) == [("one@example.com", True, True)] and first["accounts"][0]["main"]
        assert (tmp_path / "codex-home" / "auth.json").exists()
        second = await sign_in(c, tmp_path, "two@example.com")
        assert emails(second) == [("one@example.com", True, True), ("two@example.com", False, True)]
        assert second["account"] == "one@example.com (plus)"
        assert all(a["usage"] is None for a in second["accounts"])
        reports = (await c.get("/api/usage")).json()["agents"]
        accounts = next(r["accounts"] for r in reports if r["engine"] == "cx")
        assert [a["email"] for a in accounts] == ["one@example.com", "two@example.com"]
        assert all(a["usage"]["windows"][0]["used_percent"] == 42 for a in accounts)
        assert "key" not in second["accounts"][1]
        two = second["accounts"][1]["id"]
        home = managed.accounts.home(managed.settings.engines["cx"], two)
        assert stat.S_IMODE((home / "auth.json").stat().st_mode) == 0o600
        assert not list(home.parent.glob("new-*"))

        said, chat = await reply_to(managed, "cx", "env CODEX_HOME")
        assert said == str(tmp_path / "codex-home")
        switched = (await c.put("/api/agents/cx/account", json={"account": two})).json()
        assert [a["active"] for a in switched["accounts"]] == [False, True] and switched["waiting"] is False
        assert (await reply_to(managed, "cx", "env CODEX_HOME", chat))[0] == str(home)  # the same chat goes on
        assert (await reply_to(managed, "cx", "env CODEX_SQLITE_HOME"))[0] == str(tmp_path / "codex-home")
        assert (await c.put("/api/agents/cx/account", json={"account": "main"})).json()["accounts"][0]["active"]
        assert (await reply_to(managed, "cx", "env CODEX_HOME", chat))[0] == str(tmp_path / "codex-home")


async def test_signing_in_to_an_account_that_is_here_renews_it(managed, tmp_path):  # noqa: F811
    async with client(managed) as c:
        await sign_in(c, tmp_path, "one@example.com")
        await sign_in(c, tmp_path, "two@example.com")
        main = tmp_path / "codex-home" / "auth.json"
        before = main.read_text()
        again = await sign_in(c, tmp_path, "one@example.com")
        assert [e[0] for e in emails(again)] == ["one@example.com", "two@example.com"] and main.read_text() != before


async def test_an_expired_account_keeps_its_name_and_is_renewed(managed, tmp_path):  # noqa: F811
    async with client(managed) as c:
        await sign_in(c, tmp_path, "one@example.com")
        await sign_in(c, tmp_path, "two@example.com")
        (tmp_path / "revoked").write_text("two@example.com")
        two = managed.accounts.all("cx")[1]["id"]
        await managed._check_login(managed.settings.engines["cx"], two, full=True)
        account = (await codex(c))["accounts"][1]
        assert account["expired"] is True and account["email"] == "two@example.com"
        (tmp_path / "revoked").unlink()
        account = (await sign_in(c, tmp_path, "two@example.com"))["accounts"][1]
        assert account["expired"] is False and account["id"] == two


async def test_sign_out_and_remove(managed, tmp_path):  # noqa: F811
    async with client(managed) as c:
        await sign_in(c, tmp_path, "one@example.com")
        two = (await sign_in(c, tmp_path, "two@example.com"))["accounts"][1]["id"]
        assert (await c.post("/api/agents/cx/logout", params={"account": two})).json()["logged_in"] is False
        assert emails(await codex(c)) == [("one@example.com", True, True), ("two@example.com", False, False)]
        refused = await c.put("/api/agents/cx/account", json={"account": two})
        assert refused.status_code == 409 and "signed out" in refused.text
        assert (await c.delete("/api/agents/cx/accounts/main")).status_code == 409
        assert (await sign_in(c, tmp_path, "two@example.com"))["accounts"][1]["id"] == two  # its own place again
        await c.put("/api/agents/cx/account", json={"account": two})
        assert (await c.delete(f"/api/agents/cx/accounts/{two}")).status_code == 409  # Codex runs on it
        # Signing the active one out (as an app from before accounts does) stops Codex, never the other account.
        await c.post("/api/agents/cx/logout")
        assert next(e for e in managed.engines() if e["id"] == "cx")["problem"].startswith("Not signed in")
        await c.put("/api/agents/cx/account", json={"account": "main"})
        gone = (await c.delete(f"/api/agents/cx/accounts/{two}")).json()
        assert [a["email"] for a in gone["accounts"]] == ["one@example.com"]
        for call in (c.delete(f"/api/agents/cx/accounts/{two}"), c.put("/api/agents/cx/account", json={"account": "../x"}),
                     c.put("/api/agents/fake/account", json={"account": "main"}), c.post("/api/agents/fake/logout", params={"account": "main"})):
            assert (await call).status_code == 404


async def test_a_running_turn_finishes_on_its_account(managed, tmp_path):  # noqa: F811
    async with client(managed) as c:
        await sign_in(c, tmp_path, "one@example.com")
        two = (await sign_in(c, tmp_path, "two@example.com"))["accounts"][1]["id"]
        await reply_to(managed, "cx", "hello")
        proc = managed.procs["cx"]
        chat = await managed.create_session("slow", "cx")
        for _ in range(100):
            if any(rt.running for rt in managed.runtimes.values()):
                break
            await asyncio.sleep(0.02)
        assert (await c.put("/api/agents/cx/account", json={"account": two})).json()["waiting"] is True
        assert managed.procs["cx"] is proc and proc.alive
        await managed.cancel(uuid.UUID(chat["id"]))
        for _ in range(200):
            if not (await codex(c))["waiting"] and not proc.alive:
                break
            await asyncio.sleep(0.05)
        assert not proc.alive
        assert (await reply_to(managed, "cx", "env CODEX_HOME"))[0].endswith(two)


async def test_an_account_takes_codex_off_its_profile(managed, gateway, tmp_path):  # noqa: F811
    async with client(managed) as c:
        await sign_in(c, tmp_path, "one@example.com")
        two = (await sign_in(c, tmp_path, "two@example.com"))["accounts"][1]["id"]
        await add_gw(c, gateway)
        await c.put("/api/agents/cx/profile", json={"profile": "gw"})
        agent = (await c.put("/api/agents/cx/account", json={"account": two})).json()
        assert agent["profile"] is None and agent["accounts"][1]["active"]
        assert (await reply_to(managed, "cx", "env MODEL_PROVIDER"))[0] == "<unset>"


async def test_a_cancelled_sign_in_leaves_nothing(managed, tmp_path):  # noqa: F811
    async with client(managed) as c:
        await sign_in(c, tmp_path, "one@example.com")
        await c.post("/api/agents/cx/login")
        await c.post("/api/agents/cx/login")  # tapped twice: the same sign-in
        folder = managed.accounts.folder / "cx"
        assert len(list(folder.glob("new-*"))) == 1
        await c.delete("/api/agents/cx/login")
        for _ in range(100):
            if not list(folder.glob("new-*")):
                break
            await asyncio.sleep(0.02)
        assert not list(folder.glob("new-*")) and emails(await codex(c)) == [("one@example.com", True, True)]


async def test_a_codex_that_cannot_tell_who_it_is_still_signs_in(managed, tmp_path):  # noqa: F811
    (tmp_path / "old-codex").touch()
    async with client(managed) as c:
        await c.post("/api/agents/cx/login")
        for _ in range(100):
            agent = await codex(c)
            if agent["flow"]["state"] == "done":
                break
            await asyncio.sleep(0.05)
        assert emails(agent) == [(None, True, True)] and agent["account"] == "Logged in using ChatGPT"


async def test_doctor_names_the_active_account(managed, tmp_path):  # noqa: F811
    async with client(managed) as c:
        await sign_in(c, tmp_path, "one@example.com")
        two = (await sign_in(c, tmp_path, "two@example.com"))["accounts"][1]["id"]
        await c.put("/api/agents/cx/account", json={"account": two})
    rows = await check({"cx": managed.settings.engines["cx"]}, {}, {}, accounts=managed.accounts)
    assert rows == [("ok", "cx", "runs on its sign-in account, signed in (two@example.com (plus), 1 of 2 accounts)")]
    assert json.loads((managed.accounts.folder / "cx" / "accounts.json").read_text())["active"] == two


async def test_chat_meter_uses_only_active_sign_in(managed, tmp_path):
    async with client(managed) as c:
        await sign_in(c, tmp_path, "meter@example.com")
        response = await c.get("/api/usage/cx/meter")
        assert response.status_code == 200
        data = response.json()
        assert data["state"] == "ok"
        assert any(w["minutes"] == 10080 and w["used_percent"] == 7 for w in data["windows"])
        assert set(data) == {"state", "windows"}
        assert "meter@example.com" not in response.text


@pytest.mark.parametrize("ordinary", [True, False])
async def test_manager_can_finish_on_old_account_without_an_ordinary_chat(managed, ordinary):
    from unittest.mock import AsyncMock
    from krewd_server.hub import Runtime

    rt = Runtime(uuid.uuid4(), "cx", None, running=True, manager=True, own_process=True)
    managed.runtimes[rt.id] = rt
    manager = AsyncMock(alive=True)
    managed.procs[rt.slot] = manager
    if ordinary:
        managed.procs["cx"] = AsyncMock(alive=True)
    await managed._restart_agent("cx")
    manager.stop.assert_not_awaited()
    assert "cx" in managed.restart_after_turn
    assert (await managed.plan_meter("cx"))["state"] == "unavailable"
    rt.running = False
    await managed._restart_agent("cx")
    manager.stop.assert_awaited_once()
    assert "cx" not in managed.restart_after_turn
    managed.procs.pop(rt.slot)
    if ordinary:
        managed.procs.pop("cx")


async def test_account_picker_never_requests_usage_and_report_coalesces(managed, tmp_path, monkeypatch):
    from unittest.mock import AsyncMock

    async with client(managed) as c:
        await sign_in(c, tmp_path, "one@example.com")
        managed.logins.status["cx"].pop("asked", None)
        check = AsyncMock(wraps=managed._check_login)
        monkeypatch.setattr(managed, "_check_login", check)
        for _ in range(2):
            assert (await codex(c))["accounts"][0]["usage"] is None
        check.assert_not_awaited()
        engine = managed.settings.engines["cx"]
        first, second = await asyncio.gather(*(managed._usage_accounts(engine, True) for _ in range(2)))
        assert first == second and first[0]["usage"]["windows"]
        check.assert_awaited_once_with(engine, "main", full=True)
