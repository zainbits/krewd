"""What the machine's memory and GPU are used for, chat by chat, and closing what a stopped task left running.

Whose a program is: an agent gives the commands it runs its own session id in the environment (`MARKS`), and every
program started from them inherits it, also one that was put in the background or detached. `/proc/<pid>/environ` shows
it, so a render still running after its turn can be traced to its chat.

tmux needs help, because its programs get the environment of the tmux *server*, not of whoever opened the session:
`teach_tmux` adds the marks to tmux's `update-environment`, so a session an agent opens carries that agent's id (and one
the owner opens carries none). The server itself may have been started from an agent's shell long ago; a mark equal to
the server's own is believed only where the tmux session has it too.

What is never closed (`keep`): the owner's services (KREWD_SERVICES_FILE: their tmux sessions and ports), the shared
tmux server, Krewd and its agents, adb (it holds the phone's connection), and anything that carries no mark. Build
daemons (Gradle, Kotlin) are shared by every chat that builds: they are closed with the chat that started them only
while nobody else is building.
"""

from __future__ import annotations

import asyncio
import logging
import os
import re
import signal
import subprocess
import time
import xml.etree.ElementTree as ET
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

log = logging.getLogger("krewd.resources")

MARKS = ("CLAUDE_CODE_SESSION_ID", "CODEX_THREAD_ID")
MB = 1024 * 1024
TERM_SECONDS = 8.0  # how long a program gets to end by itself before it is killed
GPU_CACHE_SECONDS = 3.0
# Daemons one build starts and every later build uses, whoever runs it: (what it is called, its command line).
SHARED = (
    ("Gradle", re.compile(r"org\.gradle\.launcher\.daemon\.bootstrap\.GradleDaemon")),
    ("Kotlin", re.compile(r"org\.jetbrains\.kotlin\.daemon\.KotlinCompileDaemon")),
)
ADB = re.compile(r"\badb\b.*\bfork-server\b")
# Whoever uses those daemons right now: a Gradle client, or Android Studio.
BUILDERS = re.compile(r"org\.gradle\.wrapper\.GradleWrapperMain|org\.gradle\.launcher\.GradleMain|gradle-wrapper\.jar"
                      r"|com\.intellij\.idea\.Main|/android-studio/")
HARNESS = re.compile(r"browser[-_]harness")  # a chat's browser-harness daemon has its own way to stop (harness.py)


@dataclass
class Proc:
    pid: int
    ppid: int
    start: int  # clock ticks after boot: with the pid, it names one program for good
    comm: str
    cmd: str
    mem: int  # bytes that come back when it ends (its own and shared memory, without files it maps)
    mark: str | None = None  # the agent session whose command started it
    vram: int = 0


@dataclass
class Tmux:
    server: int = 0  # pid of the user's normal tmux server; 0: none
    sessions: dict[int, str] = field(default_factory=dict)  # a pane's pid -> its session's name
    marks: dict[str, str] = field(default_factory=dict)  # a session's name -> the mark in its own environment


@dataclass
class Services:
    """The owner's services, which Krewd never closes."""

    sessions: set[str] = field(default_factory=set)
    ports: set[int] = field(default_factory=set)


@dataclass
class Snapshot:
    ram_total: int
    ram_free: int
    gpu_total: int  # 0: no GPU Krewd can read
    gpu_used: int
    gpu_name: str | None
    procs: dict[int, Proc]
    tmux: Tmux
    at: float = 0.0


def _read(path: str) -> str:
    try:
        with open(path, "rb") as f:
            return f.read().decode("utf-8", "replace")
    except OSError:
        return ""


def meminfo(text: str) -> tuple[int, int]:
    """(total, available) in bytes."""
    values = {k: int(v.split()[0]) * 1024 for k, _, v in (line.partition(":") for line in text.splitlines()) if v.split()}
    return values.get("MemTotal", 0), values.get("MemAvailable", values.get("MemFree", 0))


