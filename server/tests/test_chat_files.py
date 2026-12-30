"""The files of a chat: what its replies named, and what its own work wrote and forgot to name."""

from __future__ import annotations

import asyncio
import json
import os
import shutil
import time
import uuid

import httpx
import pytest
from PIL import Image
from test_flow import DATABASE_URL, TOKEN, hub, wait_for  # noqa: F401  (hub is the fixture)

from krewd_server import chat_files
from krewd_server.api import create_app
from krewd_server.chat_files import Call, Calls, Shelf, Suspect, Word, evidence, listable

needs_db = pytest.mark.skipif(not DATABASE_URL, reason="KREWD_TEST_DATABASE_URL is not set")


@pytest.fixture
async def client(hub):  # noqa: F811
    app = create_app(hub, TOKEN, lifespan_hub=False)
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test",
                                 headers={"Authorization": f"Bearer {TOKEN}"}) as c:
        yield c


@pytest.fixture
def out(hub):  # noqa: F811
    folder = hub.settings.workdir / "outputs"
    folder.mkdir()
    return folder.resolve()


async def start(hub, *steps):  # noqa: F811
    return (await hub.create_session("work " + json.dumps(steps)))["id"]


async def work(hub, *steps):  # noqa: F811
    session = await start(hub, *steps)
    await wait_for(hub, uuid.UUID(session), "turn_end")
    return session


async def listed(client, session):
    got = await client.get(f"/api/sessions/{session}/files")
    assert got.status_code == 200, got.text
    return {f["name"]: f for f in got.json()["files"]}


@needs_db
async def test_a_file_the_reply_forgot_is_listed(hub, client, out):  # noqa: F811
    chat = await work(hub, {"input": f"cp build/app.apk {out}/app-1.0.apk", "write": {f"{out}/app-1.0.apk": "apk"}}, {"say": "The app is built."})
    files = await listed(client, chat)
    assert list(files) == ["app-1.0.apk"]
    f = files["app-1.0.apk"]
    assert f["named"] is False and f["size"] == 3 and f["path"] == f"{out}/app-1.0.apk" and f["at"] and f["version"]
    # A later reply hands it back: the same file, named now. Deleted, it is gone from the list.
    await hub.send(uuid.UUID(chat), f"hand {out}/app-1.0.apk")
    await wait_for(hub, uuid.UUID(chat), "turn_end", lambda p: p.get("files"))
    files = await listed(client, chat)
    assert [f["named"] for f in files.values()] == [True]
    (out / "app-1.0.apk").unlink()
    assert await listed(client, chat) == {}


@needs_db
async def test_chats_at_work_at_once_each_get_their_own(hub, client, out):  # noqa: F811
    # One writes with its command, one through a script it wrote before; a third lists the folder all the while.
    a, b, c = [await start(hub, *steps) for steps in (
        [{"input": f"render --to {out}/shot.png", "wait": 0.4, "write": {f"{out}/shot.png": "x"}}],
        [{"input": f"cat > make.py <<E\nopen('{out}/reports/week.md', 'w')\nE"},
         {"input": "python make.py", "wait": 0.4, "write": {f"{out}/reports/week.md": "# Week"}}],
        [{"input": f"sleep 1; ls -R {out}", "wait": 0.7, "output": "shot.png\nreports\nweek.md"}],
    )]
    for chat in (a, b, c):
        await wait_for(hub, uuid.UUID(chat), "turn_end")
    assert list(await listed(client, a)) == ["shot.png"]
    week = (await listed(client, b))
    assert list(week) == ["week.md"] and week["week.md"]["folder"] == "reports"
    assert await listed(client, c) == {}


@needs_db
async def test_what_no_chat_named_and_what_is_private_stays_out(hub, client, out):  # noqa: F811
    stray = {f"{out}/holiday.jpg": "the owner's own", f"{out}/notes.md": "from elsewhere"}
    mine = {f"{out}/.draft.md": "", f"{out}/video.mp4.part": "", f"{out}/tmp/frame.png": "", f"{out}/server.key": "", f"{out}/api-token.txt": "",
            f"{hub.settings.workdir}/build/app.apk": "x"}
    chat = await work(hub, {"input": "gradle build", "write": stray}, {"input": "make " + " ".join(mine), "write": mine},
                      {"input": f"ln -s {hub.settings.workdir}/build/app.apk {out}/link.apk"})
    os.symlink(hub.settings.workdir / "build" / "app.apk", out / "link.apk")
    assert await listed(client, chat) == {}


