"""Projects: one list for the chats on Home and the board's cards, and who may change what."""

from __future__ import annotations

import asyncio
import uuid

import httpx
import pytest
from test_board import machine, manager, planned, says, stage  # noqa: F401  (machine is a fixture)
from test_flow import DATABASE_URL, TOKEN, hub, wait_for  # noqa: F401  (hub is the fixture)

from krewd_server import db
from krewd_server.api import create_app
from krewd_server.hub import Conflict, NotFound
from krewd_server.projects import squash
from krewd_server.routines import Invalid

pytestmark = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")


@pytest.fixture
async def client(hub):  # noqa: F811
    app = create_app(hub, TOKEN, lifespan_hub=False)
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test",
                                 headers={"Authorization": f"Bearer {TOKEN}"}) as c:
        yield c


async def chat(hub, text="Say hello", **more):  # noqa: F811
    session = await hub.create_session(text, **more)
    await wait_for(hub, uuid.UUID(session["id"]), "turn_end")
    return session["id"]


async def names(hub):  # noqa: F811
    return [p["name"] for p in await hub.list_projects()]


async def project_of(hub, session_id):  # noqa: F811
    """As the apps read it: by its id in the list, so a deleted project is none."""
    pid = (await hub.get_session(uuid.UUID(session_id)))["project_id"]
    return next((p["name"] for p in await hub.list_projects() if p["id"] == pid), None)


async def card_project(hub, card):  # noqa: F811
    return (await hub.board_get(uuid.UUID(card["id"])))["project"]


async def test_a_name_is_one_project_whatever_its_capitals_or_spaces(hub, client):  # noqa: F811
    a, b, c = [await chat(hub) for _ in range(3)]
    first = (await client.patch(f"/api/sessions/{a}", json={"project": "  Garden \n shed "})).json()
    again = (await client.patch(f"/api/sessions/{b}", json={"project": "GARDENSHED"})).json()
    assert first["project_id"] == again["project_id"] and await names(hub) == ["Garden shed"]
    await client.patch(f"/api/sessions/{c}", json={"project": "C++"})
    await client.patch(f"/api/sessions/{b}", json={"project": "c"})  # other signs are another name
    assert await names(hub) == ["c", "C++", "Garden shed"]  # given last first
    for bad in ("", " \n ", "x" * 61):
        assert (await client.patch(f"/api/sessions/{a}", json={"project": bad})).status_code == 422
    # By id, and out again; any other change leaves it alone.
    out = (await client.patch(f"/api/sessions/{b}", json={"project_id": None})).json()
    assert out["project_id"] is None
    assert (await client.patch(f"/api/sessions/{b}", json={"project_id": first["project_id"]})).json()["project_id"] == first["project_id"]
    assert (await client.patch(f"/api/sessions/{b}", json={"pinned": True})).json()["project_id"] == first["project_id"]
    assert (await client.patch(f"/api/sessions/{b}", json={"project_id": str(uuid.uuid4())})).status_code == 404
    snap = (await client.get("/api/snapshot")).json()
    assert [p["name"] for p in snap["projects"]] == await names(hub)
    assert {s["id"]: s["project_id"] for s in snap["sessions"]}[a] == first["project_id"]


async def test_the_list_goes_out_once_per_change_and_before_the_chat(hub):  # noqa: F811
    a = await chat(hub)
    since = hub.last_seq
    await hub.set_chat_project(uuid.UUID(a), name="Recipe app")
    await hub.set_chat_project(uuid.UUID(a), name="recipe app")
    kinds = [e["kind"] for e in await hub.events(since) if e["kind"] in ("projects", "session")]
    assert kinds == ["projects", "session"]
    assert await hub.pool.fetchval("select count(*) from events where kind = 'projects'") == 1
    before = (await hub.get_session(uuid.UUID(a)))["updated_at"]
    await hub.set_chat_project(uuid.UUID(a))
    assert (await hub.get_session(uuid.UUID(a)))["updated_at"] == before  # not activity: the chat keeps its place


