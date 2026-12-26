"""The context limit of a Claude agent: what it is started with, and the window the apps' context ring shows."""

from __future__ import annotations

import asyncio
import json
import uuid

import pytest

from krewd_server import context
from krewd_server.config import Engine
from krewd_server.hub import Hub
from test_profiles import client, fake_claude, fake_codex, gateway, managed, reply_to  # noqa: F401 (fixtures)

M = 1_000_000


def engine(**env: str) -> Engine:
    return Engine(id="c", name="C", command=["c"], env=env, gateway="claude")


def test_a_limit_reads_as_claude_reads_it():
    assert [context.tokens(v) for v in ("300000", 300000, " 50000 ", "abc", "", "-1", "0", None)] == [
        300_000, 300_000, 100_000, None, None, None, None, None]
    assert context.default(engine()) == 400_000
    assert context.default(engine(CLAUDE_CODE_AUTO_COMPACT_WINDOW="250000")) == 250_000


def test_the_window_shown_is_never_larger_than_the_limit_or_the_models_own():
    assert context.shown({"used": 5, "size": M, "cost": 1}, 400_000) == {"used": 5, "size": 400_000, "cost": 1}
    assert context.shown({"used": 5, "size": 200_000}, 400_000) == {"used": 5, "size": 200_000}
    assert context.shown({"used": 5, "size": M}, None) == {"used": 5, "size": M}
    assert context.shown(None, 400_000) is None and context.shown({"used": 5}, 400_000) == {"used": 5}


def test_claudes_own_settings_files_win_only_through_their_env(tmp_path):
    user = tmp_path / "home.json"
    assert context.from_settings(user, tmp_path) == (False, None)
    user.write_text(json.dumps({"autoCompactWindow": 300_000}))
    assert context.from_settings(user, tmp_path) == (False, None)
    user.write_text(json.dumps({"env": {context.VARIABLE: "300000"}}))
    assert context.from_settings(user, tmp_path) == (True, 300_000)
    (tmp_path / ".claude").mkdir()
    (tmp_path / ".claude" / "settings.json").write_text(json.dumps({"env": {context.VARIABLE: "50000"}}))
    assert context.from_settings(user, tmp_path) == (True, 100_000)
    (tmp_path / ".claude" / "settings.local.json").write_text("not json")
    assert context.from_settings(user, tmp_path) == (True, 100_000)


async def usage(hub: Hub, chat: dict) -> dict:
    return (await hub.get_session(uuid.UUID(chat["id"])))["usage"]


async def sizes(hub: Hub, chat: dict) -> list[int]:
    """The window of every state of the chat sent to the apps from now on (only the newest is kept, so watch)."""
    seen: list[int] = []
    send = hub.emit

    async def emit(session_id, kind, payload, *args, **kwargs):
        if kind == "session" and payload["id"] == chat["id"] and payload["usage"]:
            seen.append(payload["usage"]["size"])
        return await send(session_id, kind, payload, *args, **kwargs)

    hub.emit = emit  # type: ignore[method-assign]
    return seen


async def test_the_ring_keeps_the_limit_when_the_turn_ends_with_the_models_window(managed):  # noqa: F811
    _, chat = await reply_to(managed, "fake", "env CLAUDE_CODE_AUTO_COMPACT_WINDOW")
    seen = await sizes(managed, chat)
    await reply_to(managed, "fake", f"window {M}", session=chat)
    assert await usage(managed, chat) == {"used": 100_000, "size": 400_000}
    assert seen and set(seen) == {400_000}

    async with client(managed) as c:
        r = await c.put("/api/agents/fake/context-limit", json={"limit": 300_000})
        assert r.status_code == 200 and r.json()["context_limit"] == {
            "value": 300_000, "default": 400_000, "min": 100_000, "max": M, "override": None, "waiting": False}
        assert (await usage(managed, chat))["size"] == 300_000 == seen[-1]  # an idle chat's ring follows at once
        seen.clear()
        assert (await reply_to(managed, "fake", "env CLAUDE_CODE_AUTO_COMPACT_WINDOW", session=chat))[0] == "300000"
        await reply_to(managed, "fake", f"window {M}", session=chat)
        assert await usage(managed, chat) == {"used": 100_000, "size": 300_000}
        assert set(seen) == {300_000}

        await reply_to(managed, "fake", "window 200000", session=chat)  # a model with a smaller window of its own
        assert (await usage(managed, chat))["size"] == 200_000

        r = await c.put("/api/agents/fake/context-limit", json={"limit": None})
        assert r.json()["context_limit"]["value"] == 400_000
        for bad in (99_999, M + 1, 0, "many"):
            assert (await c.put("/api/agents/fake/context-limit", json={"limit": bad})).status_code == 422