@needs_db
async def test_replies_in_the_middle_of_a_turn_count_and_more_than_ten(hub, client, out):  # noqa: F811
    for n in range(14):
        (out / f"page-{n}.md").write_text(f"# Page {n}\n\nText **here**.")
    chat = await work(hub, {"say": " ".join(f"{out}/page-{n}.md" for n in range(14))}, {"input": "true"}, {"say": "All done."})
    files = await listed(client, chat)
    assert len(files) == 14 and all(f["named"] for f in files.values())
    assert files["page-3.md"]["peek"] == "Page 3\nText here."


@needs_db
async def test_something_left_running_and_the_look_while_it_works(hub, client, out):  # noqa: F811
    chat = await work(hub, {"input": f"tmux new -d 'render {out}/films/short.mp4'"})
    assert await listed(client, chat) == {}
    await asyncio.sleep(chat_files.SLACK + 0.2)  # well after the turn
    (out / "films").mkdir()
    (out / "films" / "short.mp4").write_text("film")
    (out / "films" / "other.mp4").write_text("another")
    assert list(await listed(client, chat)) == ["short.mp4"]
    # While a turn runs the screen shows what is there already.
    busy = await start(hub, {"input": f"touch {out}/early.txt", "write": {f"{out}/early.txt": "hi"}}, {"input": "sleep", "wait": 1.0})
    for _ in range(40):
        if await listed(client, busy):
            break
        await asyncio.sleep(0.05)
    assert hub.runtimes[uuid.UUID(busy)].running and list(await listed(client, busy)) == ["early.txt"]
    await wait_for(hub, uuid.UUID(busy), "turn_end")


@needs_db
async def test_older_chats_show_what_their_replies_named(hub, client, out):  # noqa: F811
    (out / "old.pdf").write_text("pdf")
    chat = await work(hub, {"say": f"Saved: {out}/old.pdf"})
    await listed(client, chat)
    # As a chat from before version 23: only its history is there.
    await hub.pool.execute("delete from session_files")
    await hub.pool.execute("update sessions set files_at = null")
    await hub.pool.execute("delete from events where kind = 'text'")
    sql = (chat_files.Path(chat_files.__file__).parent / "schema_v23.sql").read_text()
    await hub.pool.execute(sql)
    assert list(await listed(client, chat)) == ["old.pdf"]
    await hub.delete_session(uuid.UUID(chat))
    assert await hub.pool.fetchval("select count(*) from session_files") == 0
    assert (await client.get(f"/api/sessions/{chat}/files")).status_code == 404


@needs_db
async def test_small_copies_of_pictures(hub, client, out):  # noqa: F811
    exif = Image.Exif()
    exif[0x0112] = 6  # a phone photo, stored on its side
    Image.new("RGB", (1200, 800), "teal").save(out / "photo.jpg", exif=exif)
    Image.new("RGBA", (300, 100), (0, 0, 0, 0)).save(out / "clear.png")
    (out / "broken.png").write_text("not a picture")
    Image.new("RGB", (50, 50)).save(hub.settings.workdir / "outside.png")
    files = await listed(client, await work(hub, {"say": f"{out}/photo.jpg {out}/clear.png {out}/broken.png"}))
    assert (files["photo.jpg"]["width"], files["photo.jpg"]["height"]) == (800, 1200)
    assert "width" not in files["broken.png"]
    got = await client.get("/api/files/thumb", params={"path": f"{out}/photo.jpg", "w": 320, "v": files["photo.jpg"]["version"]})
    assert got.status_code == 200 and got.headers["content-type"] == "image/webp" and "immutable" in got.headers["cache-control"]
    (out / "thumb.webp").write_bytes(got.content)
    with Image.open(out / "thumb.webp") as im:
        assert im.size == (320, 480)
    assert (await client.get("/api/files/thumb", params={"path": f"{out}/clear.png"})).status_code == 200
    for bad in (f"{out}/broken.png", f"{hub.settings.workdir}/outside.png", f"{out}/../outside.png", f"{out}/none.png"):
        assert (await client.get("/api/files/thumb", params={"path": bad})).status_code == 404
    async with httpx.AsyncClient(transport=client._transport, base_url="http://test") as stranger:
        assert (await stranger.get("/api/files/thumb", params={"path": f"{out}/photo.jpg"})).status_code == 401
        assert (await stranger.get(f"/api/sessions/{uuid.uuid4()}/files")).status_code == 401


def test_words_stand_alone():
    assert Word("a.md").within("cat out/a.md.") and Word("a.md").within("`a.md`")
    assert not Word("a.md").within("data.md") and not Word("a.md").within("a.mdx") and not Word("a.md").within("my-a.md")
    assert Word("a.md").within("data.md a.md")


def test_names_that_are_never_listed_by_themselves():
    for name in (".env", "~$letter.docx", "x.tmp", "film.mp4.part", "id_ed25519", "release.keystore", "db-password.txt", "explorer-key.txt", "Secrets.md"):
        assert not listable(name), name
    for name in ("key-facts.pdf", "keyboard.apk", "monkey.png", "tokenizer.md", "report.md", "app-1.0.apk"):
        assert listable(name), name


