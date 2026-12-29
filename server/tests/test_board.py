"""The task board: cards, what starts by itself, stopping, the manager's commands, and moving the board to another agent.

The machine's numbers are the test's own (`hub.measure_use`), so nothing here depends on what else runs."""

from __future__ import annotations

import asyncio
import uuid

import httpx
import pytest
from test_flow import DATABASE_URL, TOKEN, hub, wait_for  # noqa: F401  (hub is the fixture)

from krewd_server import board as board_module
from krewd_server.api import create_app
from krewd_server.board import GB, Taken, Use, krewd_command, match_project, merge_order, title_of
from krewd_server.hub import Conflict
from krewd_server.resources import Proc, Snapshot, Tmux
from krewd_server.routines import Invalid

pytestmark = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")


@pytest.fixture
def machine(hub):  # noqa: F811
    """16 GB of RAM with 12 free, 6 GB of GPU memory with 5 free; `chats`: what each chat takes."""
    state = Use(16 * GB, 12 * GB, 6 * GB, 5 * GB, {})
    hub.measure_use = lambda _chats, _roots: Use(state.ram_total, state.ram_free, state.gpu_total, state.gpu_free, dict(state.chats))
    return state


async def until(check, timeout: float = 10.0):
    deadline = asyncio.get_running_loop().time() + timeout
    while asyncio.get_running_loop().time() < deadline:
        value = await check()
        if value:
            return value
        await asyncio.sleep(0.03)
    raise AssertionError("it did not happen")


async def stage(hub, card, name, state=None):  # noqa: F811
    async def there():
        c = await hub.board_get(uuid.UUID(card["id"]))
        return c if c["stage"] == name and (state is None or c["state"] == state) else None
    return await until(there)


async def manager(hub):  # noqa: F811
    return await hub._manager_chat()


async def planned(hub, text, ram=1.0, gpu=0.0, heavy=False, minutes=10, **more):  # noqa: F811
    """An Assigned card the manager has planned as a full prompt."""
    card = await hub.board_add(text, assign=True, **more)
    await hub.board_agent(await manager(hub), "plan", {
        "card": card["id"][:8], "ram": ram, "gpu": gpu, "heavy": heavy, "minutes": minutes, "full": True, "why": "Ready"})
    hub._look()  # as at the end of the manager's turn
    return card


async def says(hub, card, action, **fields):  # noqa: F811
    return await hub.board_agent(uuid.UUID(card["id"]), action, fields)


def test_words():
    assert title_of("# sound when a block snaps\nmore") == "Sound when a block snaps"
    assert len(title_of("word " * 60)) <= 71
    assert match_project("snow for the little pine house", ["Krewd", "LittlePineHouse"]) == "LittlePineHouse"
    assert match_project("a pine house", ["LittlePineHouse"]) is None
    assert merge_order([1, 2, 3, 4], [4, 3, 1], {2}) == [4, 2, 3, 1]
    assert merge_order([1, 2, 3], [3], set()) == [3, 1, 2]


def test_only_a_plain_board_command_needs_no_ok():
    assert krewd_command('krewd card done --text "ready; try it"')
    assert krewd_command(["bash", "-lc", "krewd board show"])
    for command in ("krewd card done; rm x", "krewd board show > f", 'krewd board say "$(id)"', "krewd board say `id`",
                    "krewd sudo -- ls", "krewd board show\nrm x", "krewd", None, ["krewd", "x"], "krewd board show && ls"):
        assert not krewd_command(command), command


async def test_a_card_runs_in_its_own_chat_and_goes_to_review_when_its_agent_says_done(hub, machine):  # noqa: F811
    card = await planned(hub, "pause then finish")
    running = await stage(hub, card, "progress", "running")
    assert running["session_id"] == card["id"]  # its chat has the card's id
    assert (await hub.get_session(uuid.UUID(card["id"])))["card_id"] == card["id"]
    await says(hub, card, "progress", text="Rendering", n=30, of=60)
    assert (await hub.board_get(uuid.UUID(card["id"])))["progress"] == 50
    await says(hub, card, "done", text="The clip is ready")
    done = await stage(hub, card, "review")
    assert done["line"] == "The clip is ready" and done["state"] is None and done["progress"] is None
    # The prompt went as the owner wrote it, with the card's rules in front of it for the agent.
    user = await wait_for(hub, uuid.UUID(card["id"]), "user")
    assert user["text"] == "pause then finish"
    await until(lambda: hub.pool.fetchval("select count(*) from alerts"))
    await asyncio.sleep(0.2)
    titles = [a["title"] for a in await hub.pool.fetch("select title from alerts")]
    assert titles == ["Ready for review: Pause then finish"]  # one alert, not also the ordinary "finished"
    assert await hub.pool.fetchval("select count(*) from board_history") == 1


