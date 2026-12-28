"""Shared test setup."""

from __future__ import annotations

import asyncio
import os
import shutil
import socket
import subprocess
import urllib.request

import pytest

from krewd_server.browser import Browser

# What puts an agent on a gateway. Agents started by the tests inherit the environment of whoever runs them, and an
# agent Krewd runs on a gateway profile has these set, so tests run from its shell would see a gateway that is not there.
# The context limit Krewd gives its Claude agent is inherited the same way.
GATEWAY_ENV = ("CLAUDE_CODE_AUTO_COMPACT_WINDOW", "ANTHROPIC_BASE_URL", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_API_KEY", "MODEL_PROVIDER", "CODEX_CONFIG")


@pytest.fixture(autouse=True)
def _no_gateway_from_the_caller(monkeypatch):
    for name in GATEWAY_ENV:
        monkeypatch.delenv(name, raising=False)


@pytest.fixture(autouse=True)
def _no_push_key_from_the_machine(monkeypatch, tmp_path):
    # The Krewd machine has a real FCM key in its config folder; tests must neither see it nor send through it.
    # Tests that need push install a fake one (FakeFcm).
    monkeypatch.setenv("KREWD_FCM_KEY", str(tmp_path / "no-fcm-key.json"))


@pytest.fixture(autouse=True)
def _no_codex_sign_in_from_the_machine(monkeypatch, tmp_path):
    # Codex's main account is the machine's own ~/.codex: a sign-in in a test must never land there.
    monkeypatch.setenv("CODEX_HOME", str(tmp_path / "codex-home"))
    monkeypatch.delenv("CODEX_SQLITE_HOME", raising=False)


BINARIES = ["/opt/brave.com/brave/brave", "brave-browser", "chromium", "chromium-browser", "google-chrome"]


def _binary() -> str | None:
    for name in BINARIES:
        found = name if os.path.isabs(name) and os.access(name, os.X_OK) else shutil.which(name)
        if found:
            return found
    return None


@pytest.fixture
async def browser(tmp_path):
    """Krewd's Browser on a real headless Brave or Chromium of its own (skipped when there is none)."""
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