def _proc(pid: int) -> Proc | None:
    stat = _read(f"/proc/{pid}/stat")
    if not stat:
        return None
    head, _, rest = stat.rpartition(")")
    fields = rest.split()
    if len(fields) < 20 or fields[0] == "Z":
        return None
    mem = 0
    for line in _read(f"/proc/{pid}/status").splitlines():
        if line.startswith(("RssAnon:", "RssShmem:")):
            mem += int(line.split()[1]) * 1024
    mark = None
    for item in _read(f"/proc/{pid}/environ").split("\0"):
        name, sep, value = item.partition("=")
        if sep and value and name in MARKS:
            mark = value
    return Proc(pid, int(fields[1]), int(fields[19]), head.partition("(")[2],
                _read(f"/proc/{pid}/cmdline").replace("\0", " ").strip(), mem, mark)


def processes() -> dict[int, Proc]:
    """The owner's running programs."""
    uid = os.getuid()
    found = {}
    for entry in os.scandir("/proc"):
        if not entry.name.isdigit():
            continue
        try:
            if entry.stat().st_uid != uid:
                continue
        except OSError:
            continue
        proc = _proc(int(entry.name))
        if proc:
            found[proc.pid] = proc
    return found


def _tmux(*args: str) -> str | None:
    env = {k: v for k, v in os.environ.items() if k not in ("TMUX", "TMUX_PANE")}
    try:
        done = subprocess.run(["tmux", *args], env=env, capture_output=True, text=True, timeout=5)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return done.stdout if done.returncode == 0 else None


def teach_tmux() -> None:
    """Have tmux give a new session the marks of whoever opens it. Only the running server: no file is changed."""
    listed = _tmux("show-options", "-g", "update-environment")
    if listed is None:
        return  # no tmux, or no server yet: read again with the next measurement
    for name in MARKS:
        if not re.search(rf"\b{name}\b", listed):
            _tmux("set-option", "-ga", "update-environment", name)


def tmux_state(procs: dict[int, Proc]) -> Tmux:
    listed = _tmux("list-panes", "-a", "-F", "#{pid}\t#{pane_pid}\t#{session_name}")
    state = Tmux()
    for line in (listed or "").splitlines():
        server, pane, name = line.split("\t", 2)
        state.server = int(server)
        state.sessions[int(pane)] = name
    own = procs.get(state.server)
    if own and own.mark:  # only then can a mark in a session be the server's instead of the opener's
        for name in set(state.sessions.values()):
            for line in (_tmux("show-environment", "-t", f"={name}") or "").splitlines():
                key, sep, value = line.partition("=")
                if sep and key in MARKS:
                    state.marks[name] = value
    return state


_gpu_cache: tuple[float, tuple[int, int, str | None, dict[int, int]]] = (0.0, (0, 0, None, {}))


def parse_gpu(xml: str) -> tuple[int, int, str | None, dict[int, int]]:
    """(total, used, name, bytes per pid) of the first GPU in `nvidia-smi -q -x`."""
    gpu = ET.fromstring(xml).find("gpu")
    if gpu is None:
        return 0, 0, None, {}

    def size(text: str | None) -> int:
        number = (text or "").split()
        return int(number[0]) * MB if number and number[0].isdigit() else 0

    use = gpu.find("fb_memory_usage")
    if use is None:
        return 0, 0, None, {}
    total, free = size(use.findtext("total")), size(use.findtext("free"))
    per: dict[int, int] = {}
    for info in gpu.iter("process_info"):
        pid = info.findtext("pid") or ""
        if pid.isdigit():
            per[int(pid)] = max(per.get(int(pid), 0), size(info.findtext("used_memory")))
    return total, max(total - free, 0), gpu.findtext("product_name"), per


def gpu() -> tuple[int, int, str | None, dict[int, int]]:
    global _gpu_cache
    at, last = _gpu_cache
    if time.monotonic() - at < GPU_CACHE_SECONDS and at:
        return last
    try:
        done = subprocess.run(["nvidia-smi", "-q", "-x"], capture_output=True, text=True, timeout=10)
        result = parse_gpu(done.stdout) if done.returncode == 0 else (0, 0, None, {})
    except (OSError, subprocess.TimeoutExpired, ET.ParseError):
        result = (0, 0, None, {})
    _gpu_cache = (time.monotonic(), result)
    return result