async def test_a_turn_that_just_ends_needs_the_owner_and_nothing_else_starts(hub, machine):  # noqa: F811
    first = await planned(hub, "say hello")
    asked = await stage(hub, first, "progress", "needs")
    assert asked["line"] == "Hello world"
    assert asked["blocker"] == {"kind": "review", "text": "Hello world"}
    second = await planned(hub, "the second")
    await hub._fill()
    assert (await hub.board_get(uuid.UUID(second["id"])))["stage"] == "assigned"
    view = (await hub.board_view())["board"]
    assert view["blocked"]["id"] == first["id"] and "needs you" in view["note"]
    # The owner's answer in the chat puts it back to work, and then the next may start beside it.
    await hub.send(uuid.UUID(first["id"]), "pause and go on")
    await stage(hub, first, "progress", "running")
    await stage(hub, second, "progress")


async def test_one_heavy_card_at_a_time_and_only_what_fits(hub, machine):  # noqa: F811
    big = await planned(hub, "hold one", ram=6, heavy=True)
    await stage(hub, big, "progress", "running")
    other = await planned(hub, "hold two", ram=2, heavy=True)
    light = await planned(hub, "hold three", ram=1)
    await stage(hub, light, "progress")  # goes past the heavy one
    third = await planned(hub, "hold four", ram=1)
    await hub._fill()
    for waits in (other, third):
        assert (await hub.board_get(uuid.UUID(waits["id"])))["stage"] == "assigned"
    # What a running card is still expected to take is not free: 12 - 1 margin - 6 - 1 = 4.
    use = await hub.board_use()
    assert hub._room(use, await hub._rows("progress"))[0] == 4 * GB
    machine.chats[uuid.UUID(big["id"])] = Taken(ram=6 * GB)  # it has them now
    machine.ram_free = 6 * GB
    assert hub._room(await hub.board_use(), await hub._rows("progress"))[0] == 4 * GB
    times = (await hub.board_view())["board"]["times"]
    assert big["id"] in times and times[other["id"]] == times[big["id"]]


async def test_a_card_by_hand_is_checked_first(hub, machine):  # noqa: F811
    big = await planned(hub, "hold", ram=6, heavy=True)
    await stage(hub, big, "progress", "running")
    first = await planned(hub, "in line", ram=2, heavy=True)
    mine = await planned(hub, "mine", ram=9, heavy=True)
    answer = await hub.board_start(uuid.UUID(mine["id"]))
    assert answer["started"] is False
    check = answer["check"]
    assert check["reason"] == "memory" and "9 GB of RAM and only 5 GB" in check["text"]
    assert check["ahead_of"] == "In line" and 9 <= check["minutes"] <= 10
    await hub.board_start(uuid.UUID(mine["id"]), "wait")
    assert [c["title"] for c in map(dict, await hub._rows("assigned"))] == ["Mine", "In line"]
    assert (await hub.board_start(uuid.UUID(mine["id"]), "now"))["started"] is True
    assert first["stage"] == "assigned"


async def test_the_owner_picks_what_stops_and_the_card_starts(hub, machine):  # noqa: F811
    big = await planned(hub, "hold", ram=6, heavy=True)
    await stage(hub, big, "progress", "running")
    outside = await hub.create_session("hold outside")
    await wait_for(hub, uuid.UUID(outside["id"]), "turn_start")
    machine.chats = {uuid.UUID(big["id"]): Taken(ram=6 * GB), uuid.UUID(outside["id"]): Taken(ram=2 * GB)}
    machine.ram_free = 4 * GB
    mine = await planned(hub, "pause mine", ram=8, heavy=True)
    stops = await hub.board_stops(uuid.UUID(mine["id"]))
    assert [(i["session_id"], i["enough"]) for i in stops["items"]] == [(big["id"], True), (outside["id"], False)]
    assert stops["items"][1]["card_id"] is None  # not on the board, but it can stop
    await hub.board_agent(await manager(hub), "suggest-stop",
                          {"card": mine["id"][:8], "target": big["id"][:8], "why": "It goes on at frame 212"})
    assert (await hub.board_stops(uuid.UUID(mine["id"])))["suggest"]["session_id"] == big["id"]

    async def close_programs(session_id):
        machine.chats, machine.ram_free = {}, 10 * GB
        return []
    hub._close_programs = close_programs
    waiting = await hub.send(uuid.UUID(big["id"]), "and then this", delivery="queue")
    answer = await hub.board_stop_for(uuid.UUID(mine["id"]), uuid.UUID(big["id"]))
    assert answer["started"] is True
    paused = await hub.board_get(uuid.UUID(big["id"]))
    assert paused["stage"] == "paused" and "Pause mine" in paused["line"] and paused["parked"]
    # Its agent session closed and reopens when it goes on, with the message that waited.
    await stage(hub, mine, "progress", "running")
    await says(hub, mine, "done", text="ok")
    await stage(hub, mine, "review")
    assert (await hub.board_start(uuid.UUID(big["id"])))["started"]
    await wait_for(hub, uuid.UUID(big["id"]), "message", lambda p: p["id"] == str(waiting["id"]) and p["state"] == "delivered")