async def test_a_card_and_its_chat_have_the_same_project(hub, machine, client):  # noqa: F811
    card = await planned(hub, "say hello", project="Krewd")
    await stage(hub, card, "progress", "needs")
    assert await project_of(hub, card["id"]) == "Krewd"  # the chat starts in its card's project
    await client.patch(f"/api/sessions/{card['id']}", json={"project": "Home server"})
    assert await card_project(hub, card) == "Home server"
    await client.patch(f"/api/board/cards/{card['id']}", json={"project": "krewd"})
    assert await project_of(hub, card["id"]) == await card_project(hub, card) == "Krewd"
    await client.patch(f"/api/board/cards/{card['id']}", json={"project": None})
    assert await project_of(hub, card["id"]) is None and await card_project(hub, card) is None
    # What a finished card used stays under its project too, also once the card has left the board.
    await hub._note_use(uuid.UUID(card["id"]))
    await client.patch(f"/api/sessions/{card['id']}", json={"project": "Home server"})
    await hub.board_delete(uuid.UUID(card["id"]))
    assert await project_of(hub, card["id"]) == "Home server"
    await client.patch(f"/api/sessions/{card['id']}", json={"project": "Krewd"})
    assert await hub.pool.fetchval("select p.name from board_history h join projects p on p.id = h.project_id") == "Krewd"


async def test_the_manager_fills_in_a_project_but_never_changes_the_owners(hub, machine):  # noqa: F811
    boss = await manager(hub)

    async def plan(card, project):
        return (await hub.board_agent(boss, "plan", {"card": card["id"][:8], "ram": 1, "gpu": 0, "heavy": True, "full": True,
                                                     "why": "x", "project": project}))["text"]

    await hub.board_edit(uuid.UUID((await hub.board_add("one"))["id"]), {"project": "Pine-House"})
    hub.board_hold = True  # nothing starts here
    free = await hub.board_add("a warmer light", assign=True)
    assert "owner picked it" not in await plan(free, "pine house")
    assert await card_project(hub, free) == "Pine-House"  # a known name wins over a new spelling
    await plan(free, "Snow")
    assert await card_project(hub, free) == "Snow"  # its own pick it may change
    # The words of a card are a guess too, not the owner's pick.
    guessed = await hub.board_add("pine house roof", assign=True)
    assert guessed["project"] == "Pine-House" and not guessed["project_locked"]
    await plan(guessed, "Snow")
    assert await card_project(hub, guessed) == "Snow"
    # Picked by hand: with the card, on the card, in its chat, and also when the pick is no project.
    with_card = await hub.board_add("two", assign=True, project="Mine")
    on_card = await hub.board_add("three", assign=True)
    await hub.board_edit(uuid.UUID(on_card["id"]), {"project": "Mine"})
    none = await hub.board_add("pine house four", assign=True)
    await hub.board_edit(uuid.UUID(none["id"]), {"project": None})
    for card, mine in ((with_card, "Mine"), (on_card, "Mine"), (none, None)):
        assert "the owner picked it" in await plan(card, "Snow")
        assert await card_project(hub, card) == mine
        assert (await hub.board_get(uuid.UUID(card["id"])))["planned_at"]  # the rest of the plan counts
    assert "(project picked by the owner)" in await hub.board_text(uuid.UUID(none["id"]))
    # An idea an agent adds is no pick of the owner's.
    by_agent = await hub.board_add("five", project="snow", by="agent")
    assert by_agent["project"] == "Snow" and not by_agent["project_locked"]


