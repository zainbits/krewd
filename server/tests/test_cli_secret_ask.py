"""`krewd secret run` and `krewd ask`: the secret goes only into the command; the answer is printed."""

from __future__ import annotations

import sys

import pytest

from krewd_server import cli


class FakeKrewd:
    def __init__(self, status="filled", values=None, answer=None):
        self.status, self.values, self.answer = status, values or {"password": "s3cret"}, answer
        self.calls: list[tuple[str, str, dict | None]] = []

    def __call__(self, method, path, body=None, timeout=30):
        self.calls.append((method, path, body))
        if path == "/api/secrets":
            return {"id": "r1", "status": "pending", "claim": "c1",
                    "fields": [{"name": "password", "label": "Secret", "kind": "password"}]}
        if path.startswith("/api/secrets/r1/wait"):
            return {"id": "r1", "status": self.status}
        if path == "/api/secrets/r1/cancel":
            return {"id": "r1", "status": "cancelled"}
        if path == "/api/secrets/r1/take":
            assert body == {"claim": "c1"}
            return {"values": self.values}
        if path == "/api/asks":
            return {"id": "a1", "status": "pending", "expires_at": 9e12}
        if path.startswith("/api/asks/a1/wait"):
            return {"id": "a1", "status": "answered" if self.answer else "cancelled", "answer": self.answer}
        raise AssertionError(path)


@pytest.fixture
def no_agent(monkeypatch):
    monkeypatch.delenv("CLAUDE_CODE_SESSION_ID", raising=False)
    monkeypatch.delenv("CODEX_THREAD_ID", raising=False)


def test_secret_run_feeds_the_command_and_never_prints_the_value(monkeypatch, capfd, no_agent):
    fake = FakeKrewd()
    monkeypatch.setattr(cli, "call", fake)
    monkeypatch.setenv("EXPECT", "s3cret")
    check = 'read v; test "$v" = "$EXPECT"'
    assert cli.main(["secret", "run", "--reason", "test", "--", "sh", "-c", check]) == 0
    sent = fake.calls[0][2]
    assert sent["command"] == f"sh -c '{check}'" and "agent_session" not in sent
    out = capfd.readouterr()
    assert "s3cret" not in out.out + out.err


def test_secret_run_can_use_environment_variables(monkeypatch, capfd, no_agent):
    monkeypatch.setattr(cli, "call", FakeKrewd())
    monkeypatch.setenv("EXPECT", "s3cret")
    assert cli.main(["secret", "run", "--env", "TOKEN", "--reason", "x", "--", "sh", "-c", 'test "$TOKEN" = "$EXPECT"']) == 0
    assert cli.main(["secret", "run", "--env", "A", "--env", "B", "--reason", "x", "--", "true"]) == 1  # one per field
    assert "s3cret" not in "".join(capfd.readouterr())


def test_secret_run_declined_runs_nothing(monkeypatch, tmp_path, no_agent):
    monkeypatch.setattr(cli, "call", FakeKrewd(status="cancelled"))
    marker = tmp_path / "ran"
    assert cli.main(["secret", "run", "--reason", "x", "--", "touch", str(marker)]) == 1
    assert not marker.exists()


def test_ask_prints_the_answer_and_names_the_agent_session(monkeypatch, capsys):
    monkeypatch.setenv("CLAUDE_CODE_SESSION_ID", "agent-1")
    fake = FakeKrewd(answer="release/2.1")
    monkeypatch.setattr(cli, "call", fake)
    assert cli.main(["ask", "--text", "Which branch?"]) == 0
    assert capsys.readouterr().out == "release/2.1\n"
    assert fake.calls[0][2]["agent_session"] == "agent-1" and fake.calls[0][2]["question"] == "Which branch?"
    monkeypatch.setattr(cli, "call", FakeKrewd(answer=None))
    assert cli.main(["ask", "--text", "Which branch?"]) == 1


def test_location_asks_with_the_reason_and_prints_the_place(monkeypatch, capsys):
    fake = FakeKrewd(answer="Latitude 18.520430, longitude 73.856744")
    monkeypatch.setattr(cli, "call", fake)
    assert cli.main(["location", "--reason", "Hotels near you"]) == 0
    assert capsys.readouterr().out == "Latitude 18.520430, longitude 73.856744\n"
    sent = fake.calls[0][2]
    assert sent["kind"] == "location" and sent["question"] == "Hotels near you" and sent["timeout"] == 600
    monkeypatch.setattr(cli, "call", FakeKrewd(answer=None))
    assert cli.main(["location", "--reason", "Hotels near you"]) == 1
    assert "Not shared" in capsys.readouterr().err
