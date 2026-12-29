"""`krewd`: the command line for agents (and the owner) on the Krewd machine. Talks to the local Krewd server.

    krewd routines list
    krewd routines show ID
    krewd routines create --title T (--schedule CRON | --trigger NAME CRON ...) (--instructions TEXT | --instructions-file PATH)
    krewd routines update ID [--title T] [--trigger NAME CRON] [--remove-trigger NAME] [--attempts NAME N] [...]
    krewd routines pause ID | resume ID | delete ID | versions ID
    krewd routines run ID [--trigger NAME]
    krewd routines later ID (--in 5m | --at 19:05) --reason TEXT     during a run: try this trigger again later
    krewd routines result ID failed|waiting --reason TEXT     during a run: it failed, or waits for the owner
    krewd routines notes ID [--set TEXT | --set-file PATH | --append TEXT | --replace OLD NEW | --remove OLD]
    krewd routines notes ID --history | --restore N      earlier texts of the notes; put one back
    krewd routines skip ID [--trigger NAME] (--today | --runs N | --clear)   skip coming runs (owner's ask only)
    krewd schedule CRON [--timezone TZ]      check a schedule and show its next runs
    krewd remind --at WHEN --text TEXT [--instructions TEXT | --no-agent] [--attach CHAT]...   a one-time reminder
    krewd reminders list | show ID | cancel ID | run ID      reminders; run starts a fired one's agent again
    krewd reminders update ID [--at WHEN] [--text T] [--instructions T] [--agent on|off]   change a pending one
    krewd chat history CHAT [--last N] [--after SEQ]     a chat's messages (owner, agents), e.g. after a switch
    krewd chat find [WORDS] [--archived] [--limit N]     earlier chats by title (full ids, to name them in a reply)
    krewd card done --text T [--keep-running] | needs QUESTION | wait WHAT | progress [N/M] TEXT   a card's chat only
    krewd board add --text IDEA [--title T] [--project P]    an idea for the owner's task board (into its Backlog)
    krewd board show [CARD]                              the task board; its manager has more (krewd board --help)
    krewd wait --for WHAT [--tmux S] [--pid N] [--file F] [--after 2h] [--expect 45m]   end your turn, be woken then
    krewd wait list | cancel ID                          what the chats wait for
    krewd needs add --key KEY --title T [--source S] [--link URL] [--due WHEN] [--level L]   a Needs you card
    krewd needs list | done KEY | dismiss KEY            the open cards; close one you added
    krewd alert test [--level action|urgent]             the owner's end-to-end test of a notification level
    krewd secret request [--field KIND[:LABEL[:SELECTOR]]]... [--submit enter|none|SELECTOR] --reason TEXT [--tab ID]
    krewd secret run [--field KIND[:LABEL]]... [--env NAME]... --reason TEXT -- COMMAND [ARG]...
    krewd sudo --reason TEXT [--chat-id CHAT] -- COMMAND [ARG]...   an admin command the owner approves on the phone
    krewd ask --text QUESTION [--placeholder TEXT] [--multiline] [--timeout S]   a normal answer from the owner
    krewd location --reason TEXT [--timeout S]   the owner's current location, shared from the phone each time
    krewd phone start --reason TEXT          ask to use the owner's phone (Allow on the phone); then:
    krewd phone screen [--changes] [--bounds] | shot | tap N | tap X Y | long N | type [--into N] TEXT [--enter]
    krewd phone scroll up|down|left|right [--in N] | swipe X1 Y1 X2 Y2 | back | home | recents | notifications
    krewd phone open APP | apps [WORDS] | wait [SECONDS] | status | stop
    krewd security status | revoke PHONE | remove-key ID | reset   the owner's phones, browsers and keys (this machine only)
    krewd browser tabs                       the agents' Brave tabs with their view (vertical or horizontal)
    krewd browser view TAB vertical|horizontal   lay a tab out for the phone or the normal window

A routine has one or more named triggers (cron schedules), e.g. check-in "55 9 * * 1-5" and check-out
"0 19 * * 1-5". Every run gets its own new chat and is told which trigger fired; the next run deletes the
last one's chat, unless that run failed or waits for the owner (`krewd routines result`). A trigger can allow
more than one attempt (--attempts check-out 3): a run that cannot finish yet asks for a follow-up with
`krewd routines later`, and the next attempt continues in the same chat; Krewd refuses past the limit.
Notes are kept between runs and shown to each run: only lasting lessons go there, never what a run did.

A tab keeps the last view it was given (vertical: the page laid out for the owner's phone; horizontal: the
normal 1080p window), also when an agent starts using it. Switch it with `krewd browser view` when the work
needs the other layout. TAB is the tab's DevTools target id (browser-harness `current_tab()`) or its first
characters.

A sign-in request (`krewd secret request`) asks the owner for a password, a one-time code or another secret on
the phone. The agent never sees it: the owner types it there, Krewd types it into the page's fields and submits
the form, and the command prints only the outcome and the page it landed on. KIND is username, email, password,
otp or text (default: username and password); the fields are found by themselves, or give a CSS selector.
A code split over one box per character is one otp field: Krewd types a character into each box.

A secret for a command (`krewd secret run`) asks the owner on the phone the same way, then runs COMMAND with the
values: on its standard input, one per line (default), or in the environment variables named by --env (one per
field, in order). The values never reach you, the chat or any file, and nothing is kept: each run asks again.
Commands that read a password from the terminal itself (ssh) cannot take it this way; for sudo use `krewd sudo`.

An admin command (`krewd sudo -- COMMAND`) asks the owner on the phone every time: they see the exact command,
the folder and your reason, and approve it with the machine's password and their fingerprint. Krewd then runs
exactly that command with sudo itself (the password never reaches you) and this prints its output and ends with
its exit code. Nothing is blocked, but every command asks again, so put related steps in one command where you
can (one `apt install` for several packages). The command gets no input: use non-interactive flags (`-y`).

A question (`krewd ask`) asks the owner for a normal answer (a name, a choice, a value that is not a secret):
the app shows it with a reply box and a notification, and the answer is printed and stays in the chat, so
reuse it instead of asking again. Never use it for passwords, keys or codes: use `krewd secret`.

A location request (`krewd location`) asks the owner to share where they are now, for a task that needs it
("hotels near me", "how far is ..."). The app shows your reason with Share and Decline; the owner taps Share
every time (the phone's system permission is asked only once). It prints the coordinates, accuracy, time, the
address when the phone could name it, and a map link; use them in searches. It is only for this task: never
store it in memory or files unless the owner asks, and ask again next time instead of reusing an old one.

Phone control (`krewd phone`) lets you use the owner's Android phone through Krewd's accessibility service on it,
for a task that needs a phone app (WhatsApp, a bank or delivery app), not for anything the browser can do.
`krewd phone start --reason "..."` asks the owner; they tap Allow on the phone to use. Then read the screen as
text (`screen`: numbered elements such as `[12] Button "Send"`; `--changes` for only what changed since the last
read) and act on the numbers (`tap 12`, `type --into 7 "hello"`, `scroll down`). Take a screenshot (`shot`) only
when the text is not enough (a picture, a map, an unlabelled icon): it shows everything on the screen,
notifications too, and the owner sees each one in the chat. Ask the owner in the chat before you send, pay, post,
book or delete anything, exactly as in the browser. Never type a password or a one-time code: ask the owner to
type it on the phone. `krewd phone stop` when you are done; the owner can stop it at any time from the phone.

A Needs you card (`krewd needs add`) is something the owner must do or decide: a popup to answer, a form due
by a time. KEY is stable (the same popup on every run is one card: `zoho-timesheet-2026-11`); the same key again
updates the card, and a card the owner closed stays closed unless --again. WHEN is 19:00 (today, else tomorrow),
"in 2h", or an ISO time. --level is only a suggestion: Krewd's rules decide (agents get at most urgent), so
alarms stay rare. Name another Krewd chat in a reply by its full id (from `krewd chat find`): the app shows its
title as a link.

A reminder (`krewd remind`) fires once at its time: Krewd notifies the owner with its text at once, and (unless
--no-agent) starts an agent in a new chat that makes it useful with the memory, the chat it was set in and the
attached chats, following its instructions (default: Krewd's "use memory to make this useful"). Repeating jobs are
routines, not reminders. WHEN is 19:00 (today, else tomorrow), "tomorrow 10:00", "in 2h", or "2026-12-07 15:30".

ID can be the first characters of a routine or reminder id. Reads the token from ~/.config/krewd/token.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request
from datetime import datetime, timedelta
from typing import Any

from .config import CONFIG_DIR, forget_database_urls, load_env_file

RULES = """\
Rules for agents:
  - Create, change, pause, resume, run or delete a routine only when the owner asked for it in the chat.
  - Never fill in a detail the owner did not give (the time or days it runs, the site, codes, names): ask in
    the chat and wait. Show the planned routine and create or change it only after the owner says yes.
  - Before creating one, run `krewd routines list`. If an existing routine does the same or a similar job,
    and you are not sure whether to update it or create a new one, ask the owner in the chat first and wait.
    Related jobs at different times (check-in and check-out) are one routine with several triggers.
  - Before deleting one, ask the owner in the chat and wait for a yes.
  - To skip coming runs (a leave day, a holiday), use `krewd routines skip`, not pause: it skips only those
    firings and the routine carries on by itself. `--today` skips every firing left today (and today's
    pending retries); `--runs N` the next N firings; `--clear` undoes it. Without --trigger: every trigger.
  - After a change, tell the owner what changed (triggers in words, instructions version) in the chat.
  - Put the calendar rules ("on Fridays", "skip leave days") in the instructions; a trigger's cron says when to
    look. `L` is the month's last day and `LW` its last weekday ("0 18 LW * *").
  - Retries: give a trigger attempts only when the owner wants retries, and use `krewd routines later` only for
    "not yet" (a counter or time not reached). On a real failure, run `krewd routines result ID failed`,
    stop and tell the owner.
  - Notes hold only something lasting a later run needs (where a button is, an exact name, a trap). Never what a
    run did or found ("checked in at 09:55", "nothing changed"): that is in the run's summary already. If nothing
    new was learned, do not touch the notes.
  - Before adding a note, read the notes and the instructions. If a note already covers it, fix that note with
    `--replace OLD NEW` (or `--remove OLD`); `--append` only when no note covers it. Never leave an old note next
    to the one that corrects it. A note never overrides the instructions: when what you learned contradicts them,
    or contradicts a note and you are not sure which is right, do not write it; ask the owner once (replace it,
    keep both with when each applies, or keep the old one). Every change is kept: `--history`, `--restore N`.
