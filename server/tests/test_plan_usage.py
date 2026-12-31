"""Plan usage (Settings > Plan usage): each agent's own usage command, asked in a short-lived process of its own."""

from __future__ import annotations

import asyncio
import os
import sys
from pathlib import Path
from types import SimpleNamespace

import httpx
import pytest

from krewd_server import db
from krewd_server.api import create_app
from krewd_server.config import Engine, Settings, load_engines, load_env_file
from krewd_server.hub import Hub
from krewd_server.plan_usage import pick_command

load_env_file()
DATABASE_URL = os.environ.get("KREWD_TEST_DATABASE_URL")
FAKE = Path(__file__).with_name("fake_agent.py")


def fake(engine_id: str, commands: str, deletes: Path, **extra) -> Engine:
    return Engine(id=engine_id, name=engine_id.title(), command=[sys.executable, str(FAKE)],
                  env={"FAKE_COMMANDS": commands, "FAKE_DELETE_LOG": str(deletes)}, **extra)


@pytest.fixture
async def hub(tmp_path):
    if not DATABASE_URL:
        pytest.skip("KREWD_TEST_DATABASE_URL is not set")
    pool = await db.connect(DATABASE_URL)
    await pool.execute(
        "drop table if exists waits, session_files, projects, board, board_cards, board_history, reminders, alerts, needs_items, push_tokens, browser_tabs, proposals, session_agents, routine_triggers, routine_runs, routine_versions, routine_notes_history, routines, messages, events, approvals, sessions,"
        " engines, devices, app_prefs, browser_locations, schema_version cascade"
    )
    deletes = tmp_path / "deleted.txt"
    settings = Settings(
        database_url=DATABASE_URL, host="127.0.0.1", port=0, workdir=tmp_path, token_file=tmp_path / "token",
        state_dir=tmp_path / "state",
        engines={
            "plan": fake("plan", "compact,usage,status", deletes),
            "status": fake("status", "status", deletes),
            "picked": fake("picked", "usage,status", deletes, usage_command="/status"),
            "none": fake("none", "compact", deletes),
            "broken": Engine(id="broken", name="Broken", command=[sys.executable, "-c", "pass"]),
        },
        default_engine="plan", data_dir=tmp_path / "data", max_upload_mb=1,
        claude_dir=tmp_path / "claude", codex_dir=tmp_path / "codex",
    )
    hub = Hub(settings, pool)
    await hub.start()
    hub.deletes = deletes
    yield hub
    await hub.close()
    await pool.close()


def client(hub: Hub) -> httpx.AsyncClient:
    app = create_app(hub, "test-token", lifespan_hub=False)
    return httpx.AsyncClient(transport=httpx.ASGITransport(app=app, client=("127.0.0.1", 5000)), base_url="http://test",
                             headers={"Authorization": "Bearer test-token"}, timeout=120)


async def test_each_agent_answers_its_own_usage_command_and_leaves_no_session(hub):
    async with client(hub) as c:
        assert (await c.get("/api/usage", headers={"Authorization": ""})).status_code == 401
        res = await c.get("/api/usage")
        assert res.status_code == 200, res.text
        agents = {a["engine"]: a for a in res.json()["agents"]}
    plan = agents["plan"]
    assert plan["state"] == "ok" and plan["command"] == "/usage" and plan["name"] == "Plan"
    assert plan["text"] == "## Usage from /usage\n\n**5-hour limit** — **4%**"  # the agent's own text, whole
    assert agents["status"]["command"] == "/status"  # no /usage: the next best it offers
    assert agents["picked"]["command"] == "/status"  # engines.toml's pick wins over what is advertised
    assert agents["none"]["state"] == "none" and "no usage command" in agents["none"]["error"]
    assert agents["broken"]["state"] == "error" and agents["broken"]["error"]
    # every check deleted its session and stopped its process; the chats' agent processes were never used
    assert len(hub.deletes.read_text().split()) == 4
    assert not hub.plan_usage.running and not hub.procs