async def test_a_sketch_waits_for_the_owners_ok_on_the_prompt(hub, machine):  # noqa: F811
    card = await hub.board_add("snap sound?", assign=True)
    await hub._fill()
    assert (await hub.board_get(uuid.UUID(card["id"])))["stage"] == "assigned"  # not planned: never by itself
    chat = await manager(hub)
    with pytest.raises(Invalid):
        await hub.board_agent(chat, "plan", {"card": card["id"], "ram": 1, "gpu": 0})
    plan = {"card": card["id"], "ram": 1, "gpu": 0, "heavy": False, "prompt": "Play a snap sound. pause", "guessed": "One sound"}
    await hub.board_agent(chat, "plan", plan)
    await hub._fill()
    waiting = await hub.board_get(uuid.UUID(card["id"]))
    assert waiting["stage"] == "assigned" and waiting["prompt_state"] == "check" and waiting["guessed"] == "One sound"
    await hub.board_approve(uuid.UUID(card["id"]))
    await stage(hub, card, "progress")
    assert (await wait_for(hub, uuid.UUID(card["id"]), "user"))["text"] == "Play a snap sound. pause"


async def test_changes_to_a_finished_card_wait_for_the_heavy_one_or_go_now(hub, machine):  # noqa: F811
    done = await planned(hub, "pause it", heavy=True)
    await stage(hub, done, "progress", "running")
    await says(hub, done, "done", text="ready")
    await stage(hub, done, "review")
    big = await planned(hub, "hold", ram=2, heavy=True)
    await stage(hub, big, "progress", "running")
    line = await planned(hub, "in line", heavy=True)
    sid = uuid.UUID(done["id"])
    message = await hub.send(sid, "make it bigger")
    assert message["parked"] and message["state"] == "queued"
    card = await hub.board_get(sid)
    assert card["stage"] == "assigned" and card["came_from"] == "review"
    assert [str(c["id"]) for c in await hub._rows("assigned")] == [done["id"], line["id"]]
    # Taken back: the card is finished again. Put back: it waits again, in front.
    await hub.withdraw(sid, uuid.UUID(message["id"]))
    assert (await hub.board_get(sid))["stage"] == "review"
    await hub.restore(sid, uuid.UUID(message["id"]))
    assert (await hub.board_get(sid))["stage"] == "assigned"
    # Now, beside the heavy one: both messages go, in order.
    await hub.send(sid, "hold: and red", when="now")
    await stage(hub, done, "progress", "running")
    async def went():
        return await hub.pool.fetchval("select count(*) from messages where session_id = $1 and state = 'delivered'", sid) == 3
    await until(went)


async def finished(hub, text="pause it", **more):  # noqa: F811
    card = await planned(hub, text, **more)
    await stage(hub, card, "progress", "running")
    await says(hub, card, "done", text="The clip is ready")
    await stage(hub, card, "review")
    sid = uuid.UUID(card["id"])
    async def tidied():
        told = await hub.pool.fetchval("select 1 from alerts where session_id = $1", sid)
        return told and sid not in hub.board_tidying
    await until(tidied)  # its programs are closed and the next card was looked for
    return card, sid


async def test_an_answer_about_a_finished_card_takes_it_back_to_where_it_was(hub, machine):  # noqa: F811
    card, sid = await finished(hub)
    await planned(hub, "hold", heavy=True)
    await until(lambda: hub.pool.fetchval("select count(*) from board_cards where stage = 'progress'"))
    asked = "select count(*) from messages where purpose = 'manager'"
    before = await hub.pool.fetchval(asked)
    for where in ("review", "done"):
        await hub.board_move(sid, where)
        await hub.send(sid, "pause: is it safe?", when="now")
        await stage(hub, card, "progress", "running")
        back = await stage(hub, card, where)
        assert back["line"] == "The clip is ready" and back["state"] is None
    await until(lambda: hub.pool.fetchval("select count(*) = 2 from alerts where title = 'Pause it'"))
    assert not await hub.pool.fetchval("select count(*) from alerts where title like 'Needs you%'")
    assert await hub.pool.fetchval(asked) == before