"""


SIDE_RULES = """\
Rules for agents:
  - Only when the owner explicitly asks in the chat for a side session, a sub-agent or a message to another
    chat. Otherwise answer inline. Big or slow work is not a request.
  - You only draft. Nothing starts until the owner sends it from the app, where they can edit it and pick the
    agent and model. Never poll or sleep for a reply: keep working or end your turn; a reply comes in by itself.
  - Write the opening prompt self-contained: the new chat does not have your context (it can read yours with
    `krewd chat history`, since your chat is attached to it).
"""


def _text_args(p: argparse.ArgumentParser) -> None:
    p.add_argument("--chat-id", dest="from_chat", help="your chat's id (from your first prompt); needed when "
                   "several chats are running")
    g = p.add_mutually_exclusive_group(required=True)
    g.add_argument("--text", help="the message")
    g.add_argument("--file", help="read the message from this file (- for stdin)")


def _text(args: argparse.Namespace) -> str:
    if args.text is not None:
        return args.text
    if args.file == "-":
        return sys.stdin.read()
    with open(os.path.expanduser(args.file)) as f:
        return f.read()


def _chat_id(prefix: str) -> str:
    ids = [s["id"] for s in call("GET", "/api/sessions") + call("GET", "/api/sessions?archived=true")
           if s["id"].startswith(prefix.lower())]
    if len(ids) != 1:
        raise CliError(f"{prefix!r} matches {len(ids)} chats; give more characters of the chat id")
    return ids[0]


def _proposed(p: dict[str, Any]) -> None:
    what = {"new": "sub-agent" if p["returns"] else "side session", "prompt": "message"}[p["kind"]]
    to = f" to chat \"{p['target_title']}\"" if p["kind"] == "prompt" else f" \"{p['title']}\""
    print(f"Proposed {what}{to} ({p['id'][:8]}). The owner sees it in the app and sends it or not; you hear "
          "which. Do not wait or poll for it: carry on or end your turn.")


def _side(args: argparse.Namespace) -> int:
    if args.side_action == "propose":
        body = {"kind": "new", "text": _text(args), "title": args.title, "returns": args.mode == "subagent",
                "engine": args.engine}
        if args.from_chat:
            body["session_id"] = _chat_id(args.from_chat)
        _proposed(call("POST", "/api/proposals", body))
        return 0
    if args.from_chat:
        chat = _chat_id(args.from_chat)
    else:
        running = [s["id"] for s in call("GET", "/api/sessions") if s["status"] in ("running", "waiting")]
        if len(running) != 1:
            raise CliError("give --chat-id (your chat's id is in your first prompt)")
        chat = running[0]
    links = call("GET", f"/api/sessions/{chat}/links")

    def line(s: dict[str, Any], label: str) -> str:
        return f"  {label:<11} {s['id']}  {s['status']:<7} {s['title']}"

    if links["parent"]:
        print(line(links["parent"], "parent"))
    for c in links["children"]:
        print(line(c, c["kind"] or "side"))
    waits = [w for w in links["waiting_on"] if w["id"] not in {c["id"] for c in links["children"]}]
    for w in waits:
        print(line(w, "prompted"))
    owed = links["session"]["waiting_on"]
    if owed:
        print(f"Waiting on {len(owed)} chat(s) for a reply; it comes into this chat by itself.")
    if not (links["parent"] or links["children"] or waits):
        print("No parent, side sessions or sub-agents.")
    print("Read one with `krewd chat history <chat id> --last 30`.")
    return 0


class CliError(Exception):
    pass


SANDBOXED = """your sandbox blocked this command: it cannot reach Krewd on this machine from inside it. Krewd is running.
Run the same command again, by itself, and ask for it to run outside the sandbox (escalated permissions). If
that is refused, say so in your reply; do not look for a way around it."""


def _board(args: argparse.Namespace) -> int:
    """`krewd board ...` and `krewd card ...`: what an agent tells the task board."""
    body = _asker(args, {})
    if args.cmd == "card":
        action = args.card_action
        text = " ".join(args.words) if action != "done" else args.text
        if action == "progress":
            first, _, rest = text.partition(" ")
            n, slash, of = first.partition("/")
            try:
                if slash:
                    body["n"], body["of"], text = float(n), float(of), rest.strip() or first
            except ValueError:
                pass  # words with a slash in them, not a count
            if body.get("of") == 0:
                raise CliError("N/M: M cannot be 0")
        body["text"] = text
        body["keep"] = getattr(args, "keep_running", False)
    else:
        action = args.board_action
        for name in ("card", "cards", "target", "title", "project", "why", "ask", "ram", "gpu", "minutes", "heavy", "full",
                     "guessed"):
            value = getattr(args, name, None)
            if value is not None:
                body[name] = value
        if action in ("add", "answer"):
            body["text"] = _text(args)
        elif action == "say":
            body["text"] = args.words
        elif action == "plan" and (args.prompt or args.prompt_file):
            args.text, args.file = args.prompt, args.prompt_file
            body["prompt"] = _text(args)
    print(call("POST", f"/api/board/says/{action}", body)["text"])
    return 0


def _span(text: str) -> str:
    m = re.fullmatch(r"(\d+(?:\.\d+)?)\s*(s|m|h|d)", text.strip())
    if not m:
        raise CliError(f"a time from now is 90s, 45m, 2h or 1d, not {text!r}")
    seconds = float(m.group(1)) * {"s": 1, "m": 60, "h": 3600, "d": 86400}[m.group(2)]
    return (datetime.now().astimezone() + timedelta(seconds=seconds)).isoformat()


def _wait(args: argparse.Namespace) -> int:
    if args.wait_action == "list":
        got = call("GET", "/api/waits")
        for w in got:
            when = f", expected {_when(w['expect_at'] or w['at'])}" if w["expect_at"] or w["at"] else ""
            print(f"{'-' * 8 if w['own'] else w['id'][:8]}  {w['status']}{when}  "
                  f"{'an agent waits by itself: lost if Krewd restarts' if w['own'] else w['what']}  (chat {w['session_id']}: {w['title']})")
        if not got:
            print("Nothing waits.")
        return 0
    if args.wait_action == "cancel":
        ids = [w["id"] for w in call("GET", "/api/waits") if w["id"].startswith((args.id or "-").lower())]
        if len(ids) != 1:
            raise CliError(f"{args.id!r} matches {len(ids)} waits (krewd wait list)")
        print(f"{call('DELETE', f'/api/waits/{ids[0]}')['status']}")
        return 0
    if not args.what:
        raise CliError("say what you wait for: --for \"the full render\"")
    body: dict[str, Any] = {"what": args.what, "pids": args.pid or [], "tmux": args.tmux}
    if args.file:
        body["file"] = os.path.abspath(os.path.expanduser(args.file))
    for name, value in (("at", args.after), ("expect_at", args.expect), ("until", args.max)):
        if value:
            body[name] = _span(value)
    w = call("POST", "/api/waits", _asker(args, body))
    print(f"Noted ({w['id'][:8]}). End your turn now: Krewd wakes this chat when it is over, also after a restart. "
          "Do not also wait for it yourself.")
    if any(p["inside"] for p in w["programs"]):
        print("Warning: this program runs inside your own session, so a restart of Krewd kills it. Run long work in tmux.")
    return 0


def _board_args(sub: Any) -> None:
    chat = argparse.ArgumentParser(add_help=False)
    chat.add_argument("--chat-id", dest="from_chat", help="your chat's id, when Krewd cannot tell")
    board = sub.add_parser("board", help="the owner's task board: add an idea; its manager plans and orders cards")
    b = board.add_subparsers(dest="board_action", required=True)
    b.add_parser("show", parents=[chat], help="the board, or one card whole").add_argument("card", nargs="?")
    add = b.add_parser("add", help="add an idea to the Backlog")
    _text_args(add)
    add.add_argument("--title")
    add.add_argument("--project")
    plan = b.add_parser("plan", parents=[chat], help="(manager) what a card needs, and its prompt")
    plan.add_argument("card")
    plan.add_argument("--title")
    plan.add_argument("--project")
    plan.add_argument("--ram", type=float, metavar="GB")
    plan.add_argument("--gpu", type=float, metavar="GB")
    plan.add_argument("--minutes", type=int)
    weight = plan.add_mutually_exclusive_group()
    weight.add_argument("--heavy", action="store_const", const=True, default=None)
    weight.add_argument("--light", dest="heavy", action="store_const", const=False)
    plan.add_argument("--why", help="the line on the card")
    prompt = plan.add_mutually_exclusive_group()
    prompt.add_argument("--full", action="store_true", default=None, help="the idea is a full prompt: it starts as written")
    prompt.add_argument("--prompt")
    prompt.add_argument("--prompt-file", help="(- for stdin)")
    plan.add_argument("--guessed", help="what you guessed in the prompt")
    plan.add_argument("--ask", help="a question to the owner; the card waits for the answer")
    b.add_parser("order", parents=[chat], help="(manager) the order of the Assigned cards").add_argument("cards", nargs="+")
    nxt = b.add_parser("next", parents=[chat], help="(manager) the card that starts now, or none")
    nxt.add_argument("card")
    nxt.add_argument("--why")
    stop = b.add_parser("suggest-stop", parents=[chat], help="(manager) which task the owner could stop for a card")
    stop.add_argument("target")
    stop.add_argument("--for", dest="card", required=True)
    stop.add_argument("--why", required=True)
    answer = b.add_parser("answer", help="(manager) answer the owner on a card")
    answer.add_argument("card")
    _text_args(answer)
    b.add_parser("say", parents=[chat], help="(manager) your line at the top of the board").add_argument("words")

    wait = sub.add_parser("wait", help="end your turn and be woken when a program ends, a file appears or a time comes")
    wait.add_argument("wait_action", nargs="?", choices=("add", "list", "cancel"), default="add")
    wait.add_argument("id", nargs="?")
    wait.add_argument("--chat-id", dest="from_chat", help="your chat's id, when Krewd cannot tell")
    wait.add_argument("--for", dest="what", help="what you wait for, in a few words the owner understands")
    wait.add_argument("--tmux", help="until what runs in this tmux session ends")
    wait.add_argument("--pid", type=int, action="append", help="until this program ends (repeatable: all of them)")
    wait.add_argument("--file", help="until this file is there")
    wait.add_argument("--after", help="until this much time has passed: 90s, 45m, 2h")
    wait.add_argument("--expect", help="when you think it is ready, from now: 45m (the owner sees it)")
    wait.add_argument("--max", help="wake me after this in any case (default 12h)")

    card = sub.add_parser("card", help="in the chat of a board card: how its work goes")
    c = card.add_subparsers(dest="card_action", required=True)
    done = c.add_parser("done", parents=[chat], help="the work is finished: the card moves to Review")
    done.add_argument("--text", default="", help="one line: what is ready")
    done.add_argument("--keep-running", action="store_true", help="leave the programs you started running")
    for name, text in (("needs", "a question only the owner can answer"), ("wait", "a program of yours still works in the "
                       "background; Krewd wakes you when it ends"), ("progress", "[N/M] TEXT: the line and bar on the card")):
        c.add_parser(name, parents=[chat], help=text).add_argument("words", nargs="+")


def _base() -> tuple[str, str]:
    load_env_file()
    forget_database_urls()  # `krewd secret run` hands this environment to the command it runs
    port = os.environ.get("KREWD_PORT", "8800")
    token_file = os.environ.get("KREWD_TOKEN_FILE", str(CONFIG_DIR / "token"))
    try:
        token = open(token_file).read().strip()
    except OSError:
        raise CliError(f"cannot read the Krewd token ({token_file}); is Krewd set up on this machine?") from None
    return f"http://127.0.0.1:{port}", token


def _problem(d: dict[str, Any]) -> str:
    """One validation error as `field: message` (a whole-request check has no field)."""
    where = ".".join(map(str, d.get("loc", [])[1:]))
    msg = str(d.get("msg", "")).removeprefix("Value error, ")
    return f"{where}: {msg}" if where else msg


def call(method: str, path: str, body: dict[str, Any] | None = None, timeout: float = 30) -> Any:
    base, token = _base()
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("Authorization", f"Bearer {token}")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read() or b"null")
    except urllib.error.HTTPError as exc:
        try:
            detail = json.loads(exc.read()).get("detail")
        except Exception:
            detail = exc.reason
        if isinstance(detail, list):  # pydantic validation errors
            detail = "; ".join(_problem(d) for d in detail)
        raise CliError(f"Krewd said {exc.code}: {detail}") from None
    except urllib.error.URLError as exc:
        if isinstance(exc.reason, PermissionError):  # Codex's sandbox has no network, not even to this machine
            raise CliError(SANDBOXED) from None
        raise CliError(f"Krewd is not answering on {base} ({exc.reason}). `./master.sh status` in its repo.") from None


def resolve(prefix: str) -> str:
    matches = [r["id"] for r in call("GET", "/api/routines") if r["id"].startswith(prefix.lower())]
    if not matches:
        raise CliError(f"no routine id starts with {prefix!r} (krewd routines list)")
    if len(matches) > 1:
        raise CliError(f"{prefix!r} matches {len(matches)} routines; give more characters")
    return matches[0]


def _when(iso: str | None) -> str:
    if not iso:
        return "-"
    return datetime.fromisoformat(iso).astimezone().strftime("%a %d %b %H:%M")


def _line(r: dict[str, Any]) -> str:
    state = "on" if r["enabled"] else "paused"
    last = r.get("last_run") or {}
    last_text = f"last {last.get('status')} {_when(last.get('created_at'))}" if last else "never ran"
    return (f"{r['id'][:8]}  {r['title']}\n          {r['schedule_text']} ({r['timezone']}), {state}, "
            f"next {_when(r['next_run_at'])}, {last_text}, v{r['version']}, agent {r['engine']}")


def show(r: dict[str, Any]) -> None:
    print(_line(r))
    print(f"          chat {r['session_id'] or '-'}, created by {r['created_by']}, auto-approve "
          f"{'on' if r['auto_approve'] else 'off'}")
    print("\nTriggers:")
    for t in r.get("triggers") or []:
        if t["kind"] == "cron":
            skipping = f", skipping the next {t['skip_runs']}" if t.get("skip_runs") else ""
            print(f"  {t['name']:<14} {t['schedule']:<16} {t['schedule_text']}, attempts {t['max_attempts']}, "
                  f"{'on' if t['enabled'] else 'off'}, next {_when(t['next_run_at'])}{skipping}")
        else:
            print(f"  follow-up of {t['parent']}: {_when(t['next_run_at'])}, attempt {t['attempt']} of "
                  f"{t['max_attempts']} ({t['reason'] or 'no reason'}) [id {t['id'][:8]}]")
    print("\nNotes:\n" + (r.get("notes") or "(none)"))
    print("\nInstructions:\n" + r["instructions"])
    runs = r.get("runs") or []
    if runs:
        print("\nRecent runs:")
        for run in runs[:10]:
            summary = (run.get("summary") or "").strip().splitlines()
            names = ",".join(run.get("triggers") or [])
            print(f"  {_when(run['created_at'])}  {run['trigger']:<8} {names:<14} {run['status']:<9} "
                  f"{run.get('attempt', 1)}/{run.get('max_attempts', 1)} v{run['version']}  "
                  f"{summary[0][:90] if summary else ''}")


def _instructions(args: argparse.Namespace) -> str | None:
    if getattr(args, "instructions_file", None):
        with open(os.path.expanduser(args.instructions_file)) as f:
            return f.read()
    return getattr(args, "instructions", None)


def _cron_triggers(r: dict[str, Any] | None) -> list[dict[str, Any]]:
    return [{"name": t["name"], "schedule": t["schedule"], "max_attempts": t["max_attempts"], "enabled": t["enabled"]}
            for t in (r or {}).get("triggers") or [] if t["kind"] == "cron"]


def _apply_triggers(args: argparse.Namespace, current: list[dict[str, Any]]) -> list[dict[str, Any]] | None:
    """Trigger options folded into the routine's trigger list; None when no trigger option was given."""
    triggers = [dict(t) for t in current]
    changed = False
    if getattr(args, "schedule", None):
        if len(triggers) > 1:
            raise CliError("this routine has several triggers: use --trigger NAME CRON")
        triggers = [{**(triggers[0] if triggers else {"name": "main", "max_attempts": 1, "enabled": True}),
                     "schedule": args.schedule}]
        changed = True
    for name, cron in getattr(args, "trigger", None) or []:
        name = name.strip().lower()
        found = next((t for t in triggers if t["name"] == name), None)
        if found:
            found["schedule"] = cron
        else:
            triggers.append({"name": name, "schedule": cron, "max_attempts": 1, "enabled": True})
        changed = True
    for name in getattr(args, "remove_trigger", None) or []:
        before = len(triggers)
        triggers = [t for t in triggers if t["name"] != name.strip().lower()]
        if len(triggers) == before:
            raise CliError(f"no trigger called {name!r}")
        changed = True
    for name, count in getattr(args, "attempts", None) or []:
        found = next((t for t in triggers if t["name"] == name.strip().lower()), None)
        if not found:
            raise CliError(f"no trigger called {name!r}")
        found["max_attempts"] = int(count)
        changed = True
    for name, on in [(n, False) for n in getattr(args, "pause_trigger", None) or []] + \
                    [(n, True) for n in getattr(args, "resume_trigger", None) or []]:
        found = next((t for t in triggers if t["name"] == name.strip().lower()), None)
        if not found:
            raise CliError(f"no trigger called {name!r}")
        found["enabled"] = on
        changed = True
    return triggers if changed else None