async def test_results_are_kept_a_minute_and_refresh_is_rate_limited(hub):
    first = {a["engine"]: a for a in (await hub.usage())["agents"]}
    again = {a["engine"]: a for a in (await hub.usage())["agents"]}
    assert again["plan"]["checked_at"] == first["plan"]["checked_at"]  # kept
    forced = {a["engine"]: a for a in (await hub.usage(refresh=True))["agents"]}
    assert forced["plan"]["checked_at"] == first["plan"]["checked_at"]  # within 10 s: the same check
    hub.plan_usage.checked["plan"] -= 11
    forced = {a["engine"]: a for a in (await hub.usage(refresh=True))["agents"]}
    assert forced["plan"]["checked_at"] != first["plan"]["checked_at"]  # later: checked again
    # two callers at once share one check
    hub.plan_usage.forget("plan")
    a, b = await asyncio.gather(hub.usage(), hub.usage())
    assert [x for x in a["agents"] if x["engine"] == "plan"] == [x for x in b["agents"] if x["engine"] == "plan"]
    assert len(hub.deletes.read_text().split()) == 4 + 1 + 1  # the first checks, the refresh, the shared one


async def test_agents_on_a_profile_or_signed_out_are_not_asked(hub):
    hub._profile_of = lambda engine: SimpleNamespace(name="OpenRouter") if engine.id == "plan" else None
    hub._signed_in = lambda engine: False if engine.id == "status" else None
    agents = {a["engine"]: a for a in (await hub.usage())["agents"]}
    assert agents["plan"] == {"engine": "plan", "name": "Plan", "state": "profile", "profile": "OpenRouter"}
    assert agents["status"] == {"engine": "status", "name": "Status", "state": "signed_out"}
    assert "plan" not in hub.plan_usage.results and "status" not in hub.plan_usage.results


def test_the_usage_command_is_picked_from_what_the_agent_offers(tmp_path):
    engine = Engine(id="x", name="X", command=["x"])
    assert pick_command(engine, ["status", "usage"]) == "usage"
    assert pick_command(engine, ["review", "status"]) == "status"
    assert pick_command(engine, ["review"]) is None
    path = tmp_path / "engines.toml"
    path.write_text('[engines.x]\ncommand = "x"\nusage_command = "/limits"\n')
    assert pick_command(load_engines(path)[0]["x"], []) == "limits"
    path.write_text('[engines.x]\ncommand = "x"\nusage_command = "/usage; rm -rf ~"\n')
    with pytest.raises(ValueError):
        load_engines(path)


async def test_chat_meter_subscription_only_and_missing_limits(hub, monkeypatch):
    from dataclasses import replace
    from unittest.mock import AsyncMock

    engine = replace(hub.settings.engines["plan"], gateway="claude")
    hub.settings.engines["plan"] = engine
    status = {"logged_in": True, "subscription": False}
    monkeypatch.setattr(hub, "_check_login", AsyncMock(return_value=status))
    report = AsyncMock(return_value={"state": "ok", "checked_at": "2026-12-29T04:12:00+00:00",
                                    "text": "### What’s using your limits?\n- **37%** Sessions"})
    monkeypatch.setattr(hub.plan_usage, "get", report)
    async with client(hub) as c:
        path = "/api/usage/plan/meter"
        assert (await c.get(path, headers={"Authorization": ""})).status_code == 401
        assert (await c.get(path)).json()["state"] == "hidden"
        report.assert_not_called()
        status["subscription"] = True
        assert (await c.get(path)).json() == {"state": "unavailable", "windows": []}
        report.return_value["text"] = "**5-hour limit** — **4%**"
        assert (await c.get(path)).json()["windows"] == [{"minutes": 300, "used_percent": 4, "resets_at": None}]
        monkeypatch.setattr(hub, "_profile_of", lambda _: object())
        assert (await c.get(path)).json()["state"] == "hidden"
        assert report.await_count == 2


async def test_report_only_shows_explicit_claude_quota(hub, monkeypatch):
    from dataclasses import replace
    from unittest.mock import AsyncMock

    hub.settings.engines["plan"] = replace(hub.settings.engines["plan"], gateway="claude")
    monkeypatch.setattr(hub, "_signed_in", lambda engine: True)
    report = {"state": "ok", "checked_at": "2026-12-29T04:12:00+00:00", "text": "37% Sessions"}
    monkeypatch.setattr(hub.plan_usage, "get", AsyncMock(return_value=report))
    assert (await hub.usage())["agents"][0]["windows"] == []
    report["text"] += "\n**Weekly · all models** — **62%**"
    assert (await hub.usage())["agents"][0]["windows"][0]["used_percent"] == 62