async def test_a_message_sent_while_the_answer_ends_goes_on_with_the_card(hub, machine):  # noqa: F811
    card, sid = await finished(hub)
    real, sent, closed = hub._only_answered, [], []

    async def slow(rt):
        answered = await real(rt)
        if not sent:
            sent.append(await hub.send(sid, "hold: and red"))
        return answered

    async def close(session_id):
        closed.append(session_id)
        return []
    hub._only_answered, hub._close_programs = slow, close
    await hub.send(sid, "pause: is it safe?")
    async def went():
        return await hub.pool.fetchval("select state from messages where id = $1", uuid.UUID(sent[0]["id"])) == "delivered" if sent else False
    await until(went)
    await stage(hub, card, "progress", "running")
    assert not closed  # nothing of the new turn is closed


async def test_a_question_that_waited_in_line_takes_the_card_back_too(hub, machine):  # noqa: F811
    card, sid = await finished(hub, heavy=True)
    big = await planned(hub, "hold", heavy=True)
    await stage(hub, big, "progress", "running")
    assert (await hub.send(sid, "pause: is it safe?"))["parked"]
    await hub.board_move(uuid.UUID(big["id"]), "paused")
    await stage(hub, card, "progress", "running")
    assert (await stage(hub, card, "review"))["line"] == "The clip is ready"


async def test_after_a_question_a_finished_card_still_needs_the_owner_when_it_should(hub, machine):  # noqa: F811
    card, sid = await finished(hub)
    # The agent asks something: that is never lost.
    await hub.send(sid, "pause: make it blue")
    await stage(hub, card, "progress", "running")
    await says(hub, card, "needs", text="Which blue?")
    assert (await stage(hub, card, "progress", "needs"))["line"] == "Which blue?"
    # From here on it is work again: an end without a word needs the owner.
    await hub.send(sid, "pause: dark blue")
    await stage(hub, card, "progress", "running")
    await stage(hub, card, "progress", "needs")


@pytest.mark.parametrize("new", [True, False])
async def test_a_program_the_answer_started_keeps_the_card_with_the_owner(hub, machine, new):  # noqa: F811
    card, sid = await finished(hub)
    start = 2**60 if new else 1
    proc = Proc(4_000_000, 1, start, "blender", "blender -b", GB)
    snap = Snapshot(16 * GB, 12 * GB, 0, 0, None, {proc.pid: proc}, Tmux())
    closed = []

    async def close(session_id):
        closed.append(session_id)
        return []
    hub._close_programs = close
    hub.measure_use = lambda _chats, _roots: Use(16 * GB, 12 * GB, 0, 0, {sid: Taken(GB, 0, {proc.pid})}, snap)
    await hub.send(sid, "pause: render it again")
    await stage(hub, card, "progress", "running")
    await (stage(hub, card, "progress", "needs") if new else stage(hub, card, "review"))
    await asyncio.sleep(0.2)
    assert not closed  # what the agent had left running for the owner stays


async def test_the_manager_is_asked_when_a_card_ends_and_its_answer_counts(hub, machine):  # noqa: F811
    asked = []
    real = hub._ask_manager

    async def ask(kind, text, card_id=None):
        asked.append(kind)
        return kind != "finished" or await real(kind, "pause", card_id)
    hub._ask_manager = ask
    first = await planned(hub, "pause a", heavy=True, ram=2)
    await stage(hub, first, "progress", "running")
    second, third = await planned(hub, "hold b", heavy=True, ram=2), await planned(hub, "hold c", heavy=True, ram=2)
    await says(hub, first, "done", text="ready")
    await until(lambda: asyncio.sleep(0, "finished" in asked))
    chat = await manager(hub)
    await wait_for(hub, chat, "turn_start")
    await hub._fill()
    assert (await hub.board_get(uuid.UUID(second["id"])))["stage"] == "assigned"  # the manager decides first
    await hub.board_agent(chat, "next", {"card": third["id"][:8]})
    assert (await hub.board_get(uuid.UUID(third["id"])))["stage"] == "progress"
    with pytest.raises(Conflict, match="does not fit"):
        await hub.board_agent(chat, "next", {"card": second["id"][:8]})
    assert (await hub.board_view())["board"]["wakes_today"] == 1
    # Switched off, the board follows its order without it.
    await hub.board_settings({"wakes": False})
    asked.clear()
    await hub.board_pause(uuid.UUID(third["id"]))
    await stage(hub, second, "progress")
    assert asked == []