def _fields(args: argparse.Namespace, current: dict[str, Any] | None = None) -> dict[str, Any]:
    body: dict[str, Any] = {"by": args.by}
    for key in ("title", "timezone", "engine", "mode", "note"):
        value = getattr(args, key, None)
        if value is not None:
            body[key] = value
    text = _instructions(args)
    if text is not None:
        body["instructions"] = text
    if getattr(args, "auto_approve", None) is not None:
        body["auto_approve"] = args.auto_approve == "on"
    triggers = _apply_triggers(args, _cron_triggers(current))
    if triggers is not None:
        body["triggers"] = triggers
    return body


def _later_time(text: str) -> dict[str, Any]:
    m = re.fullmatch(r"(\d+(?:\.\d+)?)\s*(m|min|h)?", text.strip())
    if m:
        value = float(m.group(1))
        return {"minutes": value * 60 if m.group(2) == "h" else value}
    raise CliError(f"--in takes minutes like 5m or 1h, not {text!r}")


def _at_time(text: str) -> dict[str, Any]:
    m = re.fullmatch(r"(\d{1,2}):(\d{2})", text.strip())
    if not m:
        raise CliError(f"--at takes a local time like 19:05, not {text!r}")
    now = datetime.now().astimezone()
    at = now.replace(hour=int(m.group(1)), minute=int(m.group(2)), second=0, microsecond=0)
    if at <= now:
        at += timedelta(days=1)
    return {"at": at.isoformat()}


