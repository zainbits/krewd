<p align="center">
  <img src="docs/media/huddle.svg" width="120" alt="Krewd: three crew faces in a huddle">
</p>

<h1 align="center">Krewd</h1>

<p align="center">
  <b>Your own crew of AI agents, on your own machine, in your pocket.</b><br>
  Ask from your phone. Claude Code, Codex or any ACP agent does the work on your server,
  with a real terminal and a real browser, and asks you before anything that matters.
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/badge/license-Apache--2.0-blue"></a>
  <img alt="Server: Python 3.12" src="https://img.shields.io/badge/server-Python%203.12%20%C2%B7%20FastAPI-informational">
  <img alt="App: Android" src="https://img.shields.io/badge/app-Android%20%C2%B7%20Jetpack%20Compose-3ddc84">
  <img alt="Agents: ACP" src="https://img.shields.io/badge/agents-Agent%20Client%20Protocol-8a63d2">
</p>

<p align="center">
  <img src="docs/media/hero-strip.png" alt="Krewd on a phone: a routine at work, a live task with the agent's browser, a secure sign-in sheet, and a release shipped by a routine">
</p>

<!-- Demo video: added with the launch. -->

## Why Krewd

Coding agents became general agents: they can read, browse, run code and finish real work. But they
live in a terminal on a desk. Krewd puts them on a machine you own and gives you a phone app to run
them from anywhere.

- **Real agents, not a chatbot.** Each task runs a full coding agent with your server's terminal,
  files, git and its own Brave browser. It can fix a failing build, compare prices across shops,
  fill a long form or research a topic across twenty sites.