def snapshot() -> Snapshot:
    """Everything at once; about 0.3 s, so call it in a thread."""
    teach_tmux()
    procs = processes()
    total, used, name, per = gpu()
    for pid, vram in per.items():
        if pid in procs:
            procs[pid].vram = vram
    ram_total, ram_free = meminfo(_read("/proc/meminfo"))
    return Snapshot(ram_total, ram_free, total, used, name, procs, tmux_state(procs), time.time())


def ancestors(procs: dict[int, Proc], pid: int, until: set[int] | frozenset[int] = frozenset()) -> list[int]:
    """The pids above a program, nearest first, up to (without) the first one in `until`: Krewd's agents run in
    Krewd's own tmux session, so what they start is looked at only as far up as the agent."""
    out: list[int] = []
    p = procs.get(pid)
    while p and p.ppid in procs and p.ppid not in out and p.ppid not in until:
        out.append(p.ppid)
        p = procs[p.ppid]
    return out


CLI = re.compile(r"--(?:resume|session-id)[= ]([0-9a-f-]{36})")


def cli_processes(snap: Snapshot, chats: dict[str, Any], agents: set[int]) -> dict[int, Any]:
    """The process an agent keeps for one chat (claude-agent-acp runs a `claude` per session, with the session id on its
    command line): counted with the chat, never closed as one of its programs (`session/close` ends it)."""
    out: dict[int, Any] = {}
    for p in snap.procs.values():
        if p.ppid in agents and (found := CLI.search(p.cmd)) and found.group(1) in chats:
            out[p.pid] = chats[found.group(1)]
    return out


def owners(snap: Snapshot, chats: dict[str, Any], agents: set[int]) -> dict[int, Any]:
    """Each program's chat: pid -> what `chats` has for the agent session that started it. `agents`: the pids of
    Krewd and its agents."""
    out: dict[int, Any] = {}
    server = snap.procs.get(snap.tmux.server)
    for p in snap.procs.values():
        if p.pid == snap.tmux.server or p.mark is None or p.pid in agents:
            continue
        above = ancestors(snap.procs, p.pid, agents)
        if server and server.mark and p.mark == server.mark and server.pid in above:
            name = next((snap.tmux.sessions[a] for a in [p.pid, *above] if a in snap.tmux.sessions), None)
            if name is None or snap.tmux.marks.get(name) != p.mark:
                continue  # the tmux server's own old mark, not this program's
        if p.mark in chats:
            out[p.pid] = chats[p.mark]
            continue
        # An agent that a chat's agent started has a session id of its own: it belongs to the chat above it.
        for a in above:
            if a == snap.tmux.server:
                break
            mark = snap.procs[a].mark
            if mark in chats:
                out[p.pid] = chats[mark]
                break
    return out


def shared_name(p: Proc) -> str | None:
    return next((name for name, pattern in SHARED if pattern.search(p.cmd)), None)


def load_services(path: Path | None) -> Services:
    """The services file: `services: [{parts: [{session: NAME}], ports: [N]}]` (YAML or JSON); others are ignored."""
    services = Services()
    if path is None:
        return services
    import yaml

    data = yaml.safe_load(path.read_text())
    for item in (data or {}).get("services") or []:
        for part in item.get("parts") or []:
            if isinstance(part, dict) and part.get("session"):
                services.sessions.add(str(part["session"]))
        for port in item.get("ports") or []:
            if isinstance(port, int) or str(port).isdigit():
                services.ports.add(int(port))
    return services