def _due(text: str) -> str:
    text = text.strip()
    m = re.fullmatch(r"in\s+(\d+(?:\.\d+)?)\s*(m|min|h|d)", text)
    if m:
        value = float(m.group(1))
        minutes = value * {"m": 1, "min": 1, "h": 60, "d": 1440}[m.group(2)]
        return (datetime.now().astimezone() + timedelta(minutes=minutes)).isoformat()
    if re.fullmatch(r"\d{1,2}:\d{2}", text):
        return _at_time(text)["at"]
    try:
        when = datetime.fromisoformat(text)
    except ValueError:
        raise CliError(f"--due takes 19:00, 'in 2h' or an ISO time, not {text!r}") from None
    return (when if when.tzinfo else when.astimezone()).isoformat()


def _remind_time(text: str) -> str:
    """WHEN for a reminder: like --due, plus "tomorrow 10:00" and a local "YYYY-MM-DD HH:MM"."""
    m = re.fullmatch(r"tomorrow\s+(\d{1,2}):(\d{2})", text.strip(), re.IGNORECASE)
    if m:
        now = datetime.now().astimezone()
        at = (now + timedelta(days=1)).replace(hour=int(m.group(1)), minute=int(m.group(2)), second=0, microsecond=0)
        return at.isoformat()
    try:
        return _due(text)
    except CliError:
        raise CliError(f"--at takes 19:00, 'tomorrow 10:00', 'in 2h' or '2026-12-07 15:30', not {text!r}") from None


def _reminder_id(prefix: str) -> str:
    matches = [r["id"] for r in call("GET", "/api/reminders") if r["id"].startswith(prefix.lower())]
    if len(matches) != 1:
        raise CliError(f"{prefix!r} matches {len(matches)} reminders (krewd reminders list)")
    return matches[0]


def _reminder_line(r: dict[str, Any]) -> str:
    if r["status"] == "pending":
        state = f"due {_when(r['due_at'])}" + ("" if r["agent"] else ", no agent")
    else:
        state = f"fired {_when(r['fired_at'])}" + (", late" if r["late"] else "") + \
            (f", agent {r['agent_status']}" if r["agent_status"] else "")
    return f"{r['id'][:8]}  {state}\n          {r['text'].splitlines()[0][:100]}"


def _reminders(args: argparse.Namespace) -> int:
    if args.cmd == "remind":
        body: dict[str, Any] = {"text": args.text, "due_at": _remind_time(args.at), "by": "agent"}
        if args.no_agent:
            body["agent"] = False
        elif args.instructions is not None:
            body["instructions"] = args.instructions
        if args.attach:
            body["chats"] = [_chat_id(c) for c in args.attach]
        _asker(args, body)
        r = call("POST", "/api/reminders", body)
        print(f"Reminder set for {_when(r['due_at'])} ({r['id'][:8]})"
              + (", with an agent." if r["agent"] else ", without an agent.")
              + (" Set from chat " + r["source_session_id"] + "." if r["source_session_id"] else ""))
        return 0
    if args.reminders_action == "list":
        found = call("GET", "/api/reminders")
        if not found:
            print("No reminders.")
        for r in found:
            print(_reminder_line(r))
        return 0
    rid = _reminder_id(args.id)
    if args.reminders_action == "show":
        r = call("GET", f"/api/reminders/{rid}")
        print(_reminder_line(r))
        print(f"  agent: {'on' if r['agent'] else 'off'} ({r['engine']}), timezone {r['timezone']}")
        if r["chats"]:
            print("  attached: " + ", ".join(f"{c['title']} ({c['id']})" for c in r["chats"]))
        if r["session_id"]:
            print(f"  agent's chat: {r['session_id']}")
        print("Text:\n" + r["text"])
        if r["agent"]:
            print("Instructions:\n" + (r["instructions"] or "(none)"))
        if r["summary"]:
            print("Agent's answer:\n" + r["summary"])
    elif args.reminders_action == "cancel":
        call("DELETE", f"/api/reminders/{rid}")
        print("Deleted.")
    elif args.reminders_action == "run":
        r = call("POST", f"/api/reminders/{rid}/run")
        print(f"Started its agent in chat {r['session_id']}.")
    elif args.reminders_action == "update":
        body = {}
        if args.at:
            body["due_at"] = _remind_time(args.at)
        if args.text is not None:
            body["text"] = args.text
        if args.instructions is not None:
            body["instructions"] = args.instructions
        if args.agent:
            body["agent"] = args.agent == "on"
        if not body:
            raise CliError("nothing to change: give --at, --text, --instructions or --agent")
        print("Changed: " + _reminder_line(call("PATCH", f"/api/reminders/{rid}", body)))
    return 0


def _need_line(n: dict[str, Any]) -> str:
    due = f", due {_when(n['due_at'])}" if n.get("due_at") else ""
    snooze = f", snoozed until {_when(n['snoozed_until'])}" if n.get("snoozed_until") else ""
    return f"  {n['key']}: {n['title']} ({n['level']}{due}{snooze}){' - ' + n['source'] if n['source'] else ''}"


def _push_line() -> str:
    p = call("GET", "/api/push")
    if not p.get("configured"):
        return "off (no FCM key on this machine); the phone shows it only while the app is open"
    return f"FCM project {p.get('project')}, {p.get('phones', 0)} phone(s)" + \
        (f", last errors: {'; '.join(p['errors'][:2])}" if p.get("errors") else "")


def _needs(args: argparse.Namespace) -> int:
    if args.needs_action == "list":
        found = call("GET", "/api/needs")
        if not found:
            print("No open Needs you cards.")
        for n in found:
            print(_need_line(n))
        return 0
    if args.needs_action in ("done", "dismiss"):
        import urllib.parse

        action = "done" if args.needs_action == "done" else "dismissed"
        n = call("POST", f"/api/needs/key/{urllib.parse.quote(args.key, safe='')}", {"action": action})
        print(f"Marked {action}: {n['title']}")
        return 0
    body: dict[str, Any] = {"key": args.key, "title": args.title, "source": args.source, "again": args.again}
    if args.link:
        body["link"] = args.link
    if args.due:
        body["due_at"] = _due(args.due)
    if args.level:
        body["level"] = args.level
    if args.from_chat:
        body["session_id"] = _chat_id(args.from_chat)
    n = call("POST", "/api/needs", body)
    said = {"added": "Added", "updated": "Updated", "reopened": "Raised again"}.get(n["outcome"])
    if said is None:
        print(f"Not raised: the owner already marked this {n['status']} ({_when(n['closed_at'])}). "
              "Use --again only if it really needs them again.")
        return 0
    level = n["level"] + (f" (you suggested {n['suggested_level']})" if n.get("suggested_level") and
                          n["suggested_level"] != n["level"] else "")
    print(f"{said}: {n['title']}, level {level}." + (" The owner gets a notification." if n["outcome"] != "updated"
                                                      and n["level"] != "info" else ""))
    return 0


def _find_chats(args: argparse.Namespace) -> int:
    chats = call("GET", "/api/sessions") + (call("GET", "/api/sessions?archived=true") if args.archived else [])
    words = [w.lower() for w in args.words]
    found = [c for c in chats if all(w in (c["title"] or "").lower() for w in words)]
    found.sort(key=lambda c: c.get("updated_at") or "", reverse=True)
    if not found:
        print("No chat title has those words. Try fewer words, or --archived.")
        return 0
    for c in found[: max(1, args.limit)]:
        print(f"{c['id']}  {_when(c.get('updated_at'))}  {c['status']:<7} {c['title']}"
              + ("  (archived)" if c.get("archived") else ""))
    print("Name a chat in your reply by its full id: the app shows its title as a link that opens it.")
    return 0


def _secret(args: argparse.Namespace) -> int:
    import time

    fields = []
    for spec in args.field or []:
        kind, _, rest = spec.partition(":")
        label, _, selector = rest.partition(":")
        fields.append({"kind": kind.strip().lower(), "label": label.strip() or None, "selector": selector.strip() or None})
    body: dict[str, Any] = {"fields": fields or None, "submit": args.submit, "reason": args.reason}
    if args.tab:
        body["tab_id"] = args.tab
    req = call("POST", "/api/secrets", body)
    print(f"Asked the owner on the phone for {', '.join(f['label'] for f in req['fields'])} on {req['site']}. Waiting...",
          flush=True)
    deadline = time.time() + args.timeout
    try:
        while req["status"] == "pending" and time.time() < deadline:
            req = call("GET", f"/api/secrets/{req['id']}/wait?timeout=25")
    except KeyboardInterrupt:
        req = call("POST", f"/api/secrets/{req['id']}/cancel")
    if req["status"] == "pending":
        req = call("POST", f"/api/secrets/{req['id']}/cancel")
    if req["status"] == "filled":
        print(f"Filled and submitted. The page is now: {req.get('url')}\nCheck the page to see whether the sign-in worked.")
        return 0
    print(f"Not filled: {req['status']}" + (f" ({req['error']})" if req.get("error") else "")
          + ". Do not ask for the secret in the chat; tell the owner and stop, or ask again if they want to.")
    return 1


def _agent_session() -> str | None:
    return os.environ.get("CLAUDE_CODE_SESSION_ID") or os.environ.get("CODEX_THREAD_ID") or None


def _asker(args: argparse.Namespace, body: dict[str, Any]) -> dict[str, Any]:
    """Names the asking chat: --chat-id, else this agent session's chat (the server picks the one running turn)."""
    if getattr(args, "from_chat", None):
        body["session_id"] = _chat_id(args.from_chat)
    elif _agent_session():
        body["agent_session"] = _agent_session()
    return body