async def test_rename_and_delete_reach_chats_cards_and_the_history(hub, machine, client):  # noqa: F811
    card = await planned(hub, "say hello", project="Krewd")
    await stage(hub, card, "progress", "needs")
    await hub._note_use(uuid.UUID(card["id"]))
    loose, other = await chat(hub), await chat(hub)
    await hub.set_chat_project(uuid.UUID(loose), name="Krewd")
    await hub.set_chat_project(uuid.UUID(other), name="Garden shed")
    pid = next(p["id"] for p in await hub.list_projects() if p["name"] == "Krewd")

    taken = await client.patch(f"/api/projects/{pid}", json={"name": "garden SHED"})
    assert taken.status_code == 409 and "already a project" in taken.json()["detail"]
    assert (await client.patch(f"/api/projects/{pid}", json={"name": " "})).status_code == 422
    assert (await client.patch(f"/api/projects/{pid}", json={"name": "KREWD"})).status_code == 200  # only its capitals
    assert (await client.patch(f"/api/projects/{pid}", json={"name": "Krewd app"})).json() == {"id": pid, "name": "Krewd app"}
    assert await project_of(hub, loose) == await project_of(hub, card["id"]) == await card_project(hub, card) == "Krewd app"
    sent = [e["payload"] for e in await hub.events(0) if e["kind"] == "card" and e["payload"]["id"] == card["id"]]
    assert sent[-1]["project"] == "Krewd app"
    assert "(Krewd app)" in (await hub.board_text()).split("What finished cards really used:")[1]

    assert (await client.delete(f"/api/projects/{pid}?unused=true")).json() == {"deleted": False}
    assert (await client.delete(f"/api/projects/{pid}")).json() == {"deleted": True}
    assert await names(hub) == ["Garden shed"]
    assert await project_of(hub, loose) is None and await card_project(hub, card) is None
    assert (await hub.get_session(uuid.UUID(loose)))["id"] == loose  # the chats stay
    assert "Krewd app" not in await hub.board_text()
    assert (await client.delete(f"/api/projects/{pid}")).status_code == 404

    # Undo: what was in it is in it again, but not what got another project meanwhile.
    await hub.set_chat_project(uuid.UUID(loose), name="Garden shed")
    assert (await client.post(f"/api/projects/{pid}/restore")).json()["name"] == "Krewd app"
    assert await project_of(hub, card["id"]) == await card_project(hub, card) == "Krewd app"
    assert await project_of(hub, loose) == "Garden shed"
    assert (await client.post(f"/api/projects/{pid}/restore")).status_code == 404


async def test_undo_of_a_delete_joins_a_new_project_of_that_name(hub):  # noqa: F811
    a, b = await chat(hub), await chat(hub)
    await hub.set_chat_project(uuid.UUID(a), name="Lisbon")
    pid = uuid.UUID((await hub.list_projects())[0]["id"])
    await hub.delete_project(pid)
    await hub.set_chat_project(uuid.UUID(b), name="lisbon")
    back = await hub.restore_project(pid)
    assert back["name"] == "lisbon" and await names(hub) == ["lisbon"]
    assert await project_of(hub, a) == await project_of(hub, b) == "lisbon"


async def test_a_project_without_chats_stays_until_it_is_deleted(hub):  # noqa: F811
    a = await chat(hub)
    await hub.set_chat_project(uuid.UUID(a), name="Lisbon")
    pid = uuid.UUID((await hub.list_projects())[0]["id"])
    await hub.set_chat_project(uuid.UUID(a))
    assert await names(hub) == ["Lisbon"]
    assert await hub.delete_project(pid, unused=True) and await names(hub) == []  # undoing the change that made it
    await hub._projects_clean()
    assert await hub.pool.fetchval("select count(*) from projects") == 1  # a day for Undo
    await hub.pool.execute("update projects set deleted_at = now() - interval '2 days'")
    await hub._projects_clean()
    assert await hub.pool.fetchval("select count(*) from projects") == 0