- **Agent-agnostic.** Claude Code and Codex work today; any agent that speaks the
  [Agent Client Protocol](https://agentclientprotocol.com) can be added in a few lines of TOML. Switch
  agents in the middle of a chat, even when one's plan has run out: the next one reads the chat and
  goes on.
- **Any model, not just the agent's own.** Run Claude Code or Codex on its own subscription, or on any
  model through a gateway: OpenRouter, a company proxy, or a model on your own hardware behind an
  OpenAI- or Anthropic-compatible server (vLLM, llama.cpp, LM Studio, Ollama). Pick per agent in the
  app; how far an agent gets still depends on how capable the model is.
- **Self-hosted.** Your data, logins and history stay on your hardware, in your own PostgreSQL.
- **You stay in charge.** Agents ask before they submit, send, pay, book or delete. You approve on
  the card, from the lock screen if you like.

## What it does

- **Tasks from your phone.** Type or attach files; watch live steps, a timer and the agent's
  current browser tab on the task card. Steer a running agent, queue the next message, or stop it.
- **A task board with a manager.** Put ideas on a board (Backlog, Assigned, In progress, Paused, Review, Done)
  instead of losing them. One tap has a manager agent plan them, write full prompts for rough sketches (you
  approve those) and put them in order. Krewd starts a card only when it fits in the machine's memory, one heavy
  card at a time, and cleans up what a stopped one left running. A list on the phone, columns on the computer.
- **A live window into the agents' browser.** Watch the exact tab an agent works in, live and
  sized to your screen and your connection, and take over with touch, a trackpad cursor and your keyboard when it needs a hand (a
  CAPTCHA, a choice). Picture-in-picture keeps it on screen inside a chat.
- **Routines that think.** Not reminders: real agent runs on a schedule. Several named triggers per
  routine, bounded retries ("not yet, try again in 5 minutes"), notes the agent keeps for its next
  run, and one chat per routine to review every run. Agents create and manage routines themselves
  with the `krewd` command, and ask before they do.
- **Sign-ins without sharing passwords.** When a site needs a login, the agent asks; you fill it in a
  secure sheet on the phone, where Bitwarden or any Android password manager offers the saved login for that
  very site and Krewd types it into
  the page. The agent never sees it, and nothing is stored or logged.
- **Hardware-key security.** Phones and browsers pair with your passkey: on your security key (USB-C or NFC, PIN and touch) or your phone. Keys and
  sign-ins need your fingerprint. HTTPS everywhere with Krewd's own pinned certificate; one QR code
  connects a new phone.
- **Files both ways.** Attach anything to a task; agents hand files back. Markdown, PDF and HTML open right in
  the app, like artifacts; anything else downloads.
- **On the desktop too.** The same Krewd in Chrome on your computer, served by your own server: the tasks, chats,
  approvals and Needs you cards side by side, with the phone's look and colours. A browser is added with your
  passkey like a phone, and keeps its keys where even the page cannot copy them.
- **Your agents' own commands and skills.** The composer suggests each agent's slash commands and
  skills as you type.
- **Alerts that arrive.** Push through your own free Firebase project (optional): the push carries only an id,
  the phone fetches the rest from your machine. Four levels set by fixed rules, from a quiet card to a
  full-screen alarm for a failed time-bound job (a missed check-in). Agents add "Needs you" cards with a
  countdown, Done, Snooze and Add to calendar.

## A look inside

<table>
  <tr>
    <td align="center" width="25%"><img src="docs/media/screens/home-working.png" alt="Home screen with one routine working"><br><sub>Your crew at a glance: what needs you, what is running, what is next.</sub></td>
    <td align="center" width="25%"><img src="docs/media/screens/approval.png" alt="An approval card on the home screen"><br><sub>Agents ask before they push, pay, send or publish. Answer on the card.</sub></td>
    <td align="center" width="25%"><img src="docs/media/screens/chat-live.png" alt="A chat with the live view of the agent's browser tab"><br><sub>Live plan, every step, and the agent's own browser tab in picture-in-picture.</sub></td>
    <td align="center" width="25%"><img src="docs/media/screens/sign-in.png" alt="The secure sign-in sheet"><br><sub>Sign-ins from your phone and password manager. The agent never sees them.</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/media/screens/browser.png" alt="The Browser tab showing a website fitted to the phone"><br><sub>Drive the agents' browser yourself: cursor with hover, touch, keyboard.</sub></td>
    <td align="center"><img src="docs/media/screens/routine.png" alt="A routine with its instructions, notes and runs"><br><sub>Routines with triggers, versioned instructions and notes each run learns from.</sub></td>
    <td align="center"><img src="docs/media/screens/release.png" alt="A weekly release train routine's result"><br><sub>A weekly routine that turns user feedback into a shipped release.</sub></td>
    <td align="center"><sub>Screens from Krewd's demo server (<code>./master.sh demo</code>), with made-up data. The websites are real.</sub></td>
  </tr>
</table>

## How it works

```mermaid
flowchart LR
  phone["Krewd app<br/>(Android)"] -- "HTTPS, pinned certificate<br/>LAN or any HTTPS proxy" --> server["Krewd server<br/>FastAPI + PostgreSQL"]
  server -- "ACP over stdio" --> claude["Claude Code"]
  server -- "ACP over stdio" --> codex["Codex"]
  server -- "ACP" --> other["any ACP agent"]
  claude & codex & other --> tools["terminal, files, git"]
  claude & codex & other -- "browser-harness (CDP)" --> brave["the agents' Brave"]
  server -- "live screencast and input" --> brave
```

- **Server** (`server/`, Python 3.12, FastAPI, asyncpg): one ACP process per agent, a durable event
  log in PostgreSQL (the phone can drop off at any moment and catch up), approvals, routines, the
  browser bridge and security.
- **App** (`android/`, Kotlin, Jetpack Compose): tasks, chats, routines, the live browser and settings.
- **Web app** (`web/`, React and TypeScript): the desktop client, built into `web/dist` and served by the server at `/`.
- **Agents**: whatever `~/.config/krewd/engines.toml` lists. Instructions come from `AGENTS.md`, skills
  from `~/.agents/skills`, the browser through [browser-harness](https://github.com/browser-use/browser-harness).

## Get started

You need a Linux machine with systemd and a desktop session, PostgreSQL 14+, [uv](https://docs.astral.sh/uv/),
Brave, Xvfb (the agents' Brave gets its own invisible screen, so it never takes over your desktop), and at
least one ACP agent (for Claude Code, the standalone `claude-agent-acp`).

```bash
git clone https://github.com/zainbits/krewd.git && cd krewd
./master.sh setup     # config, Python environment, systemd user units, then a health check
./master.sh token     # QR code to connect the phone
```

Build and install the app with `./master.sh app`, scan the QR code, then set the phone up with your
passkey (security key or phone) in Settings > Security. `./master.sh doctor` checks everything and says how to fix
what it finds. The full guide for people and coding agents is [AGENTS.md](AGENTS.md); the HTTP API
is in [docs/api.md](docs/api.md).

## Status

Krewd is young and moving fast. It runs every day on its author's home server. Expect breaking
changes before 1.0; the one version for server and app is in [`VERSION`](VERSION).

## Contributing and security

Issues and pull requests are welcome. Read [AGENTS.md](AGENTS.md) first: it is the guide for humans
and coding agents alike. Please report vulnerabilities privately, as described in [SECURITY.md](SECURITY.md).

## License

[Apache License 2.0](LICENSE). "Krewd" and the crew faces are the project's name and marks.
