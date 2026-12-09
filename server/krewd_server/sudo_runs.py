"""Admin (sudo) commands an agent asks for: `krewd sudo -- COMMAND`. The owner approves each one on the phone.

Every command asks again: the owner sees the exact command, the folder and the agent's reason, types the
machine password and confirms with the fingerprint. Nothing is blocked; commands that can do anything as root
(a shell, a script, recursive deletes, disk writes, system files, users) carry a warning the owner reads first.

The password never leaves the Krewd server: the server itself runs `sudo -S -k -- COMMAND` with the exact
arguments it showed, writes the password to sudo's input and forgets it. `-k` ignores and never refreshes sudo's
cached credentials, so an approval cannot be reused by a later `sudo`. The asking `krewd` process only reads
the output (with the claim only it was given). sudo logs every command to the system journal.
"""

from __future__ import annotations

import asyncio
import os
import shlex
import time
from dataclasses import dataclass, field
from pathlib import Path

MAX_ARGS = 200
MAX_SHOWN = 2000  # the whole command must fit on the owner's screen; it is never cut
MAX_SECONDS = 2 * 3600  # a command still running then is stopped
SUDO = "/usr/bin/sudo"  # by full path, never looked up on PATH
KEEP_BYTES = 512 * 1024  # output kept for the asking process (the tail of a longer one)

SHELLS = {"sh", "bash", "zsh", "dash", "fish", "ksh", "csh", "tcsh", "su", "busybox", "python", "python3", "perl",
          "ruby", "node", "php", "lua", "xargs", "find", "nohup", "setsid", "timeout", "nice", "stdbuf", "script"}
DISKS = {"dd", "mkfs", "fdisk", "sfdisk", "gdisk", "parted", "wipefs", "shred", "blkdiscard", "mkswap", "cryptsetup"}
USERS = {"visudo", "passwd", "chpasswd", "usermod", "useradd", "userdel", "adduser", "deluser", "groupadd",
         "groupmod", "gpasswd", "chage", "pam-auth-update"}
WRITERS = {"tee", "cp", "mv", "install", "ln", "chmod", "chown", "chgrp", "sed", "truncate", "rsync", "rm", "unlink"}
DOWNLOADERS = {"curl", "wget"}
SYSTEM_DIRS = ("/etc", "/boot", "/usr", "/bin", "/sbin", "/lib", "/lib64", "/var/lib", "/root", "/opt")


def _name(arg: str) -> str:
    base = os.path.basename(arg)
    for prefix in ("python", "mkfs"):
        if base.startswith(prefix):
            return prefix
    return base


def program(argv: list[str]) -> tuple[str, list[str]]:
    """The program that really runs, past `env VAR=value`, and its arguments."""
    rest = list(argv)
    while rest and _name(rest[0]) == "env":
        rest = rest[1:]
        while rest and ("=" in rest[0] or rest[0].startswith("-")):
            rest = rest[1:]
    return (_name(rest[0]) if rest else ""), rest[1:]


def warnings(argv: list[str]) -> list[str]:
    """What the owner should read twice before approving. Never a block: approval decides."""
    name, args = program(argv)
    out: list[str] = []
    if name in SHELLS:
        out.append(f"Runs {name} as root: whatever it is given can do anything on this machine.")
    if name in DISKS:
        out.append("Writes to a disk or partition directly.")
    if name in USERS or any("sudoers" in a for a in argv):
        out.append("Changes users, passwords or sudo rights.")
    if name == "rm" and any(a.startswith("-") and ("r" in a.lstrip("-").lower() or a == "--recursive") for a in args):
        out.append("Deletes folders recursively as root.")
    if name in WRITERS:
        hit = next((a for a in args if any(a == d or a.startswith(d + "/") for d in SYSTEM_DIRS)), None)
        if hit:
            out.append(f"Changes system files ({hit}).")
    if name in DOWNLOADERS:
        out.append("Downloads from the internet as root.")
    if name in ("systemctl", "service") and any(a in ("disable", "mask", "stop") for a in args) and \
            any(a.startswith(("ssh", "tailscale", "ufw", "networking", "NetworkManager")) for a in args):
        out.append("Stops remote access or networking: you could lose the connection to Bottle.")
    if name == "ufw" and any(a in ("disable", "reset", "deny") for a in args):
        out.append("Changes the firewall in a way that can cut off access.")
    return out


