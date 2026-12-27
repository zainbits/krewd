"""The database URLs (they hold a password) never reach what Krewd starts: agents, sign-in tools, `krewd secret run`."""

from __future__ import annotations

import subprocess
import sys
import urllib.error
import urllib.request

import pytest

from krewd_server import cli, config

URL = "postgresql://krewd:not-a-real-password@127.0.0.1:1/none"
SHOW_ENV = [sys.executable, "-c", "import os; print(sorted(os.environ.items()))"]


@pytest.fixture
def env_file(monkeypatch, tmp_path):
    """A krewd.env of our own: the real one must not be read here."""
    path = tmp_path / "krewd.env"
    path.write_text(f"KREWD_DATABASE_URL={URL}\nKREWD_TEST_DATABASE_URL={URL}\nKREWD_PORT=8899\n"
                    f"KREWD_TOKEN_FILE={tmp_path / 'token'}\n")
    (tmp_path / "token").write_text("t0ken")
    for name in (*config.DATABASE_VARS, "KREWD_PORT", "KREWD_TOKEN_FILE"):
        monkeypatch.setenv(name, "")  # so monkeypatch puts back whatever was there
        monkeypatch.delenv(name)
    monkeypatch.setenv("KREWD_ENGINES_FILE", str(tmp_path / "engines.toml"))
    monkeypatch.setenv("KREWD_PROFILES_FILE", str(tmp_path / "profiles.toml"))
    load = config.load_env_file
    for module in (config, cli):
        monkeypatch.setattr(module, "load_env_file", lambda: load(path))
    return path


def child_env() -> str:
    return subprocess.run(SHOW_ENV, capture_output=True, text=True, check=True).stdout


def test_the_server_reads_the_url_and_its_children_do_not_get_it(env_file):
    settings = config.load_settings()
    assert settings.database_url == URL and settings.port == 8899
    seen = child_env()
    assert "KREWD_PORT" in seen  # the other settings still pass on
    assert "DATABASE_URL" not in seen and "not-a-real-password" not in seen


def test_a_url_the_caller_already_had_is_dropped_too(env_file, monkeypatch):
    monkeypatch.setenv("KREWD_DATABASE_URL", URL + "-caller")
    assert config.load_settings().database_url == URL + "-caller"
    assert "DATABASE_URL" not in child_env()


def test_the_command_line_tool_does_not_pass_it_on(env_file):
    assert cli._base() == ("http://127.0.0.1:8899", "t0ken")
    assert "DATABASE_URL" not in child_env()


@pytest.mark.parametrize(("reason", "says", "not_says"), [
    (PermissionError(1, "Operation not permitted"), "outside the sandbox", "not answering"),  # Codex's sandbox
    (ConnectionRefusedError(111, "Connection refused"), "not answering", "sandbox"),
])
def test_the_command_line_tool_says_why_it_cannot_reach_krewd(env_file, monkeypatch, capsys, reason, says, not_says):
    def refuse(*_args, **_kwargs):
        raise urllib.error.URLError(reason)

    monkeypatch.setattr(urllib.request, "urlopen", refuse)
    assert cli.main(["board", "show"]) == 1
    err = capsys.readouterr().err
    assert says in err and not_says not in err
