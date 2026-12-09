"""`krewd sudo`: what the owner is warned about, what is refused, and what the command prints."""

from __future__ import annotations

import pytest

from krewd_server import cli, sudo_runs


@pytest.mark.parametrize("argv,warned", [
    (["apt-get", "install", "-y", "jq"], False),
    (["systemctl", "restart", "nginx"], False),
    (["bash", "-c", "echo x"], True),
    (["/usr/bin/python3", "x.py"], True),
    (["env", "DEBIAN_FRONTEND=noninteractive", "rm", "-rf", "/tmp/x"], True),
    (["tee", "/etc/hosts"], True),
    (["cp", "a", "/home/bottle/b"], False),
    (["mkfs.ext4", "/dev/sdb1"], True),
    (["usermod", "-aG", "docker", "bottle"], True),
    (["curl", "-o", "/tmp/x", "https://example.com"], True),
    (["systemctl", "stop", "ssh"], True),
])
def test_warnings_flag_commands_that_can_do_anything(argv, warned):
    assert bool(sudo_runs.warnings(argv)) is warned


def test_check_refuses_options_and_overlong_commands_and_keeps_the_exact_arguments(tmp_path):
    argv, shown, folder = sudo_runs.check(["sudo", "apt", "install", "-y", "a b"], str(tmp_path))
    assert argv == ["apt", "install", "-y", "a b"] and shown == "apt install -y 'a b'" and folder == str(tmp_path)
    assert sudo_runs.check(["true"], "/no/such/folder")[2] != "/no/such/folder"
    for bad in ([], ["-s"], ["sudo"], ["x"] * (sudo_runs.MAX_ARGS + 1), ["echo", "y" * 2100]):
        with pytest.raises(ValueError):
            sudo_runs.check(bad, None)


class FakeKrewd:
    def __init__(self, status="filled", outputs=None):
        self.status = status
        self.outputs = outputs or [{"text": "Reading lists...\n", "next": 17, "skipped": 0, "finished": False,
                                    "returncode": None, "error": None},
                                   {"text": "done\n", "next": 22, "skipped": 0, "finished": True, "returncode": 0,
                                    "error": None}]
        self.calls: list[tuple[str, str, dict | None]] = []

    def __call__(self, method, path, body=None, timeout=30):
        self.calls.append((method, path, body))
        if path == "/api/secrets":
            return {"id": "r1", "status": "pending", "claim": "c1", "command": "apt install -y jq"}
        if path.startswith("/api/secrets/r1/wait"):
            return {"id": "r1", "status": self.status}
        if path == "/api/secrets/r1/cancel":
            return {"id": "r1", "status": "cancelled"}
        if path == "/api/secrets/r1/output":
            assert body["claim"] == "c1"
            return self.outputs.pop(0)
        raise AssertionError(path)


@pytest.fixture
def no_agent(monkeypatch):
    monkeypatch.delenv("CLAUDE_CODE_SESSION_ID", raising=False)
    monkeypatch.delenv("CODEX_THREAD_ID", raising=False)


def test_sudo_sends_the_arguments_and_prints_the_output(monkeypatch, capfd, no_agent):
    fake = FakeKrewd()
    monkeypatch.setattr(cli, "call", fake)
    assert cli.main(["sudo", "--reason", "need jq", "--", "sudo", "apt", "install", "-y", "jq"]) == 0
    sent = fake.calls[0][2]
    assert sent["sudo"] is True and sent["argv"] == ["apt", "install", "-y", "jq"] and sent["reason"] == "need jq"
    assert [c[2]["after"] for c in fake.calls if c[1].endswith("/output")] == [0, 17]
    assert capfd.readouterr().out == "Reading lists...\ndone\n"


def test_sudo_passes_the_exit_code_and_a_decline_runs_nothing(monkeypatch, no_agent):
    monkeypatch.setattr(cli, "call", FakeKrewd(outputs=[{"text": "", "next": 0, "skipped": 0, "finished": True,
                                                         "returncode": 100, "error": None}]))
    assert cli.main(["sudo", "--reason", "x", "--", "apt", "install", "nope"]) == 100
    fake = FakeKrewd(status="cancelled")
    monkeypatch.setattr(cli, "call", fake)
    assert cli.main(["sudo", "--reason", "x", "--", "true"]) == 1
    assert not any(c[1].endswith("/output") for c in fake.calls)


def test_secret_run_sends_sudo_to_krewd_sudo(monkeypatch, capfd, no_agent):
    monkeypatch.setattr(cli, "call", FakeKrewd())
    assert cli.main(["secret", "run", "--reason", "x", "--", "sudo", "-S", "true"]) != 0
    assert "krewd sudo" in capfd.readouterr().err