async def managing(hub, kind, *actions, card=None, text="pause"):  # noqa: F811
    """A turn of the manager that does `actions`; the board's alerts it gave: (kind, title, body, card)."""
    await hub.pool.execute("delete from alerts")
    chat = await manager(hub)
    before = await hub.pool.fetchval("select coalesce(max(seq), 0) from events")
    assert await hub._ask_manager(kind, text, uuid.UUID(card["id"]) if card else None)
    await until(lambda: hub.pool.fetchval(
        "select 1 from events where session_id = $1 and kind = 'turn_start' and seq > $2", chat, before))
    for action, fields in actions:
        await hub.board_agent(chat, action, fields)
    async def over():
        return await hub.pool.fetchval("select 1 from messages where session_id = $1 and meta->>'over' is null", chat) is None
    await until(over)
    await asyncio.sleep(0.2)
    return [(a["kind"], a["title"], a["body"], a["ref_id"]) for a in await hub.pool.fetch(
        "select * from alerts where session_id is null or session_id = $1 order by created_at", chat)]


def sketch(card, prompt="Do it well.", why="Needs your OK"):
    return "plan", {"card": card["id"][:8], "ram": 1, "gpu": 0, "minutes": 5, "prompt": prompt, "why": why}


async def test_after_a_sweep_the_owner_hears_once_what_waits_for_them(hub, machine):  # noqa: F811
    assert await managing(hub, "sweep", ("say", {"text": "All in order"})) == [("board_done", "Sweep done", "All in order", None)]
    a = await hub.board_add("copy button", assign=True)
    assert await managing(hub, "sweep", sketch(a)) == [("board", "Prompt to check: Copy button", "Needs your OK", a["id"])]
    b = await hub.board_add("new icon", assign=True)
    ask = ("plan", {"card": b["id"][:8], "ask": "Which colour?"})
    # The first still waits for the owner's OK: a sweep they asked for says so again.
    [(kind, title, body, ref)] = await managing(hub, "sweep", ask)
    assert (kind, title, ref) == ("board", "The board needs you", None)
    assert body == "1 question for you: “New icon”; 1 prompt to check: “Copy button”"


async def test_a_reply_on_a_card_is_answered_with_an_alert(hub, machine):  # noqa: F811
    a = await hub.board_add("copy button", assign=True)
    answer = ("answer", {"card": a["id"][:8], "text": "It is next."})
    assert await managing(hub, "reply", answer, card=a) == [("board", "The manager answered: Copy button", "It is next.", a["id"])]
    assert await managing(hub, "reply", card=a) == [("board_done", "The manager read your reply", "Copy button", a["id"])]
    # A new prompt matters more than the answer that came with it: one alert, for the prompt.
    assert await managing(hub, "reply", sketch(a), answer, card=a) == [("board", "Prompt to check: Copy button", "Needs your OK", a["id"])]
    # The prompt still waits, but what is new is the answer.
    assert await managing(hub, "reply", answer, card=a) == [("board", "The manager answered: Copy button", "It is next.", a["id"])]


async def test_a_manager_that_woke_by_itself_tells_only_what_needs_the_owner(hub, machine):  # noqa: F811
    a = await hub.board_add("copy button", assign=True)
    assert await managing(hub, "finished", sketch(a)) == [("board", "Prompt to check: Copy button", "Needs your OK", a["id"])]
    assert await managing(hub, "finished", sketch(a, why="Later now")) == []  # the same prompt again is no news
    assert await managing(hub, "failed", ("answer", {"card": a["id"][:8], "text": "It crashed."}), card=a) == []
    assert await managing(hub, "stop", card=a) == []  # the owner is looking at that list


async def test_the_owner_hears_that_the_manager_failed_or_could_not_run(hub, machine):  # noqa: F811
    [(kind, title, body, _)] = await managing(hub, "sweep", text="pause crash")
    assert (kind, title) == ("board", "The manager stopped") and body
    a = await hub.board_add("copy button", assign=True)
    await hub.pool.execute("delete from alerts")
    hub._problem = lambda _engine: "signed out"
    for _ in range(2):  # said once, not at every card that ends
        assert not await hub._ask_manager("finished", "x", uuid.UUID(a["id"]))
    with pytest.raises(Conflict, match="signed out"):
        await hub.board_sweep()
    assert [r["title"] for r in await hub.pool.fetch("select title from alerts")] == ["The manager cannot run"]