def _secret_run(args: argparse.Namespace) -> int:
    import shlex
    import subprocess
    import time

    command = list(args.command or [])
    if command and command[0] == "--":
        command = command[1:]
    if not command:
        raise CliError("name the command after --: krewd secret run --reason ... -- COMMAND [ARG]...")
    if os.path.basename(command[0]) in ("sudo", "su", "doas", "pkexec"):
        raise CliError("for admin commands use: krewd sudo --reason ... -- COMMAND [ARG]... (the owner approves each "
                       "one and Krewd runs it; the password never goes through your command)")
    fields = []
    for spec in args.field or []:
        kind, _, label = spec.partition(":")
        fields.append({"kind": kind.strip().lower(), "label": label.strip() or None})
    if args.env and len(args.env) != max(1, len(fields)):
        raise CliError(f"--env needs one name per field ({max(1, len(fields))})")
    shown = shlex.join(command)[:300]
    req = call("POST", "/api/secrets", _asker(args, {"fields": fields or None, "reason": args.reason, "command": shown}))
    claim = req.pop("claim")
    names = [f["name"] for f in req["fields"]]
    print(f"Asked the owner on the phone for {', '.join(f['label'] for f in req['fields'])} for: {shown}. Waiting...",
          file=sys.stderr, flush=True)
    deadline = time.time() + args.timeout
    try:
        while req["status"] == "pending" and time.time() < deadline:
            req = call("GET", f"/api/secrets/{req['id']}/wait?timeout=25")
    except KeyboardInterrupt:
        req = call("POST", f"/api/secrets/{req['id']}/cancel")
    if req["status"] == "pending":
        req = call("POST", f"/api/secrets/{req['id']}/cancel")
    if req["status"] != "filled":
        print(f"Not given: {req['status']}. Do not ask for the secret in the chat; tell the owner and stop, or ask "
              "again if they want to.", file=sys.stderr)
        return 1
    values = call("POST", f"/api/secrets/{req['id']}/take", {"claim": claim})["values"]
    ordered = [values[n] for n in names]
    values = None  # noqa: F841
    env = dict(os.environ)
    stdin_text = None
    if args.env:
        env.update(zip(args.env, ordered))
    else:
        stdin_text = "".join(v + "\n" for v in ordered)
    ordered = None  # noqa: F841
    print(f"Given. Running the command with it ({'in ' + ', '.join(args.env) if args.env else 'on its input'}); "
          "it is not shown or kept.", file=sys.stderr, flush=True)
    try:
        done = subprocess.run(command, input=stdin_text, text=True, env=env,
                              stdin=None if stdin_text is not None else subprocess.DEVNULL)
    except FileNotFoundError:
        raise CliError(f"no such command: {command[0]}") from None
    finally:
        stdin_text = env = None  # noqa: F841
    if done.returncode:
        print(f"The command ended with code {done.returncode}. Running it again asks the owner again.", file=sys.stderr)
    return done.returncode


def _sudo(args: argparse.Namespace) -> int:
    import time

    command = list(args.command or [])
    if command and command[0] == "--":
        command = command[1:]
    if command and command[0] == "sudo":
        command = command[1:]
    if not command:
        raise CliError("name the command after --: krewd sudo --reason ... -- COMMAND [ARG]...")
    req = call("POST", "/api/secrets", _asker(args, {"sudo": True, "argv": command, "cwd": os.getcwd(),
                                                     "reason": args.reason}))
    claim = req.pop("claim")
    print(f"Asked the owner on the phone to approve: sudo {req['command']}. Waiting...", file=sys.stderr, flush=True)
    deadline = time.time() + args.timeout
    try:
        while req["status"] == "pending" and time.time() < deadline:
            req = call("GET", f"/api/secrets/{req['id']}/wait?timeout=25")
    except KeyboardInterrupt:
        req = call("POST", f"/api/secrets/{req['id']}/cancel")
    if req["status"] == "pending":
        req = call("POST", f"/api/secrets/{req['id']}/cancel")
    if req["status"] != "filled":
        print(f"Not approved: {req['status']}. Do not ask for the password in the chat or work around sudo; tell the "
              "owner what you need, or ask again if they want to.", file=sys.stderr)
        return 1
    print("Approved. Running it as root:", file=sys.stderr, flush=True)
    after = 0
    while True:
        out = call("POST", f"/api/secrets/{req['id']}/output", {"claim": claim, "after": after, "wait": 20}, timeout=40)
        if out["skipped"]:
            print(f"[{out['skipped']} bytes of output not kept]", flush=True)
        if out["text"]:
            sys.stdout.write(out["text"])
            sys.stdout.flush()
        after = out["next"]
        if out["finished"]:
            break
    if out.get("error"):
        print(f"The command did not finish: {out['error']}.", file=sys.stderr)
    code = out["returncode"]
    if code is None:
        return 1
    if code:
        print(f"Ended with code {code}. If sudo said the password was wrong, ask again; each try asks the owner.",
              file=sys.stderr)
    return code if code >= 0 else 1  # killed by a signal: a plain failure


def _ask(args: argparse.Namespace) -> int:
    import time

    body = _asker(args, {"question": args.text, "placeholder": args.placeholder or "", "multiline": args.multiline,
                         "timeout": args.timeout})
    ask = call("POST", "/api/asks", body)
    print("Asked the owner in the app. Waiting for the answer...", file=sys.stderr, flush=True)
    try:
        while ask["status"] == "pending" and time.time() < ask["expires_at"] + 5:
            ask = call("GET", f"/api/asks/{ask['id']}/wait?timeout=25")
    except KeyboardInterrupt:
        ask = call("POST", f"/api/asks/{ask['id']}/cancel")
    if ask["status"] == "pending":
        ask = call("POST", f"/api/asks/{ask['id']}/cancel")
    if ask["status"] != "answered":
        print(f"No answer: {ask['status']}. Tell the owner in the chat what you need, or ask again later.",
              file=sys.stderr)
        return 1
    print(ask["answer"])
    return 0


def _location(args: argparse.Namespace) -> int:
    import time

    body = _asker(args, {"question": args.reason, "kind": "location", "timeout": args.timeout})
    ask = call("POST", "/api/asks", body)
    print("Asked the owner to share their location in the app. Waiting...", file=sys.stderr, flush=True)
    try:
        while ask["status"] == "pending" and time.time() < ask["expires_at"] + 5:
            ask = call("GET", f"/api/asks/{ask['id']}/wait?timeout=25")
    except KeyboardInterrupt:
        ask = call("POST", f"/api/asks/{ask['id']}/cancel")
    if ask["status"] == "pending":
        ask = call("POST", f"/api/asks/{ask['id']}/cancel")
    if ask["status"] != "answered":
        print(f"Not shared: {ask['status']}. Do not guess it; ask the owner in the chat for the area instead.",
              file=sys.stderr)
        return 1
    print(ask["answer"])
    return 0


def _phone(args: argparse.Namespace) -> int:
    """Phone control: ask for the owner's phone, then read and use its screen (see phone.py)."""
    import time

    action = args.phone_action
    if action == "start":
        body = _asker(args, {"question": args.reason, "kind": "phone", "timeout": args.timeout})
        ask = call("POST", "/api/asks", body)
        print("Asked the owner to allow phone control (they tap Allow in the Krewd app on the phone). Waiting...",
              file=sys.stderr, flush=True)
        try:
            while ask["status"] == "pending" and time.time() < ask["expires_at"] + 5:
                ask = call("GET", f"/api/asks/{ask['id']}/wait?timeout=25")
        except KeyboardInterrupt:
            ask = call("POST", f"/api/asks/{ask['id']}/cancel")
        if ask["status"] == "pending":
            ask = call("POST", f"/api/asks/{ask['id']}/cancel")
        if ask["status"] != "answered":
            print(f"Not allowed: {ask['status']}. Do not try another way to reach the phone; tell the owner in the chat.",
                  file=sys.stderr)
            return 1
        print(ask["answer"])
        return 0
    if action == "status":
        state = call("GET", "/api/phone")
        if not state["phones"]:
            print("No phone is linked now. That is normal: a phone turns phone control on only while a chat uses it "
                  "(`krewd phone start` asks).")
        for phone in state["phones"]:
            print(f"{phone['name']}: linked" + (f", in use by chat {phone['busy']}" if phone.get("busy") else ", free"))
        return 0
    if action == "stop":
        state = call("POST", "/api/phone/release", _asker(args, {}))
        print("Phone control ended." if state["released"] else "This chat was not using a phone.")
        return 0
    op, cmd_args, timeout = action, {}, 20.0
    if action == "screen":
        cmd_args = {"changes": args.changes, "bounds": args.bounds}
    elif action in ("tap", "long"):
        if len(args.target) == 1:
            cmd_args = {"ref": args.target[0]}
        elif len(args.target) == 2:
            cmd_args = {"x": args.target[0], "y": args.target[1]}
        else:
            raise CliError(f"{action} takes an element number (from `krewd phone screen`) or X Y")
    elif action == "type":
        cmd_args = {"text": args.text, "enter": args.enter, "append": args.append}
        if args.into is not None:
            cmd_args["ref"] = args.into
    elif action == "scroll":
        cmd_args = {"direction": args.direction}
        if args.into is not None:
            cmd_args["ref"] = args.into
    elif action == "swipe":
        cmd_args = {"x": args.x1, "y": args.y1, "x2": args.x2, "y2": args.y2, "ms": args.ms}
    elif action in ("back", "home", "recents", "notifications", "enter"):
        op, cmd_args = "key", {"key": action}
    elif action == "open":
        cmd_args = {"app": " ".join(args.app)}
    elif action == "apps":
        cmd_args = {"query": " ".join(args.words)} if args.words else {}
    elif action == "wait":
        cmd_args = {"seconds": args.seconds}
        timeout = args.seconds + 10
    result = call("POST", "/api/phone/command", _asker(args, {"op": op, "args": cmd_args, "timeout": timeout}),
                  timeout=timeout + 15)
    if not result["ok"]:
        print(result["text"], file=sys.stderr)
        return 1
    if op == "shot":
        print(f"Screenshot saved: {result['path']}\nOpen that file to look at it. It shows everything on the screen "
              "(notifications too); the owner sees it in the chat.")
        return 0
    print(result["text"])
    return 0