async def test_side_sessions_start_in_their_parents_project_and_routine_runs_have_none(hub):  # noqa: F811
    parent = await chat(hub)
    await hub.set_chat_project(uuid.UUID(parent), name="Krewd")
    side = await chat(hub, parent_id=uuid.UUID(parent))
    assert await project_of(hub, side) == "Krewd"
    await hub.delete_project(uuid.UUID((await hub.list_projects())[0]["id"]))
    assert (await hub.get_session(uuid.UUID(await chat(hub, parent_id=uuid.UUID(parent)))))["project_id"] is None
    run = await hub._insert_session("Morning mail", "fake", None, False, None, run_chat=True)
    with pytest.raises(Conflict, match="routine"):
        await hub.set_chat_project(run, name="Krewd")
    with pytest.raises(Conflict, match="manager"):
        await hub.set_chat_project(await manager(hub), name="Krewd")


async def test_changes_from_both_sides_at_once_agree(hub, machine):  # noqa: F811
    card = await planned(hub, "say hello")
    await stage(hub, card, "progress", "needs")
    cid = uuid.UUID(card["id"])
    for _ in range(5):
        await asyncio.gather(*(hub.set_chat_project(cid, name=f"Chat {i}") for i in range(4)),
                             *(hub.board_edit(cid, {"project": f"Card {i}"}) for i in range(4)))
        assert await project_of(hub, card["id"]) == await card_project(hub, card) is not None


async def test_rename_needs_a_live_project(hub):  # noqa: F811
    with pytest.raises(NotFound):
        await hub.rename_project(uuid.uuid4(), "X")
    with pytest.raises(Invalid):
        await hub._project_named("  ")


def test_squash():
    assert squash("Little Pine-House!") == "littlepinehouse" and squash("Дом 2") == "дом2" and squash("🌲") == ""


async def test_the_names_on_cards_become_projects(monkeypatch):
    """Version 22 on a version 21 database: the same name in two spellings, a card's chat, a card that left the board."""
    pool = await db.connect(DATABASE_URL)
    try:
        await pool.execute("drop table if exists waits, session_files, projects, board, board_cards, board_history, reminders, alerts, needs_items,"
                           " push_tokens, browser_tabs, proposals, session_agents, routine_triggers, routine_runs,"
                           " routine_versions, routine_notes_history, routines, messages, events, approvals, sessions,"
                           " engines, devices, app_prefs, browser_locations, schema_version cascade")
        with monkeypatch.context() as m:
            m.setattr(db, "MIGRATIONS", {k: v for k, v in db.MIGRATIONS.items() if k < 22})
            await db.migrate(pool)
        ids = [uuid.uuid4() for _ in range(5)]
        for i in ids[:2] + ids[4:]:
            await pool.execute("insert into sessions (id, engine, title) values ($1, 'fake', 't')", i)
        for i, project, chat_id, days in ((0, "krewd", ids[0], 3), (1, None, ids[1], 1), (2, "Krewd", None, 1), (3, " ", None, 1)):
            await pool.execute("insert into board_cards (id, title, project, session_id, updated_at)"
                               " values ($1, 't', $2, $3, now() - make_interval(days => $4))", ids[i], project, chat_id, days)
        await pool.execute("insert into board_history (card_id, title, project, ram, vram, seconds)"
                           " values ($1, 't', 'Garden shed', 1, 1, 1)", ids[4])
        await db.migrate(pool)
        assert {r["name"] for r in await pool.fetch("select name from projects")} == {"Krewd", "Garden shed"}
        find = "select p.name from {} t left join projects p on p.id = t.project_id where t.{} = $1"
        assert [await pool.fetchval(find.format("board_cards", "id"), i) for i in ids[:4]] == ["Krewd", None, "Krewd", None]
        assert [await pool.fetchval(find.format("sessions", "id"), i) for i in (ids[0], ids[1], ids[4])] == ["Krewd", None, "Garden shed"]
        assert await pool.fetchval(find.format("board_history", "card_id"), ids[4]) == "Garden shed"
        assert await pool.fetchval("select max(version) from schema_version") == max(db.MIGRATIONS)
    finally:
        await pool.close()