async def test_only_the_manager_plans_and_only_a_cards_chat_reports(hub, machine):  # noqa: F811
    session = await hub.create_session("hello")
    sid = uuid.UUID(session["id"])
    card = await hub.board_add("idea", assign=True)
    for action, fields in (("plan", {"card": card["id"], "ram": 1, "gpu": 0, "full": True}), ("order", {"cards": [card["id"]]}),
                           ("next", {"card": "none"}), ("done", {"text": "x"})):
        with pytest.raises(Conflict):
            await hub.board_agent(sid, action, fields)
    added = await hub.board_agent(sid, "add", {"text": "found while working"})
    assert added["card"]["stage"] == "backlog" and added["card"]["created_by"] == "agent"


async def test_the_owners_order_wins(hub, machine):  # noqa: F811
    await hub.board_settings({"wakes": False})
    machine.ram_free = 0
    a, b, c, d = [await planned(hub, f"card {n}") for n in "abcd"]
    await hub.board_move(uuid.UUID(c["id"]), "assigned", before=uuid.UUID(a["id"]), placed=True)
    order = [r["title"] for r in await hub._rows("assigned")]
    assert order == ["Card c", "Card a", "Card b", "Card d"]
    await hub.board_agent(await manager(hub), "order", {"cards": [d["id"], b["id"], c["id"]]})
    assert [r["title"] for r in await hub._rows("assigned")] == ["Card c", "Card d", "Card b", "Card a"]
    await hub.board_edit(uuid.UUID(a["id"]), {"urgent": True})
    assert (await hub._rows("assigned"))[0]["title"] == "Card a"


async def test_the_board_moves_to_another_agent_with_its_running_cards(hub, machine):  # noqa: F811
    first = await planned(hub, "hold")
    await stage(hub, first, "progress", "running")
    waits = await planned(hub, "say hi")
    await stage(hub, waits, "progress", "needs")
    chat = await manager(hub)
    view = await hub.board_engine("native")
    assert view["engine"] == "native"

    async def moved():
        return {(await hub.get_session(uuid.UUID(s)))["engine"] for s in (first["id"], waits["id"], str(chat))} == {"native"}
    await until(moved)
    # The running one was told to go on, in the same chat; the one that needs the owner still waits for them.
    sent = await until(lambda: hub.pool.fetchval(
        "select text from messages where session_id = $1 and purpose = 'board' and state = 'delivered'", uuid.UUID(first["id"])))
    assert "moved the whole board" in sent
    await wait_for(hub, uuid.UUID(first["id"]), "text", lambda p: "briefed" in p["text"])
    assert (await hub.board_get(uuid.UUID(waits["id"])))["state"] == "needs"
    assert not await hub.pool.fetchval("select 1 from messages where session_id = $1 and purpose = 'board'", uuid.UUID(waits["id"]))
    # The manager starts empty there, and is told nothing: the board is its memory.
    row = await hub.pool.fetchrow("select agent_session, carry from sessions where id = $1", chat)
    assert row["agent_session"] is None and row["carry"] is None


async def test_running_cards_may_finish_on_their_agent(hub, machine):  # noqa: F811
    card = await planned(hub, "hold")
    await stage(hub, card, "progress", "running")
    await hub.board_engine("native", "finish")
    assert (await hub.get_session(uuid.UUID(card["id"])))["engine"] == "fake"
    await hub.board_pause(uuid.UUID(card["id"]))
    await hub.board_start(uuid.UUID(card["id"]))

    async def moved():
        return (await hub.get_session(uuid.UUID(card["id"])))["engine"] == "native"
    await until(moved)  # when it goes on, it goes on with the board's agent


async def test_stop_in_the_chat_pauses_the_card(hub, machine):  # noqa: F811
    card = await planned(hub, "hold")
    await stage(hub, card, "progress", "running")
    await hub.cancel(uuid.UUID(card["id"]))
    assert (await stage(hub, card, "paused"))["line"] == "You stopped it"


async def test_a_card_waiting_for_a_program_is_woken_when_it_ends(hub, machine, monkeypatch):  # noqa: F811
    monkeypatch.setattr(board_module, "QUIET", -1)
    card = await planned(hub, "pause render")
    await stage(hub, card, "progress", "running")
    await says(hub, card, "wait", text="Rendering frames")
    assert (await stage(hub, card, "progress", "background"))["line"] == "Rendering frames"
    await hub._board_tick()
    text = await until(lambda: hub.pool.fetchval(
        "select text from messages where session_id = $1 and purpose = 'board'", uuid.UUID(card["id"])))
    assert "Rendering frames" in text


async def test_after_a_restart_a_cut_off_card_needs_the_owner(hub, machine):  # noqa: F811
    card = await planned(hub, "hold")
    await stage(hub, card, "progress", "running")
    await hub._board_recover({uuid.UUID(card["id"])})
    c = await hub.board_get(uuid.UUID(card["id"]))
    assert c["state"] == "needs" and "restarted" in c["line"]


