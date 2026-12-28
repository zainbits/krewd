"""What the apps show of a file before it is opened: its picture, facts, and playing it in place."""

from __future__ import annotations

import asyncio
import io
import shutil
import subprocess
import uuid
import zipfile

import httpx
import pytest
from PIL import Image

from krewd_server import file_previews
from krewd_server.file_previews import Facts, Plays, Thumbs, bars, browser_command
from test_chat_files import client, needs_db, out, work  # noqa: F401
from test_flow import hub, wait_for  # noqa: F401

needs_ffmpeg = pytest.mark.skipif(not shutil.which("ffmpeg"), reason="ffmpeg is not installed")
needs_poppler = pytest.mark.skipif(not shutil.which("pdftoppm"), reason="poppler is not installed")
needs_browser = pytest.mark.skipif(not browser_command(), reason="no browser is installed")


def ffmpeg(*args: str) -> None:
    subprocess.run(["ffmpeg", "-v", "error", "-y", *args], check=True, timeout=30)


def colours(webp: bytes) -> tuple[tuple[int, int], tuple[int, ...]]:
    with Image.open(io.BytesIO(webp)) as im:
        return im.size, im.convert("RGB").getpixel((im.width // 2, im.height // 2))


@needs_ffmpeg
async def test_a_video_shows_a_frame_from_after_its_start(tmp_path):
    clip = tmp_path / "clip.mp4"
    ffmpeg("-f", "lavfi", "-i", "color=black:s=320x180:d=0.2", "-f", "lavfi", "-i", "color=red:s=320x180:d=3.8",
           "-filter_complex", "[0][1]concat=n=2:v=1", "-pix_fmt", "yuv420p", str(clip))
    size, (r, g, b) = colours(await Thumbs().get(clip, 480))
    assert size == (320, 180) and r > 200 and g < 60 and b < 60
    facts = await Facts().get(clip, private=False)
    assert (facts["width"], facts["height"]) == (320, 180) and 3.8 <= facts["seconds"] <= 4.2


@needs_ffmpeg
async def test_a_sound_has_its_length_and_wave(tmp_path):
    song = tmp_path / "song.wav"
    ffmpeg("-f", "lavfi", "-i", "sine=440:d=1", "-af", "adelay=1000", str(song))
    facts = await Facts().get(song, private=False)
    assert facts["seconds"] == 2.0 and len(facts["bars"]) == file_previews.BARS
    assert max(facts["bars"][:20]) < 5 and max(facts["bars"]) == 100 and min(facts["bars"][35:50]) > 50
    assert bars(b"") == [] and bars(b"\0\0" * 80) == [0] * file_previews.BARS


@needs_poppler
async def test_a_pdf_shows_its_first_page(tmp_path):
    plan = tmp_path / "plan.pdf"
    Image.new("RGB", (400, 600), "blue").save(plan, save_all=True, append_images=[Image.new("RGB", (400, 600), "red")])
    (w, h), (r, _, b) = colours(await Thumbs().get(plan, 200))
    assert w == file_previews.DRAWN_WIDTH and h == pytest.approx(w * 1.5, abs=3) and b > 200 and r < 60
    assert (await Facts().get(plan, private=False))["pages"] == 2


@needs_browser
async def test_a_page_is_drawn_without_scripts_or_network(tmp_path):
    asked = []

    async def answer(reader, writer):
        asked.append(await reader.readline())
        writer.close()

    server = await asyncio.start_server(answer, "127.0.0.1", 0)
    url = f"http://127.0.0.1:{server.sockets[0].getsockname()[1]}"
    (tmp_path / "other.css").write_text("body{background:red!important}")
    page = tmp_path / "mock.html"
    page.write_text(f"""<!doctype html><html><head><title>A &amp; B
        mock</title><link rel=stylesheet href="{url}/a.css"><link rel=stylesheet href="file://{tmp_path}/other.css">
        <style>body{{background:rgb(0,160,0)}}</style></head><body><b style="position:absolute;left:0;top:0;width:99px;height:99px;background:blue"></b><img src="{url}/a.png"><iframe src="{url}/f"></iframe>
        <script>document.body.style.background='red'; fetch('{url}/s')</script></body></html>""")
    drawn = await Thumbs().get(page, 480)
    size, (r, g, b) = colours(drawn)
    server.close()
    with Image.open(io.BytesIO(drawn)) as im:  # the whole page once, not repeated to fill the picture
        im = im.convert("RGB")
        blue = [(x, y) for x in range(0, 960, 40) for y in range(0, 1200, 40) if im.getpixel((x, y))[2] > 200 > 60 > im.getpixel((x, y))[0]]
    assert blue and max(map(max, blue)) < 100
    assert size == (960, 1200) and (r, b) < (30, 30) and g > 130
    assert not asked
    assert await Facts().get(page, private=False) == {"title": "A & B mock"}


async def test_words_archives_and_what_cannot_be_read(tmp_path):
    (tmp_path / "plan.md").write_text("# Plan\n\n" + "word " * 1000)
    (tmp_path / "keys.txt").write_text("sk-1")
    (tmp_path / "bin.txt").write_bytes(b"a\0b")
    with zipfile.ZipFile(tmp_path / "all.zip", "w") as z:
        z.writestr("a/", ""), z.writestr("a/b.txt", "b"), z.writestr("c.txt", "c")
    for name in ("bad.zip", "bad.mp4", "bad.pdf", "bad.apk", "bad.png", "bad.mp3"):
        (tmp_path / name).write_text("no")
    facts, thumbs = Facts(), Thumbs()
    peek = (await facts.get(tmp_path / "plan.md", private=False))["peek"]
    assert peek.startswith("# Plan\n\nword") and len(peek) == file_previews.PEEK_CHARS
    assert await facts.get(tmp_path / "plan.md", private=True) == {}
    assert await facts.get(tmp_path / "bin.txt", private=False) == {}
    assert await facts.get(tmp_path / "all.zip", private=False) == {"entries": 2}
    for name in ("bad.zip", "bad.mp4", "bad.pdf", "bad.apk", "bad.png", "bad.mp3"):
        assert await facts.get(tmp_path / name, private=False) == {}, name
    for name in ("bad.mp4", "bad.pdf", "bad.png", "plan.md"):
        assert await thumbs.get(tmp_path / name, 480) is None, name


async def test_a_stuck_or_chatty_tool_is_ended(tmp_path):
    assert await file_previews._run("sleep", "30", seconds=0.2) is None
    assert await file_previews._run("yes", keep=1000) is None
    assert await file_previews._run("no-such-tool") is None
    assert b"DATABASE" not in await file_previews._run("env")


def test_a_play_needs_its_own_key_and_ends():
    now = [0.0]
    plays = Plays(clock=lambda: now[0])
    name, key = plays.start("a.mp4")
    other, other_key = plays.start("b.mp4")
    assert plays.get(name, key) == "a.mp4" and plays.get(other, other_key) == "b.mp4"
    assert plays.get(name, other_key) is None and plays.get(name, "") is None and plays.get("x", key) is None
    now[0] = file_previews.PLAY_SECONDS + 1
    assert plays.get(name, key) is None
    for _ in range(file_previews.PLAYS_MAX + 5):
        plays.start("c.mp4")
    assert len(plays._open) == file_previews.PLAYS_MAX


@needs_db
@needs_ffmpeg
async def test_playing_in_the_browser_and_the_facts(hub, client, out):  # noqa: F811
    ffmpeg("-f", "lavfi", "-i", "color=red:s=64x64:d=1", "-pix_fmt", "yuv420p", str(out / "clip.mp4"))
    (out / "plan.md").write_text("# Plan")
    whole = (out / "clip.mp4").read_bytes()
    about = (await client.get("/api/files/about", params={"path": f"{out}/clip.mp4"})).json()
    assert about["name"] == "clip.mp4" and about["seconds"] == 1.0 and about["version"] and about["size"] == len(whole)
    assert (await client.get("/api/files/about", params={"path": "/etc/passwd"})).status_code == 404
    for bad in (f"{out}/plan.md", "/etc/passwd", f"{out}/none.mp4"):
        assert (await client.post("/api/files/play", json={"path": bad})).status_code == 404
    got = await client.post("/api/files/play", json={"path": f"{out}/clip.mp4"})
    url, cookie = got.json()["url"], got.headers["set-cookie"]
    for part in ("HttpOnly", "SameSite=strict", f"Path={url}"):
        assert part in cookie
    async with httpx.AsyncClient(transport=client._transport, base_url="http://test") as browser:  # no token
        assert (await browser.get(url)).status_code == 404
        assert (await browser.post("/api/files/play", json={"path": f"{out}/clip.mp4"})).status_code == 401
        assert (await browser.get("/api/files/about", params={"path": f"{out}/clip.mp4"})).status_code == 401
        key = {"cookie": cookie.split(";")[0]}
        piece = await browser.get(url, headers={**key, "range": "bytes=10-19"})
        assert piece.status_code == 206 and piece.content == whole[10:20] and piece.headers["content-type"] == "video/mp4"
        assert (await browser.get(url, headers=key)).content == whole
        (out / "clip.mp4").unlink()
        assert (await browser.get(url, headers=key)).status_code == 404


@needs_db
async def test_a_turn_hands_back_the_files_of_all_its_messages(hub, client, out):  # noqa: F811
    for name in ("first.pdf", "last.pdf"):
        (out / name).write_text("x")
    chat = await work(hub, {"say": f"Saved {out}/first.pdf"}, {"input": "ls"}, {"say": f"And {out}/last.pdf, with {out}/first.pdf"})
    end = await wait_for(hub, uuid.UUID(chat), "turn_end")
    assert [f["name"] for f in end["files"]] == ["first.pdf", "last.pdf"]
    # The next turn has only its own.
    await hub.send(uuid.UUID(chat), f"hand {out}/last.pdf")
    end = await wait_for(hub, uuid.UUID(chat), "turn_end", lambda p: len(p.get("files", [])) != 2)
    assert [f["name"] for f in end["files"]] == ["last.pdf"]