def listening(pids: Iterable[int]) -> dict[int, set[int]]:
    """The TCP ports each program listens on."""
    ports: dict[str, int] = {}
    for table in ("/proc/net/tcp", "/proc/net/tcp6"):
        for line in _read(table).splitlines()[1:]:
            f = line.split()
            if len(f) > 9 and f[3] == "0A":
                ports[f[9]] = int(f[1].rpartition(":")[2], 16)
    out: dict[int, set[int]] = {}
    for pid in pids:
        try:
            fds = os.listdir(f"/proc/{pid}/fd")
        except OSError:
            continue
        for fd in fds:
            try:
                link = os.readlink(f"/proc/{pid}/fd/{fd}")
            except OSError:
                continue
            if link.startswith("socket:[") and link[8:-1] in ports:
                out.setdefault(pid, set()).add(ports[link[8:-1]])
    return out


def split(snap: Snapshot, mine: set[int], services: Services, protected: set[int],
          ports: Callable[[Iterable[int]], dict[int, set[int]]] = listening) -> tuple[set[int], dict[int, str]]:
    """Of a chat's programs, those to close, and those that stay with why. `protected`: Krewd's own and its agents'."""
    keep: dict[int, str] = {}
    open_ports = ports(mine) if services.ports else {}
    others_build = any(BUILDERS.search(p.cmd) and p.pid not in mine for p in snap.procs.values())
    for pid in mine:
        p = snap.procs[pid]
        line = [pid, *ancestors(snap.procs, pid, protected)]
        name = next((snap.tmux.sessions[a] for a in line if a in snap.tmux.sessions), None)
        if pid in protected or pid == snap.tmux.server:
            keep[pid] = "Krewd's own"
        elif name in services.sessions:
            keep[pid] = f"service {name}"
        elif HARNESS.search(p.cmd):
            keep[pid] = "browser helper"
        elif ADB.search(p.cmd):
            keep[pid] = "adb"
        elif shared_name(p) and others_build:
            keep[pid] = f"{shared_name(p)}, in use by another build"
    # A service recognised by its port: with everything it started, and the shell that holds it.
    for pid, held in open_ports.items():
        if held & services.ports and pid not in keep:
            port = min(held & services.ports)
            for other in mine:
                if other == pid or pid in ancestors(snap.procs, other, protected):
                    keep.setdefault(other, f"service on port {port}")
            for a in ancestors(snap.procs, pid, protected):
                if a in mine:
                    keep.setdefault(a, f"service on port {port}")
    return mine - set(keep), keep


def _same(p: Proc) -> bool:
    """The program is still the one that was measured (a pid can be given to another)."""
    now = _proc(p.pid)
    return now is not None and now.start == p.start


def _signal(procs: Iterable[Proc], sig: signal.Signals) -> None:
    for p in procs:
        try:
            if _same(p):
                os.kill(p.pid, sig)
        except (ProcessLookupError, PermissionError) as exc:
            log.info("signal %s to %s (%s): %s", sig.name, p.pid, p.comm, exc)


async def close(procs: list[Proc], wait: float = TERM_SECONDS) -> list[Proc]:
    """End these programs: asked first, killed after `wait` seconds. Returns those still there."""
    left = procs
    for sig, seconds in ((signal.SIGTERM, wait), (signal.SIGKILL, 3.0)):
        await asyncio.to_thread(_signal, left, sig)
        deadline = time.monotonic() + seconds
        while left and time.monotonic() < deadline:
            await asyncio.sleep(0.2)
            left = await asyncio.to_thread(lambda ps: [p for p in ps if _same(p)], left)
        if not left:
            break
    return left


def family(snap: Snapshot, roots: Iterable[int]) -> set[int]:
    """These programs with everything above them, and Krewd's agents' own children that carry no mark (the CLI process
    an adapter keeps per chat): never a chat's leftovers."""
    out: set[int] = set()
    for pid in roots:
        out |= {pid, *ancestors(snap.procs, pid)}
    grown = True
    while grown:
        more = {p.pid for p in snap.procs.values()
                if p.mark is None and p.pid not in out and p.ppid in out and p.ppid in _below(snap, roots, out)}
        grown = bool(more)
        out |= more
    out.discard(snap.tmux.server)
    return out


def _below(snap: Snapshot, roots: Iterable[int], out: set[int]) -> set[int]:
    roots = set(roots)
    return {pid for pid in out if pid in roots or roots & set(ancestors(snap.procs, pid))}