async def test_deleting_a_card_keeps_its_chat_and_deleting_the_chat_keeps_the_idea(hub, machine):  # noqa: F811
    card = await planned(hub, "hold")
    await stage(hub, card, "progress", "running")
    await hub.board_delete(uuid.UUID(card["id"]))
    assert (await hub.get_session(uuid.UUID(card["id"])))["card_id"] is None
    other = await planned(hub, "hold")
    await stage(hub, other, "progress", "running")
    await hub.delete_session(uuid.UUID(other["id"]))
    back = await hub.board_get(uuid.UUID(other["id"]))
    assert back["stage"] == "backlog" and back["session_id"] is None
    assert (await hub.old_chats(3650, "recent"))["kept"]["working"] >= 1  # the manager's chat is never offered


async def test_board_api(hub, machine):  # noqa: F811
    app = create_app(hub, TOKEN, lifespan_hub=False)
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test",
                                 headers={"Authorization": f"Bearer {TOKEN}"}) as client:
        up = await client.post("/api/attachments", params={"name": "a.txt"}, content=b"hi")
        body = {"text": "look at this", "client_id": "c1", "urgent": True}
        if up.status_code < 300:
            body["attachments"] = [up.json()["id"]]
        made = await client.post("/api/board/cards", json=body)
        assert made.status_code == 201, made.text
        assert (await client.post("/api/board/cards", json=body)).json()["id"] == made.json()["id"]  # sent twice: one card
        # Sent again with other words (its answer got lost, the owner wrote on): the new words count, still one card.
        plain = (await client.post("/api/board/cards", json={"text": "first", "client_id": "c2"})).json()
        again = (await client.post("/api/board/cards", json={"text": "first and more", "client_id": "c2"})).json()
        assert again["id"] == plain["id"] and again["idea"] == "first and more"
        assert (await client.delete(f"/api/board/cards/{plain['id']}")).status_code == 204
        assert (await client.post("/api/board/cards", json={"text": "  "})).status_code == 422
        cid = made.json()["id"]
        edited = await client.patch(f"/api/board/cards/{cid}", json={"title": "Mine", "project": "Krewd"})
        assert edited.json()["title"] == "Mine" and edited.json()["idea"].startswith("look at this")
        snap = (await client.get("/api/snapshot")).json()
        assert snap["board"]["cards"][0]["id"] == cid and snap["board"]["board"]["projects"] == ["Krewd"]
        assert (await client.get("/api/board/resources")).json()["ram_used"] == 4 * GB
        assert (await client.patch("/api/board/settings", json={"context_limit": 5})).status_code == 422
        assert (await client.patch("/api/board/settings", json={"context_limit": 200000})).json()["context_limit"]["value"] == 200000
        assert (await client.post(f"/api/board/cards/{cid}/move", json={"stage": "review"})).status_code == 409
        assert (await client.post(f"/api/board/cards/{cid}/start", json={})).json()["started"] is True
        assert (await client.get("/api/board/cards/" + str(uuid.uuid4()))).status_code == 404
        assert (await client.delete(f"/api/board/cards/{cid}")).status_code == 204
        events = [e for e in await hub.events(0) if e["kind"] == "card" and e["payload"]["id"] == cid]
        assert len(events) == 1 and events[0]["payload"]["deleted"]  # older copies are trimmed


async def test_a_card_an_agent_adds_shows_in_its_chat(hub, machine):  # noqa: F811
    """Any chat, on the board or not: `turn_end` names the cards the turn made, the alert too, and the card its chat."""
    chat = await hub.create_session("pause and look into it", title="Look into it")
    sid = uuid.UUID(chat["id"])
    await wait_for(hub, sid, "turn_start")
    one = (await hub.board_agent(sid, "add", {"text": "Build it", "title": "The build"}))
    two = (await hub.board_agent(sid, "add", {"text": "Test it on a phone"}))["card"]
    assert "under your reply" in one["text"]
    one = one["card"]
    assert one["from_chat"]["id"] == chat["id"] and one["stage"] == "backlog"
    end = await wait_for(hub, sid, "turn_end")
    assert end["cards"] == [{"id": one["id"], "title": "The build"}, {"id": two["id"], "title": "Test it on a phone"}]
    alert = await until(lambda: hub.pool.fetchrow("select body from alerts where kind = 'finished'"))
    assert alert["body"].endswith("\n+ 2 cards in Backlog: The build, Test it on a phone")
    # Told once: the next turn has none.
    seq = hub.last_seq
    await hub.send(sid, "say hello")
    ends = await until(lambda: _ends(hub, sid, seq))
    assert "cards" not in ends[0]
    # The owner's own cards and one added outside a chat come from nowhere.
    assert (await hub.board_add("mine"))["from_chat"] is None
    assert (await hub.board_agent(None, "add", {"text": "from a terminal"}))["card"]["from_chat"] is None
    # With its chat gone the card stays, and the apps hear that the way back is gone.
    await hub.delete_session(sid)
    assert (await hub.board_get(uuid.UUID(one["id"])))["from_chat"] is None
    told = [e["payload"] for e in await hub.events(seq) if e["kind"] == "card" and e["payload"]["id"] == one["id"]]
    assert told[-1]["from_chat"] is None