def _browsers(args: argparse.Namespace) -> int:
    """People's own browsers: list, add, use (this chat), start, stop."""
    action = args.browser_action
    if action == "list":
        state = call("GET", "/api/browsers")
        for b in state["browsers"]:
            print(f"{b['name']:<12} {'running' if b['running'] else 'stopped':<8} port {b['port']}  {b['profile']}")
        idle = state.get("idle_minutes")
        print(f"A person's browser starts when a chat that uses it calls browser-harness, and stops after "
              f"{idle:g} idle minutes." if idle else "A person's browser starts when a chat uses it; it is never stopped by itself.")
        return 0
    if action == "add":
        b = call("POST", "/api/browsers", {"name": args.name})
        print(f"Browser {b['name']}: own profile {b['profile']}, DevTools port {b['port']}. It starts when a chat "
              f"uses it (krewd browser use {b['name']}); its logins are its own.")
        return 0
    if action == "use":
        body: dict[str, Any] = {"browser": args.name}
        if args.from_chat:
            body["session_id"] = _chat_id(args.from_chat)
        else:
            agent = os.environ.get("CLAUDE_CODE_SESSION_ID") or os.environ.get("CODEX_THREAD_ID")
            if not agent:
                raise CliError("give --chat-id (your chat's id is in your first prompt)")
            body["agent_session"] = agent
        b = call("POST", "/api/browser/use", body)
        print(f"This chat now uses the browser {b['name']} (DevTools {b['cdp_url']}, tmux {b['tmux']}). Your next "
              "browser-harness call attaches there (and starts it if needed); open your tab with new_tab().")
        return 0
    if action == "start":
        b = call("POST", f"/api/browsers/{args.name}/start", timeout=90)
        print(f"Browser {b['name']} is running (DevTools {b['cdp_url']}; watch it: tmux attach -t {b['tmux']}).")
        return 0
    b = call("POST", f"/api/browsers/{args.name}/stop", timeout=90)
    print(f"Browser {b['name']} stopped; its logins stay in {b['profile']}.")
    return 0


def _browser(args: argparse.Namespace) -> int:
    if args.browser_action in ("list", "add", "use", "start", "stop"):
        return _browsers(args)
    state = call("GET", "/api/browser/tabs")
    if not state.get("available"):
        raise CliError(state.get("reason") or "the agents' browser is not running")
    tabs = state["tabs"]
    if args.browser_action == "tabs":
        for t in tabs:
            print(f"{t['id']}  {t.get('browser', 'main'):<10}  {t['view']:<10}  {t['title'][:60]}  {t['url'][:80]}")
        return 0
    ids = [t["id"] for t in tabs if t["id"].lower().startswith(args.tab.lower())]
    if len(ids) != 1:
        raise CliError(f"{args.tab!r} matches {len(ids)} tabs (krewd browser tabs)")
    call("POST", f"/api/browser/tabs/{ids[0]}/view", {"mode": args.mode, "by_agent": True})
    print(f"Tab {ids[0]} is now {args.mode}"
          + (" (laid out for the owner's phone)." if args.mode == "vertical" else " (the normal window)."))
    return 0