def test_the_shelf_knows_when_a_file_came(tmp_path):
    shelf, root, old = Shelf(), tmp_path / "outputs", time.time() - 10 * 86400
    (root / "a").mkdir(parents=True)
    for p in (root / "a" / "one.md", tmp_path / "two.md", tmp_path / "three.md"):
        p.write_text("x")
        os.utime(p, (old, old))
    seen = shelf.look([root])
    assert abs(seen[f"{root}/a/one.md"].at - old) < 1  # there before Krewd looked: when it was written
    began = time.time()
    (root / "a" / "one.md").chmod(0o600)  # no change of the file
    shutil.copy2(tmp_path / "two.md", root / "two.md")  # an old file, but new here
    (tmp_path / "moved").mkdir()
    (tmp_path / "three.md").rename(tmp_path / "moved" / "three.md")
    (tmp_path / "moved").rename(root / "moved")
    seen = shelf.look([root])
    assert abs(seen[f"{root}/a/one.md"].at - old) < 1
    assert seen[f"{root}/two.md"].at >= began - 1 and seen[f"{root}/moved/three.md"].at >= began - 1
    born = seen[f"{root}/a/one.md"].born
    (root / "a" / "one.md").write_text("changed")
    after = shelf.look([root])[f"{root}/a/one.md"]
    assert after.at >= began - 1 and after.born == born


def test_a_file_only_read_before_somebody_else_changed_it_is_not_ours():
    s = Suspect("/o/outputs/r.md", at=5000, born=100, folder="", name="r.md", root="outputs")
    read = Calls([Call(uuid.uuid4(), 1000, 1001, "cat ~/outputs/r.md", "text")])
    assert evidence(s, read, [(990, 1100)]) == 0
    fresh = Suspect("/o/outputs/r.md", at=5000, born=4000, folder="", name="r.md", root="outputs")
    assert evidence(fresh, read, [(990, 1100)]) == chat_files.LATER


@needs_db
async def test_generated_cleanup(hub, client, out):
    chat = await work(hub, {"say": "Ready"})
    own = out / "chats" / chat
    other = out / "chats" / str(uuid.uuid4())
    own.mkdir(parents=True)
    other.mkdir()
    old = time.time() - 31 * 86400
    for folder in (own, other, out):
        file = folder / "build.apk"
        file.write_text("first")
        os.utime(file, (old, old))
    (own / "fresh.apk").write_text("new")
    (own / "link").symlink_to(out / "build.apk")
    (own / "folder").symlink_to(out)
    assert set(await listed(client, chat)) == {"build.apk", "fresh.apk"}
    url = "/api/storage/outputs"
    assert (await client.get(url + "?days=0")).status_code == 422
    assert not (await client.get(url + "?days=32")).json()["files"]
    async def preview():
        return (await client.get(url + "?days=30")).json()["files"]

    async def remove(files):
        return (await client.post(url + "/delete", json={"days": 30, "keys": [f["key"] for f in files]})).json()

    files = await preview()
    assert len(files) == 2
    (own / "build.apk").write_text("other")
    os.utime(own / "build.apk", (old, old))
    assert (await remove(files))["deleted"] == 1
    assert (own / "build.apk").exists() and not (other / "build.apk").exists()
    assert (await remove(await preview()))["bytes"] == 5
    assert not await preview()
    assert (out / "build.apk").exists() and (own / "fresh.apk").exists()


def test_output_cleanup_boundaries(tmp_path):
    from krewd_server.outputs import scan

    root = tmp_path / "outputs"
    folder = root / "chats" / str(uuid.uuid4())
    folder.mkdir(parents=True)
    external = tmp_path / "memory"
    external.mkdir()
    old = time.time() - 5 * 86400
    target = external / "notes.md"
    target.write_text("untouched")
    os.utime(target, (old, old))
    (folder / "nested").symlink_to(external)
    (root / "chats" / str(uuid.uuid4())).symlink_to(external)
    (folder / "notes.md").symlink_to(target)
    assert not scan(root, 1)["files"]
    repo = folder / "repo"
    (repo / ".git").mkdir(parents=True)
    for parent in (folder, repo):
        f = parent / "app.apk"
        f.write_text("build")
        os.utime(f, (old, old))
    [preview] = scan(root, 1)["files"]
    keys = {preview["key"]}
    assert not scan(root, 2, keys)["deleted"]
    assert not scan(root, 1, {str(target)})["deleted"]
    assert scan(root, 1, keys)["deleted"] == 1
    assert not scan(root, 1, keys)["deleted"]
    assert target.exists() and (repo / "app.apk").exists()