def check(argv: list[str], cwd: str | None) -> tuple[list[str], str, str]:
    """(argv, the command as shown, the folder) or ValueError with what is wrong."""
    argv = [str(a) for a in argv]
    if argv and argv[0] == "sudo":
        argv = argv[1:]
    if not argv or not argv[0].strip():
        raise ValueError("name the command: krewd sudo --reason ... -- COMMAND [ARG]...")
    if argv[0].startswith("-"):
        raise ValueError("sudo options are not allowed; name the command itself")
    if len(argv) > MAX_ARGS or any("\0" in a or len(a) > 4000 for a in argv):
        raise ValueError("the command is too long")
    shown = shlex.join(argv)
    if len(shown) > MAX_SHOWN:
        raise ValueError(f"the command is longer than {MAX_SHOWN} characters; split it or put it in a script file "
                         "the owner can read")
    folder = Path(cwd or Path.home())
    if not folder.is_absolute() or not folder.is_dir():
        folder = Path.home()
    return argv, shown, str(folder)


@dataclass
class SudoRun:
    """One approved command: its output so far and how it ended."""
    argv: list[str]
    cwd: str
    started: float = field(default_factory=time.time)
    output: bytearray = field(default_factory=bytearray)
    dropped: int = 0  # bytes cut from the front of a long output
    returncode: int | None = None
    ended: float | None = None
    error: str | None = None
    done: asyncio.Event = field(default_factory=asyncio.Event)
    task: asyncio.Task | None = None

    @property
    def total(self) -> int:
        return self.dropped + len(self.output)

    def read(self, after: int) -> dict:
        start = max(after, self.dropped) - self.dropped
        return {"text": bytes(self.output[start:]).decode("utf-8", "replace"), "next": self.total,
                "skipped": max(0, self.dropped - after), "returncode": self.returncode, "error": self.error,
                "finished": self.done.is_set()}

    def _keep(self, chunk: bytes) -> None:
        self.output += chunk
        if len(self.output) > KEEP_BYTES:
            cut = len(self.output) - KEEP_BYTES
            del self.output[:cut]
            self.dropped += cut


def env() -> dict[str, str]:
    """A small, plain environment; sudo resets it again for the command."""
    keep = {k: os.environ[k] for k in ("HOME", "USER", "LOGNAME", "LANG", "LC_ALL") if k in os.environ}
    return {**keep, "PATH": "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"}


def start(run: SudoRun, password: str) -> None:
    """Runs it in the background; the password goes to sudo's input once and is dropped here."""
    run.task = asyncio.get_running_loop().create_task(_run(run, password))
    password = None  # noqa: F841


async def _run(run: SudoRun, password: str) -> None:
    proc = None
    try:
        proc = await asyncio.create_subprocess_exec(
            SUDO, "-S", "-k", "-p", "", "--", *run.argv, cwd=run.cwd, env=env(),
            stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT,
            start_new_session=True)
        assert proc.stdin and proc.stdout
        proc.stdin.write(password.encode() + b"\n")
        password = None  # noqa: F841
        await proc.stdin.drain()
        proc.stdin.close()

        async def pump() -> None:
            while chunk := await proc.stdout.read(4096):
                run._keep(chunk)

        await asyncio.wait_for(pump(), MAX_SECONDS - (time.time() - run.started))
        run.returncode = await proc.wait()
    except asyncio.TimeoutError:
        run.error = f"stopped after {MAX_SECONDS // 3600} hours"
        if proc:
            proc.kill()
            run.returncode = await proc.wait()
    except asyncio.CancelledError:
        run.error = "Krewd stopped"
        if proc and proc.returncode is None:
            proc.kill()
        raise
    except OSError as exc:
        run.error = f"could not start sudo: {exc}"
    finally:
        password = None  # noqa: F841
        run.ended = time.time()
        run.done.set()