async def test_a_running_turn_keeps_its_limit_until_it_ends(managed):  # noqa: F811
    _, chat = await reply_to(managed, "fake", f"window {M}")
    sid = uuid.UUID(chat["id"])
    turn = asyncio.create_task(reply_to(managed, "fake", f"window {M} pause", session=chat))
    for _ in range(100):
        if (await usage(managed, chat))["used"] == 90_000:
            break
        await asyncio.sleep(0.02)
    async with client(managed) as c:
        limit = (await c.put("/api/agents/fake/context-limit", json={"limit": 600_000})).json()["context_limit"]
        assert limit["value"] == 600_000 and limit["waiting"] is True
        assert (await usage(managed, chat))["size"] == 400_000
        await turn
        for _ in range(100):
            if (await managed.get_session(sid))["status"] == "idle":
                break
            await asyncio.sleep(0.02)
        assert (await usage(managed, chat))["size"] == 600_000
        agents = (await c.get("/api/agents")).json()["agents"]
        assert next(a for a in agents if a["engine"] == "fake")["context_limit"]["waiting"] is False
    assert (await reply_to(managed, "fake", "env CLAUDE_CODE_AUTO_COMPACT_WINDOW", session=chat))[0] == "600000"


async def test_the_limit_is_kept_over_a_restart(managed):  # noqa: F811
    await managed.set_context_limit("fake", 300_000)
    again = Hub(managed.settings, managed.pool)
    await again.start()
    try:
        assert again.windows["fake"] == 300_000
    finally:
        await again.close()


async def test_claudes_settings_file_wins_and_the_ring_says_the_same(managed, tmp_path):  # noqa: F811
    settings = tmp_path / "claude-settings.json"
    settings.write_text(json.dumps({"env": {context.VARIABLE: "250000"}}))
    object.__setattr__(managed.settings, "claude_settings", settings)
    _, chat = await reply_to(managed, "fake", f"window {M}")
    assert (await usage(managed, chat))["size"] == 250_000
    async with client(managed) as c:
        limit = (await c.put("/api/agents/fake/context-limit", json={"limit": 300_000})).json()["context_limit"]
    assert limit["value"] == 300_000 and limit["override"] == {"value": 250_000}
    assert (await usage(managed, chat))["size"] == 250_000
    assert json.loads(settings.read_text()) == {"env": {context.VARIABLE: "250000"}}  # the owner's file is left alone


async def test_codex_chats_show_what_codex_reports(managed):  # noqa: F811
    _, chat = await reply_to(managed, "cx", f"window {M}")
    assert await usage(managed, chat) == {"used": 100_000, "size": M}
    assert (await reply_to(managed, "cx", "env CLAUDE_CODE_AUTO_COMPACT_WINDOW", session=chat))[0] == "<unset>"
    async with client(managed) as c:
        assert (await c.put("/api/agents/cx/context-limit", json={"limit": 300_000})).status_code == 422
        agents = (await c.get("/api/agents")).json()["agents"]
        assert next(a for a in agents if a["engine"] == "cx")["context_limit"] is None
