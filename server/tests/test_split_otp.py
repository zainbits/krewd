"""Sign-in requests into a real page: a code split over one box per character, and a plain code field.

Runs a headless Brave or Chromium from this machine (skipped when there is none) against fixture pages.
"""
from __future__ import annotations

import asyncio
import os
import shutil
import socket
import subprocess
import urllib.request
from pathlib import Path

import pytest

from krewd_server.browser import Browser

BINARIES = ["/opt/brave.com/brave/brave", "brave-browser", "chromium", "chromium-browser", "google-chrome"]


def _binary() -> str | None:
    for name in BINARIES:
        found = name if os.path.isabs(name) and os.access(name, os.X_OK) else shutil.which(name)
        if found:
            return found
    return None


@pytest.fixture
async def browser(tmp_path):
    binary = _binary()
    if not binary:
        pytest.skip("no Brave or Chromium here")
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    proc = subprocess.Popen(
        [binary, "--headless=new", "--no-sandbox", "--disable-gpu", f"--user-data-dir={tmp_path / 'profile'}",
         f"--remote-debugging-port={port}", "about:blank"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    )
    try:
        for _ in range(60):
            try:
                urllib.request.urlopen(f"http://127.0.0.1:{port}/json/version", timeout=1).read()
                break
            except OSError:
                await asyncio.sleep(0.25)
        else:
            pytest.skip("the headless browser did not start")
        yield Browser(port)
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            proc.kill()


# Four boxes the page moves focus between itself, no maxlength (like airtel.in's login).
AUTO_ADVANCE = """
<div class="wt-input-field-container">
  <div class="wt-input--field"><input data-testid="otpInput" aria-label="Enter OTP" type="tel" style="width:40px"></div>
  <div class="wt-input--field"><input data-testid="otpInput" aria-label="Enter OTP" type="tel" style="width:40px"></div>
  <div class="wt-input--field"><input data-testid="otpInput" aria-label="Enter OTP" type="tel" style="width:40px"></div>
  <div class="wt-input--field"><input data-testid="otpInput" aria-label="Enter OTP" type="tel" style="width:40px"></div>
</div>
<button data-testid="loginBtn" onclick="window.submitted = true">LOGIN</button>
<script>
  const boxes = [...document.querySelectorAll('input')];
  boxes.forEach((b, i) => b.addEventListener('input', () => {
    b.value = b.value.slice(-1);
    if (b.value && boxes[i + 1]) boxes[i + 1].focus();
  }));
</script>
"""

MAXLENGTH = """
<form onsubmit="window.submitted = true; return false">
  <input name="code1" maxlength="1"><input name="code2" maxlength="1"><input name="code3" maxlength="1">
  <input name="code4" maxlength="1"><input name="code5" maxlength="1"><input name="code6" maxlength="1">
  <button>Verify</button>
</form>
"""

SINGLE = """
<input name="phone" type="tel" value="9800000000">
<input name="otp" type="text">
<button onclick="window.submitted = true">Verify</button>
"""


async def _page(browser: Browser, tmp_path: Path, html: str) -> str:
    page = tmp_path / f"page{len(list(tmp_path.glob('page*')))}.html"
    page.write_text(f"<!doctype html><html><body>{html}</body></html>")
    tab = await browser.new_tab(page.as_uri())
    link = await browser.link(tab["id"])
    for _ in range(40):
        ready = await link.call("Runtime.evaluate", {"expression": "document.readyState", "returnByValue": True})
        if ready.get("result", {}).get("value") == "complete":
            break
        await asyncio.sleep(0.1)
    return tab["id"]


async def _eval(browser: Browser, tab: str, expression: str):
    link = await browser.link(tab)
    return (await link.call("Runtime.evaluate", {"expression": expression, "returnByValue": True}))["result"].get("value")


async def test_split_boxes_that_move_focus_themselves(browser, tmp_path):
    tab = await _page(browser, tmp_path, AUTO_ADVANCE)
    await browser.fill_secret(tab, [("otp", "input[data-testid=otpInput]", "4821")], "button[data-testid=loginBtn]")
    assert await _eval(browser, tab, "[...document.querySelectorAll('input')].map(i => i.value).join(',')") == "4,8,2,1"
    assert await _eval(browser, tab, "window.submitted === true")


async def test_split_boxes_found_without_a_selector(browser, tmp_path):
    tab = await _page(browser, tmp_path, MAXLENGTH)
    await browser.fill_secret(tab, [("otp", None, "731905")], "enter")
    assert await _eval(browser, tab, "[...document.querySelectorAll('input')].map(i => i.value).join('')") == "731905"
    assert await _eval(browser, tab, "window.submitted === true")


async def test_split_boxes_left_empty_are_not_submitted(browser, tmp_path):
    tab = await _page(browser, tmp_path, AUTO_ADVANCE)
    with pytest.raises(LookupError, match="split OTP: filled 2 of 4 boxes"):
        await browser.fill_secret(tab, [("otp", None, "48")], "button[data-testid=loginBtn]")
    assert not await _eval(browser, tab, "window.submitted === true")


async def test_a_single_code_field_gets_the_whole_code(browser, tmp_path):
    tab = await _page(browser, tmp_path, SINGLE)
    await browser.fill_secret(tab, [("otp", None, "482193")], "button")
    assert await _eval(browser, tab, "document.querySelector('[name=otp]').value") == "482193"
    assert await _eval(browser, tab, "document.querySelector('[name=phone]').value") == "9800000000"
    assert await _eval(browser, tab, "window.submitted === true")