def _security(args: argparse.Namespace) -> int:
    state = call("GET", "/api/security")
    if args.security_action == "status":
        keys = state.get("keys", [])
        print("Owner keys: " + (str(len(keys)) if keys else "none yet (setup: ./master.sh token)"))
        names = {k["id"]: k["name"] for k in keys}
        for k in keys:
            transports = set(k.get("transports") or [])
            kind = "passkey on a security key" if transports & {"usb", "nfc"} and "internal" not in transports else "passkey"
            print(f"  {k['id']}  {k['name']} ({kind})")
        print("Passkeys: " + (f"on, for {state['passkey_rp_id']}" if state.get("passkey_rp_id") else
                              "off (KREWD_PASSKEY_RP_ID and KREWD_PASSKEY_CERTS in krewd.env)"))
        print("Phones and browsers:")
        for d in state["devices"]:
            via = names.get(d.get("key") or "", "no valid key")
            print(f"  {d['id'][:8]}  {d['name']}  added with {via} {_when(d['created_at'])}, last seen {_when(d['last_seen'])}")
        return 0
    if args.security_action == "remove-key":
        result = call("POST", f"/api/security/keys/{args.key}/remove")
        print(f"Removed {result['removed']}." + (f" Phones removed with it: {len(result['phones_removed'])}." if result["phones_removed"] else ""))
        return 0
    if args.security_action == "revoke":
        ids = [d["id"] for d in state["devices"] if d["id"].startswith(args.phone.lower())]
        if len(ids) != 1:
            raise CliError(f"{args.phone!r} matches {len(ids)} phones (krewd security status)")
        call("POST", f"/api/security/devices/{ids[0]}/revoke")
        print("Removed. That phone can no longer use Krewd.")
        return 0
    call("POST", "/api/security/reset")
    print("Reset: no owner keys and no phones now. Run ./master.sh token and open its code on your phone to set up again.")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="krewd", description=__doc__, epilog=RULES, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    sub = parser.add_subparsers(dest="cmd", required=True)

    chat = sub.add_parser("chat", help="read a Krewd chat (CHAT is its id or the first characters)")
    csub = chat.add_subparsers(dest="chat_action", required=True)
    hist = csub.add_parser("history", help="the chat's messages without tool calls")
    hist.add_argument("chat")
    hist.add_argument("--last", type=int, default=30, help="how many messages from the end (default 30)")
    hist.add_argument("--after", type=int, default=0, help="only messages after this event seq")
    find = csub.add_parser("find", help="earlier chats whose title has these words, newest first, with full ids")
    find.add_argument("words", nargs="*")
    find.add_argument("--archived", action="store_true", help="also archived chats")
    find.add_argument("--limit", type=int, default=20)
    prompt = csub.add_parser("prompt", help="draft a message to another chat; it goes only when the owner sends it",
                             epilog=SIDE_RULES, formatter_class=argparse.RawDescriptionHelpFormatter)
    prompt.add_argument("chat", help="the chat to message: one the owner attached with @, or a linked one")
    prompt.add_argument("--reply", action="store_true", help="its reply to this message comes back to your chat")
    _text_args(prompt)

    _board_args(sub)

    side = sub.add_parser("side", help="side sessions and sub-agents of a chat (only when the owner asks)",
                          epilog=SIDE_RULES, formatter_class=argparse.RawDescriptionHelpFormatter)
    sidesub = side.add_subparsers(dest="side_action", required=True)
    prop = sidesub.add_parser("propose", help="draft a new side session or sub-agent; the owner picks the agent "
                              "and model and sends it", epilog=SIDE_RULES, formatter_class=argparse.RawDescriptionHelpFormatter)
    prop.add_argument("--mode", choices=["side", "subagent"], required=True,
                      help="subagent: each reply it finishes comes back to your chat; side: nothing comes back")
    prop.add_argument("--title", default="", help="a short title for the new chat")
    prop.add_argument("--engine", help="the agent to suggest (the owner can change it); default: the owner's pick")
    _text_args(prop)
    lst = sidesub.add_parser("list", help="this chat's parent, side sessions, sub-agents and the chats it waits on")
    lst.add_argument("--chat-id", dest="from_chat", help="your chat's id (default: the one chat running a turn)")

    secret = sub.add_parser("secret", help="ask the owner to fill a sign-in or code on the phone (never shown to you)")
    ssub = secret.add_subparsers(dest="secret_action", required=True)
    ask = ssub.add_parser("request", help="wait until the owner fills the page's login (or code) on the phone")
    ask.add_argument("--field", action="append", metavar="KIND[:LABEL[:SELECTOR]]",
                     help="username, email, password, otp or text; repeat for several (default username and password)")
    ask.add_argument("--submit", default="enter", help="enter (default), none, or a CSS selector to click")
    ask.add_argument("--reason", required=True, help="one line for the owner: what you are signing in to and why")
    ask.add_argument("--tab", help="the tab id (default: the tab your task is using)")
    ask.add_argument("--timeout", type=int, default=600, help="seconds to wait for the owner (default 600)")

    run = ssub.add_parser("run", help="run a command with a secret the owner gives on the phone (never shown to you)")
    run.add_argument("--field", action="append", metavar="KIND[:LABEL]",
                     help="password, otp, text, username or email, with a label for the owner; repeat for several "
                          "(default one password labelled Secret)")
    run.add_argument("--env", action="append", metavar="NAME",
                     help="put the values in these environment variables (one per field) instead of the standard input")
    run.add_argument("--reason", required=True, help="one line for the owner: what the secret is for and why")
    run.add_argument("--timeout", type=int, default=600, help="seconds to wait for the owner (default 600)")
    run.add_argument("--chat-id", dest="from_chat", help="your chat's id (default: your agent session's chat)")
    run.add_argument("command", nargs=argparse.REMAINDER, help="-- then the command and its arguments")

    su = sub.add_parser("sudo", help="run an admin command once the owner approves it on the phone (asks every time)")
    su.add_argument("--reason", required=True, help="one line for the owner: what the command does and why")
    su.add_argument("--timeout", type=int, default=600, help="seconds to wait for the approval (default 600, the most)")
    su.add_argument("--chat-id", dest="from_chat", help="your chat's id (default: your agent session's chat)")
    su.add_argument("command", nargs=argparse.REMAINDER, help="-- then the command and its arguments")

    q = sub.add_parser("ask", help="ask the owner for a normal answer (not a secret) and print it")
    q.add_argument("--text", required=True, help="the question")
    q.add_argument("--placeholder", help="a hint shown in the empty answer box")
    q.add_argument("--multiline", action="store_true", help="a box for several lines")
    q.add_argument("--timeout", type=int, default=1800, help="seconds to wait (30 to 3600, default 1800)")
    q.add_argument("--chat-id", dest="from_chat", help="your chat's id (default: your agent session's chat)")

    loc = sub.add_parser("location", help="ask the owner to share their current location (each time) and print it")
    loc.add_argument("--reason", required=True, help="why you need it, one line (shown to the owner)")
    loc.add_argument("--timeout", type=int, default=600, help="seconds to wait (30 to 3600, default 600)")
    loc.add_argument("--chat-id", dest="from_chat", help="your chat's id (default: your agent session's chat)")

    storage = sub.add_parser("storage", help="manage shared storage on the connected, opted-in Android phone")
    operations = storage.add_subparsers(dest="operation", required=True)
    for op in ("list", "mkdir", "put", "move"):
        cmd = operations.add_parser(op)
        cmd.add_argument("--chat-id", dest="from_chat")
        if op in ("move", "put"):
            cmd.add_argument("source", help="shared file on this server" if op == "put" else "existing phone path")
        if op == "list":
            cmd.add_argument("--offset", type=int, default=0)
            cmd.add_argument("path", nargs="?", default=".")
        else:
            cmd.add_argument("path", help="phone path relative to shared storage, including the file name")

    ph = sub.add_parser("phone", help="use the owner's Android phone (after they allow it): read and act on its screen")
    phsub = ph.add_subparsers(dest="phone_action", required=True)
    def phone_cmd(name: str, help_: str) -> argparse.ArgumentParser:
        sp = phsub.add_parser(name, help=help_)
        sp.add_argument("--chat-id", dest="from_chat", help="your chat's id (default: your agent session's chat)")
        return sp
    st = phone_cmd("start", "ask the owner to let this chat use their phone (Allow on the phone)")
    st.add_argument("--reason", required=True, help="why you need the phone, one line (shown to the owner)")
    st.add_argument("--timeout", type=int, default=600, help="seconds to wait (30 to 3600, default 600)")
    phone_cmd("status", "the phones with phone control on, and which chat uses each")
    phone_cmd("stop", "end this chat's phone control")
    sc = phone_cmd("screen", "the screen as numbered text (the elements you can act on)")
    sc.add_argument("--changes", action="store_true", help="only what changed since your last read")
    sc.add_argument("--bounds", action="store_true", help="add each element's centre as @x,y")
    phone_cmd("shot", "a screenshot (only when the text is not enough); prints the file to open")
    for name, help_ in (("tap", "tap an element by its number, or a point X Y"), ("long", "long-press an element or X Y")):
        phone_cmd(name, help_).add_argument("target", type=int, nargs="+", help="N (from screen) or X Y")
    ty = phone_cmd("type", "type text into a field (replaces what is there)")
    ty.add_argument("text")
    ty.add_argument("--into", type=int, help="the field's number (default: the focused field)")
    ty.add_argument("--append", action="store_true", help="add to the field's text instead of replacing it")
    ty.add_argument("--enter", action="store_true", help="press the keyboard's action key after (send, search, go)")
    sr = phone_cmd("scroll", "scroll the screen or one list")
    sr.add_argument("direction", choices=["up", "down", "left", "right"])
    sr.add_argument("--in", dest="into", type=int, help="the list's number (default: the biggest scrollable one)")
    sw = phone_cmd("swipe", "swipe from X1 Y1 to X2 Y2")
    for name in ("x1", "y1", "x2", "y2"):
        sw.add_argument(name, type=int)
    sw.add_argument("--ms", type=int, default=300, help="how long the swipe takes (default 300)")
    for name, help_ in (("back", "the Back button"), ("home", "the Home screen"), ("recents", "the recent apps"),
                        ("notifications", "pull down the notifications"), ("enter", "the keyboard's action key")):
        phone_cmd(name, help_)
    phone_cmd("open", "open an app by its name or package").add_argument("app", nargs="+")
    phone_cmd("apps", "list the phone's apps (optionally only those matching WORDS)").add_argument("words", nargs="*")
    phone_cmd("wait", "wait until the screen changes (or SECONDS pass)").add_argument("seconds", type=float, nargs="?", default=5)

    sec = sub.add_parser("security", help="the owner's phones, browsers and passkeys (from this machine)")
    secsub = sec.add_subparsers(dest="security_action", required=True)
    secsub.add_parser("status")
    secsub.add_parser("revoke").add_argument("phone", help="the phone's id or its first characters")
    secsub.add_parser("remove-key", help="remove an owner key (not the last one); phones added with it go too").add_argument(
        "key", help="the key's id (krewd security status)")
    secsub.add_parser("reset", help="lost phone and keys: remove every owner key and phone, make a new setup token")

    br = sub.add_parser("browser", help="the agents' Brave tabs and their view (vertical for the phone, horizontal), "
                        "and people's own browsers (list, add, use, start, stop)")
    brsub = br.add_subparsers(dest="browser_action", required=True)
    brsub.add_parser("tabs", help="the tabs with their view")
    view = brsub.add_parser("view", help="lay a tab out for the owner's phone (vertical) or the normal window (horizontal); "
                            "it keeps that view until someone changes it")
    view.add_argument("tab", help="the tab's DevTools target id (browser-harness current_tab()) or its first characters")
    view.add_argument("mode", choices=["vertical", "horizontal"])
    brsub.add_parser("list", help="the browsers: main (the usual one) and each person's own, with their own logins")
    badd = brsub.add_parser("add", help="add a person's own browser (own profile and logins), named after them")
    badd.add_argument("name", help="short lowercase name, e.g. the person's first name")
    buse = brsub.add_parser("use", help="this chat uses that browser from now on (main: the usual one)")
    buse.add_argument("name")
    buse.add_argument("--chat-id", dest="from_chat", help="the chat's id, when not run from that chat's agent")
    for name, text in (("start", "start a person's browser now"), ("stop", "stop a person's browser (logins stay)")):
        brsub.add_parser(name, help=text).add_argument("name")

    needs = sub.add_parser("needs", help="Needs you cards for the owner (things to do or decide, with a due time)",
                           description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    nsub = needs.add_subparsers(dest="needs_action", required=True)
    nadd = nsub.add_parser("add", help="add a card, or update the one with this key")
    nadd.add_argument("--key", required=True, help="stable key: the same thing seen again is the same card")
    nadd.add_argument("--title", required=True)
    nadd.add_argument("--source", default="", help="where it comes from, e.g. 'Zoho People popup'")
    nadd.add_argument("--link", help="https://... or krewd://chat/<id> (default: your chat)")
    nadd.add_argument("--due", help="19:00, 'in 2h' or an ISO time")
    nadd.add_argument("--level", choices=["info", "action", "urgent", "critical"],
                      help="a suggestion; Krewd's rules decide (agents get at most urgent)")
    nadd.add_argument("--again", action="store_true", help="raise it again even though the owner closed it")
    nadd.add_argument("--chat-id", dest="from_chat", help="your chat's id (from your first prompt)")
    nsub.add_parser("list", help="the open cards")
    for name in ("done", "dismiss"):
        nsub.add_parser(name, help=f"mark a card {name}").add_argument("key")
    alert = sub.add_parser("alert", help="notifications on the owner's phone")
    asub = alert.add_subparsers(dest="alert_action", required=True)
    atest = asub.add_parser("test", help="send a test alert through push (the owner's check)")
    atest.add_argument("--level", choices=["action", "urgent"], default="action",
                       help="a Critical test alarm only from the app (Settings > Alerts)")

    remind = sub.add_parser("remind", help="set a one-time reminder for the owner (owner's ask only)")
    remind.add_argument("--at", required=True, metavar="WHEN",
                        help="19:00 (today, else tomorrow), 'tomorrow 10:00', 'in 2h' or '2026-12-07 15:30'")
    remind.add_argument("--text", required=True, help="what to remind the owner of")
    rgroup = remind.add_mutually_exclusive_group()
    rgroup.add_argument("--instructions", help="what the agent does when it fires (default: Krewd's "
                        "\"use memory to make this useful\"); only what the owner asked for")
    rgroup.add_argument("--no-agent", action="store_true", help="a plain reminder: no agent runs")
    remind.add_argument("--attach", action="append", metavar="CHAT",
                        help="another chat for the agent to read (the chat it is set in is always included)")
    remind.add_argument("--chat-id", dest="from_chat", help="your chat's id (default: your agent session's chat)")
    reminders = sub.add_parser("reminders", help="list, show, change, cancel or re-run reminders")
    remsub = reminders.add_subparsers(dest="reminders_action", required=True)
    remsub.add_parser("list")
    for name in ("show", "cancel", "run"):
        remsub.add_parser(name).add_argument("id")
    rupd = remsub.add_parser("update", help="change a reminder that has not fired yet")
    rupd.add_argument("id")
    rupd.add_argument("--at", metavar="WHEN")
    rupd.add_argument("--text")
    rupd.add_argument("--instructions")
    rupd.add_argument("--agent", choices=["on", "off"])

    sched = sub.add_parser("schedule", help="check a 5-field cron schedule and show its next runs")
    sched.add_argument("cron")
    sched.add_argument("--timezone")

    routines = sub.add_parser("routines", help="list, show, create and change routines", epilog=RULES,
                              formatter_class=argparse.RawDescriptionHelpFormatter)
    rsub = routines.add_subparsers(dest="action", required=True)
    rsub.add_parser("list")
    for name in ("show", "pause", "resume", "delete", "versions"):
        rsub.add_parser(name).add_argument("id")
    run = rsub.add_parser("run")
    run.add_argument("id")
    run.add_argument("--trigger", help="which trigger to run as (default: the first)")
    later = rsub.add_parser("later", help="during a run: try this trigger again later (its next attempt)")
    later.add_argument("id")
    when = later.add_mutually_exclusive_group(required=True)
    when.add_argument("--in", dest="in_", metavar="5m", help="minutes (5m) or hours (1h) from now")
    when.add_argument("--at", metavar="19:05", help="a local time today (or tomorrow if passed)")
    later.add_argument("--reason", required=True, help="why it could not be done yet, shown to the next attempt")
    result = rsub.add_parser("result", help="during a run: it failed, or it waits for the owner (its chat is kept)")
    result.add_argument("id")
    result.add_argument("outcome", choices=["failed", "waiting"])
    result.add_argument("--reason", required=True, help="one line: what went wrong, or what the owner must answer")
    skip = rsub.add_parser("skip", help="skip coming runs of one trigger or all (a leave day); --clear undoes it")
    skip.add_argument("id")
    skip.add_argument("--trigger", help="only this trigger (default: every trigger)")
    sgroup = skip.add_mutually_exclusive_group(required=True)
    sgroup.add_argument("--today", action="store_true", help="every firing left today, and today's pending retries")
    sgroup.add_argument("--runs", type=int, metavar="N", help="the next N firings (1 to 100)")
    sgroup.add_argument("--clear", action="store_true", help="skip nothing")
    notes = rsub.add_parser("notes", help="show or change the notes kept between runs")
    notes.add_argument("id")
    ngroup = notes.add_mutually_exclusive_group()
    ngroup.add_argument("--set", dest="set_text")
    ngroup.add_argument("--set-file")
    ngroup.add_argument("--append")
    ngroup.add_argument("--replace", nargs=2, metavar=("OLD", "NEW"),
                        help="swap one exact passage of the notes for NEW (fix the note a lesson corrects)")
    ngroup.add_argument("--remove", metavar="OLD", help="delete one exact passage (a whole line goes with its break)")
    ngroup.add_argument("--history", action="store_true", help="earlier texts of the notes, newest first")
    ngroup.add_argument("--restore", type=int, metavar="N", help="put back the earlier text numbered N in --history")
    notes.add_argument("--by", choices=["agent", "owner"], default="agent")

    def editable(p: argparse.ArgumentParser, required: bool) -> None:
        p.add_argument("--title", required=required)
        p.add_argument("--schedule", help="one trigger: 5-field cron, e.g. '0 19 * * 1-5' (weekdays 19:00)")
        p.add_argument("--trigger", nargs=2, action="append", metavar=("NAME", "CRON"),
                       help="add or change a named trigger, e.g. --trigger check-in '55 9 * * 1-5' (repeatable)")
        p.add_argument("--attempts", nargs=2, action="append", metavar=("NAME", "N"),
                       help="how many tries a trigger's firing gets (1 to 10, default 1)")
        group = p.add_mutually_exclusive_group(required=required)
        group.add_argument("--instructions")
        group.add_argument("--instructions-file")
        p.add_argument("--timezone", help="default: the Krewd machine's timezone")
        p.add_argument("--engine", help="agent id from engines.toml (default: Krewd's default agent)")
        p.add_argument("--mode")
        p.add_argument("--auto-approve", choices=["on", "off"])
        p.add_argument("--note", help="why it changed; kept with the version")
        p.add_argument("--by", choices=["agent", "owner"], default="agent")

    create = rsub.add_parser("create", epilog=RULES, formatter_class=argparse.RawDescriptionHelpFormatter)
    editable(create, True)
    create.add_argument("--paused", action="store_true", help="create it paused")
    update = rsub.add_parser("update", epilog=RULES, formatter_class=argparse.RawDescriptionHelpFormatter)
    update.add_argument("id")
    editable(update, False)
    update.add_argument("--remove-trigger", action="append", metavar="NAME")
    update.add_argument("--pause-trigger", action="append", metavar="NAME")
    update.add_argument("--resume-trigger", action="append", metavar="NAME")

    args = parser.parse_args(argv)
    try:
        if args.cmd == "side":
            return _side(args)
        if args.cmd == "chat" and args.chat_action == "prompt":
            body = {"kind": "prompt", "text": _text(args), "returns": args.reply, "target_id": _chat_id(args.chat)}
            if args.from_chat:
                body["session_id"] = _chat_id(args.from_chat)
            _proposed(call("POST", "/api/proposals", body))
            return 0
        if args.cmd == "chat" and args.chat_action == "find":
            return _find_chats(args)
        if args.cmd == "wait":
            return _wait(args)
        if args.cmd in ("board", "card"):
            return _board(args)
        if args.cmd in ("remind", "reminders"):
            return _reminders(args)
        if args.cmd == "needs":
            return _needs(args)
        if args.cmd == "alert":
            a = call("POST", "/api/alerts/test", {"level": args.level})
            print(f"Sent a {a['level']} test alert ({a['id'][:8]}). Push: {_push_line()}")
            return 0
        if args.cmd == "chat":
            chat_id = _chat_id(args.chat)
            for m in call("GET", f"/api/sessions/{chat_id}/transcript?after={args.after}&last={args.last}"):
                print(f"[{m['seq']}] {m['from']}:\n{m['text'].strip()}\n")
            return 0
        if args.cmd == "secret":
            return _secret_run(args) if args.secret_action == "run" else _secret(args)
        if args.cmd == "ask":
            return _ask(args)
        if args.cmd == "location":
            return _location(args)
        if args.cmd == "storage":
            body = {"op": args.operation, "path": args.path, "offset": getattr(args, "offset", 0)}
            if args.operation == "put":
                body["source"] = os.path.abspath(os.path.expanduser(args.source))
            elif args.operation == "move":
                body["source"] = args.source
            result = call("POST", "/api/phone/storage/command", _asker(args, body), timeout=950)
            print(result["text"])
            return 0 if result["ok"] else 1
        if args.cmd == "phone":
            return _phone(args)
        if args.cmd == "sudo":
            return _sudo(args)
        if args.cmd == "browser":
            return _browser(args)
        if args.cmd == "security":
            return _security(args)
        if args.cmd == "schedule":
            body = {"schedule": args.cron}
            if args.timezone:
                body["timezone"] = args.timezone
            p = call("POST", "/api/routines/preview", body)
            print(f"{p['schedule_text']} ({p['schedule']}, {p['timezone']})")
            for t in p["next_runs"]:
                print("  " + _when(t))
            return 0
        if args.action == "list":
            found = call("GET", "/api/routines")
            if not found:
                print("No routines yet.")
            for r in found:
                print(_line(r))
            return 0
        if args.action == "create":
            body = _fields(args)
            if "triggers" not in body:
                raise CliError("give --schedule CRON or one or more --trigger NAME CRON")
            if args.paused:
                body["enabled"] = False
            r = call("POST", "/api/routines", body)
            print("Created:")
            show(call("GET", f"/api/routines/{r['id']}"))
            return 0
        routine_id = resolve(args.id)
        if args.action == "show":
            show(call("GET", f"/api/routines/{routine_id}"))
        elif args.action == "update":
            current = call("GET", f"/api/routines/{routine_id}")
            body = _fields(args, current)
            if len(body) <= 1:
                raise CliError("nothing to change: give --title, --trigger, --instructions or another option")
            call("PATCH", f"/api/routines/{routine_id}", body)
            show(call("GET", f"/api/routines/{routine_id}"))
        elif args.action in ("pause", "resume"):
            r = call("PATCH", f"/api/routines/{routine_id}", {"enabled": args.action == "resume", "by": "agent"})
            print(_line(r))
        elif args.action == "run":
            run_body = {"trigger": args.trigger} if args.trigger else {}
            run = call("POST", f"/api/routines/{routine_id}/run", run_body)
            print(f"Run {run['id'][:8]} ({','.join(run.get('triggers') or [])}) {run['status']}: it runs in its own "
                  f"chat {run['session_id']}.")
        elif args.action == "result":
            call("POST", f"/api/routines/{routine_id}/result", {"result": args.outcome, "reason": args.reason})
            print(f"This run is marked {args.outcome}; its chat is kept for the owner. Tell the owner in your reply.")
        elif args.action == "later":
            body = _later_time(args.in_) if args.in_ else _at_time(args.at)
            body["reason"] = args.reason
            t = call("POST", f"/api/routines/{routine_id}/later", body)
            print(f"Follow-up set: {t['parent']} again at {_when(t['next_run_at'])}, attempt {t['attempt']} of "
                  f"{t['max_attempts']}. End this run now; the next attempt comes into this chat.")
        elif args.action == "skip":
            body: dict[str, Any] = {"today": True} if args.today else {"runs": 0 if args.clear else args.runs}
            if args.trigger:
                body["trigger"] = args.trigger
            r = call("POST", f"/api/routines/{routine_id}/skip", body)
            for t in r.get("triggers") or []:
                if t["kind"] == "cron" and (not args.trigger or t["name"] == args.trigger.strip().lower()):
                    n = t.get("skip_runs") or 0
                    print(f"  {t['name']}: " + (f"skipping the next {n} run{'s' if n != 1 else ''}" if n
                                                 else "not skipping"))
            print(f"Next real run: {_when(r.get('next_live_at'))}")
        elif args.action == "notes":
            if args.history:
                rows = call("GET", f"/api/routines/{routine_id}/notes/history")
                if not rows:
                    print("(no earlier notes)")
                for h in rows:
                    print(f"--- {h['id']}: before a {h['change']} by {h['changed_by']}, {_when(h['changed_at'])}")
                    print(h["notes"] or "(empty)")
                return 0
            if args.restore is not None:
                r = call("POST", f"/api/routines/{routine_id}/notes/restore", {"id": args.restore, "by": args.by})
                print(f"Notes restored to {args.restore} ({len(r.get('notes') or '')} characters).")
                return 0
            body: dict[str, Any] = {"by": args.by}
            if args.replace is not None:
                body |= {"replace": args.replace[0], "notes": args.replace[1]}
            elif args.remove is not None:
                body |= {"replace": args.remove, "notes": ""}
            elif args.set_file:
                with open(os.path.expanduser(args.set_file)) as f:
                    body["notes"] = f.read()
            elif args.append is not None:
                body |= {"notes": args.append, "append": True}
            elif args.set_text is not None:
                body["notes"] = args.set_text
            else:
                print(call("GET", f"/api/routines/{routine_id}").get("notes") or "(no notes yet)")
                return 0
            r = call("PUT", f"/api/routines/{routine_id}/notes", body)
            print(f"Notes saved ({len(r.get('notes') or '')} characters).")
        elif args.action == "delete":
            call("DELETE", f"/api/routines/{routine_id}")
            print("Deleted the routine. Its run chats stay as ordinary tasks.")
        elif args.action == "versions":
            for v in call("GET", f"/api/routines/{routine_id}/versions"):
                trig = ", ".join(f"{t['name']} {t['schedule']}" for t in v.get("triggers") or []) or v["schedule"]
                print(f"v{v['version']}  {_when(v['created_at'])}  by {v['changed_by']}  {trig}  "
                      f"{v['note'] or ''}\n    {v['instructions'][:300]}")
        return 0
    except CliError as exc:
        print(f"krewd: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