async def _ends(hub, sid, seq):  # noqa: F811
    return [e["payload"] for e in await hub.events(seq, sid) if e["kind"] == "turn_end"]


async def test_the_review_alert_names_the_next_card(hub, machine):  # noqa: F811
    card = await planned(hub, "pause then finish")
    await stage(hub, card, "progress", "running")
    made = (await says(hub, card, "add", text="The build"))["card"]
    assert made["from_chat"] == {"id": card["id"], "title": (await hub.get_session(uuid.UUID(card["id"])))["title"]}
    await says(hub, card, "done", text="The mock is ready")
    done = await stage(hub, card, "review")
    assert done["line"] == "The mock is ready"  # the board's line stays short
    alert = await until(lambda: hub.pool.fetchrow("select title, body from alerts"))
    assert alert["title"].startswith("Ready for review") and alert["body"] == "The mock is ready\n+ 1 card in Backlog: The build"


async def test_a_card_made_in_a_turn_a_restart_cut_off_still_shows(hub, machine):  # noqa: F811
    chat = await hub.create_session("hold", title="Cut off")
    sid = uuid.UUID(chat["id"])
    await wait_for(hub, sid, "turn_start")
    made = (await hub.board_agent(sid, "add", {"text": "Go on later"}))["card"]
    await hub._recover()
    assert (await wait_for(hub, sid, "turn_end"))["cards"] == [{"id": made["id"], "title": "Go on later"}]


async def test_cards_from_before_find_the_chat_that_made_them(hub):  # noqa: F811
    """Version 24's look back: the tool call that got "Added to the Backlog: ... (<id>)"; nothing for the others."""
    from importlib import resources as files

    a, b = [uuid.UUID((await hub.create_session("say hello", title=t))["id"]) for t in ("A", "B")]
    found, lost, mine = [(await hub.board_add(t, by=by))["id"] for t, by in (("x", "agent"), ("y", "agent"), ("z", "owner"))]
    said = f"```\nAdded to the Backlog: x ({found[:8]})\n```"
    await hub.emit(a, "tool", {"tool_call_id": "1", "output": said})
    await hub.emit(b, "tool", {"tool_call_id": "2", "output": said})  # quoted later in another chat: the first one counts
    await hub.pool.execute(files.files("krewd_server").joinpath("schema_v24.sql").read_text())
    rows = {str(r["id"]): r["from_session"] for r in await hub.pool.fetch("select id, from_session from board_cards")}
    assert rows == {found: a, lost: None, mine: None}


async def test_every_automatic_start_waits_for_stopping_card(hub):
    assert hub._automatic_block([{"state": "stopping", "title": "Render"}]) == "Wait for “Render” to stop"
    assert not hub._automatic_block([])


async def test_manager_recovery_preserves_original_operation(hub, machine):
    await managing(hub, "sweep", text="pause crash")
    async def failed():
        return next((w for w in await hub.list_waits() if w["manager"]), None)
    row = await until(failed)
    assert (await hub.board_view())["board"]["status"] == "failed"
    sid = uuid.UUID(row["session_id"])
    info = (await hub._wait_row(uuid.UUID(row["id"])))["recovery"]
    purpose, text, meta = await hub.retry_prompt(sid, info)
    assert purpose == "manager" and meta["kind"] == "sweep" and "over" not in meta and "pause crash" in text
    # A separate operation finishing must not swallow this failure.
    await hub._waits_settled(sid, [uuid.uuid4()], "end_turn", False, "manager")
    assert (await failed())["id"] == row["id"]
    # Restore the same operation with the fake crash removed and verify the real delivery.
    await hub.pool.execute("update messages set text='retry the sweep' where id=$1", uuid.UUID(info["origin"]))
    await hub.wake_now(uuid.UUID(row["id"]))
    await until(lambda: hub.pool.fetchval("select swept_at from board"))
    await until(lambda: hub.pool.fetchval("select status='done' from waits where id=$1", uuid.UUID(row["id"])))
    assert not await failed()
