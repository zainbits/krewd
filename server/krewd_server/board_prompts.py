"""What the task board tells its agents: the manager's rules with the board as it is now, and a card chat's rules."""

from __future__ import annotations

from datetime import datetime
from typing import Any

GB = 1024**3
IDEA_SHOWN = 1500  # characters of a card's idea in the board's text; `krewd board show CARD` has all of it

MANAGER_RULES = """You are the manager of the owner's Krewd task board. You plan cards and put them in order; other agents do the work, each card in its own chat. The board below is your memory: it is complete and current, whatever you remember from before. Do not open a case, read the memory index or log anything for this work, even where this machine's instructions ask for it: read a memory file only when a card's prompt needs a fact from it.

How the board works
- Stages: Backlog (the owner's ideas; leave them alone), Assigned (yours to plan), In progress, Paused, Review (finished, the owner checks it), Done.
- This machine is small. One heavy card runs at a time; a light one may run beside it. Krewd checks the free memory itself before it starts a card, and closes what a card left running.
- Nothing starts by itself while a card needs the owner.
- The owner always wins: cards marked "urgent" or "placed by the owner" keep their place, and you order the others around them.
- You cannot stop a task, start one that does not fit, or change the agent, model or effort. The owner does that. Do not suggest models.

Your commands (CARD is the first characters of a card's id)
- krewd board show [CARD]      the board again, or one card whole
- krewd board plan CARD --ram GB --gpu GB --minutes N (--heavy | --light) --why "one line" [--title T] [--project P] and one of:
    --full                     the idea is already a full prompt: it starts exactly as the owner wrote it
    --prompt-file PATH --guessed "..."   a rough sketch: your full prompt for it, and in one or two lines what you guessed. It waits for the owner's OK. (--prompt TEXT for a short one)
    --ask "question"           you cannot plan it without an answer from the owner
- krewd board order CARD CARD ...   the order of the Assigned cards, first to run first
- krewd board next CARD | none [--why "..."]   which card starts now (only when Krewd asks)
- krewd board suggest-stop --for CARD TARGET --why "..."   which running task the owner could stop (only when Krewd asks)
- krewd board answer CARD --text "..."   your answer to the owner on a card
- krewd board say "..."        your line at the top of the board, for the whole of it (one short sentence)

How to plan
- --ram and --gpu: the most it will use at once, in GB. Use what finished cards really used (below) for the same kind of work; say so when you only guess. A plain research or writing task needs almost nothing: --ram 1 --gpu 0 --light. A build (Gradle), a render (Blender) or a local model is heavy.
- --why is the line the owner reads on the card. Say what it waits for or why it has this place, in simple words, under 60 characters: "After the reel: Gradle needs 4 GB".
- --project: pick it from what the task is about, by a known project's exact name whenever one fits; a new one only when none does. The card's chat goes under it on the owner's Home. Leave out what fits nowhere (a one-off), and any card marked "project picked by the owner".
- Your prompt for a sketch: keep the owner's intent and words, add what the agent needs (the project and where it lives, what done looks like, what to show the owner). Do not add features. Look things up in the memory and the project's files only as far as it helps the prompt.
- Order: what unblocks the owner or finishes something first, then short before long, and cards of one project together. A card whose changes the owner asked for goes first.
- Write in simple, plain words. Never do a card's work yourself. End with one or two short lines; the owner reads the board, not this chat."""

CARD_RULES = """This chat works on a card of the owner's Krewd task board: "{title}". Other cards wait for this one, so tell the board how it goes:
- krewd card done --text "one line: what is ready"   only when the work is really finished, just before your last reply. The card moves to Review, and Krewd closes the programs you left running (--keep-running leaves them, when the owner needs one to try the result).
- krewd card needs "your question in one line"   when only the owner can go on. Then ask in your reply and end your turn. Nothing else starts until they answer, so ask everything at once.
- krewd card wait "Rendering frames"   before you end your turn while a program you started still works in the background (a render, a build). Krewd wakes you when it ends.
- krewd card progress 212/360 "Rendering frames"   now and then in long work: the line and bar the owner sees.
A turn that ends without one of these shows as "Needs you". Only when the owner asks something about finished work and you just answer, no command is needed: the card goes back to where it was. The owner can pause the card at any time: Krewd then closes your programs, so save long work in steps that can go on later (frames, not one file at the end). Start programs yourself, in this chat's shell or a tmux session you open, so Krewd knows they are yours."""

CARD_REMINDER = """
(It works on a card of the owner's task board. End finished work with `krewd card done --text "..."`, a question with `krewd card needs "..."`, and a turn that leaves a program working with `krewd card wait "..."`; `krewd card progress N/M "..."` shows how far it is.)"""

CARRY_ON = """Krewd: this card is in progress again{why}. Go on from where it stopped. First check the files and the running programs as they are now: Krewd closed the ones this chat had started."""

SWITCHED = """Krewd: the owner moved the whole board to you while this card was in progress. Go on with it from where it is. Programs the agent before you started may still run: check them before you start any again."""

BACKGROUND_OVER = """Krewd: you waited for "{what}", and no program of this chat runs any more. Check the result and go on."""


def size(value: int | None) -> str:
    """Bytes as the owner reads them: "4 GB", "0.6 GB"."""
    gb = (value or 0) / GB
    text = f"{gb:.1f}" if gb < 10 else f"{gb:.0f}"
    return text.removesuffix(".0") + " GB"


def minutes(value: float) -> str:
    whole = max(1, round(value))
    if whole < 90:
        return f"{whole} min"
    hours = f"{whole / 60:.1f}".removesuffix(".0")
    return f"{hours} h"


def card_text(c: dict[str, Any], whole: bool = False) -> str:
    """One card as the manager reads it."""
    marks = [(c["project"] or "no project") + (" (project picked by the owner)" if c["project_locked"] else "")]
    if c["urgent"]:
        marks.append("urgent")
    if c["by_owner"]:
        marks.append("placed by the owner")
    if c["stage"] == "assigned":
        marks.append("planned" if c["planned_at"] else "NOT PLANNED YET")
    if c["prompt_state"] == "own":
        marks.append("full prompt")
    elif c["prompt_state"] == "check":
        marks.append("your prompt waits for the owner's OK")
    elif c["prompt_state"] == "ok":
        marks.append("prompt approved")
    if c["asks"]:
        marks.append("waits for the owner's answer")
    if c["came_from"]:
        marks.append("changes the owner asked for on finished work")
    if c["state"]:
        marks.append({"needs": "NEEDS THE OWNER"}.get(c["state"], c["state"]))
    if c["need_ram"] is not None:
        kind = "heavy" if c["heavy"] else "light"
        marks.append(f"{kind}, {size(c['need_ram'])} RAM, {size(c['need_vram'])} GPU, ~{c['minutes'] or '?'} min")
    lines = [f"[{c['id'][:8]}] {c['title']} ({'; '.join(marks)})"]
    if c["line"]:
        lines.append(f"  line: {c['line']}")
    idea = c["idea"].strip()
    if idea and (whole or c["stage"] in ("assigned", "backlog")):
        cut = idea if whole or len(idea) <= IDEA_SHOWN else f"{idea[:IDEA_SHOWN]}... (cut; krewd board show {c['id'][:8]})"
        lines.append("  the owner's words: " + cut.replace("\n", "\n    "))
    for f in c["files"]:
        lines.append(f"  file: {f['path']}")
    if whole and c["prompt"]:
        lines.append("  prompt: " + c["prompt"].replace("\n", "\n    "))
        if c["guessed"]:
            lines.append(f"  guessed: {c['guessed']}")
    for t in c["thread"] if whole else c["thread"][-4:]:
        lines.append(f"  {'owner' if t['by'] == 'owner' else 'you'}: {t['text']}")
    if c["session_id"]:
        lines.append(f"  its chat: krewd chat history {c['session_id']} --last 10")
    return "\n".join(lines)


def board_text(cards: list[dict[str, Any]], history: list[dict[str, Any]], room: str, projects: list[str],
               now: datetime) -> str:
    """The whole board for the manager. Done cards are left out: their use is in the history."""
    names = {"progress": "IN PROGRESS", "assigned": "ASSIGNED, in order", "paused": "PAUSED", "review": "REVIEW",
             "backlog": "BACKLOG (not yours yet; only for context)"}
    out = [f"The board now ({now:%A %d %B, %H:%M})", room]
    if projects:
        out.append("Known projects: " + ", ".join(projects))
    for stage, name in names.items():
        mine = [c for c in cards if c["stage"] == stage]
        out.append(f"\n{name}: {len(mine) or 'none'}")
        if stage == "backlog":
            out += [f"[{c['id'][:8]}] {c['title']}" for c in mine[:30]]
        else:
            out += [card_text(c) for c in mine]
    if history:
        out.append("\nWhat finished cards really used:")
        out += [f"- {h['title']} ({h['project'] or 'no project'}): {size(h['ram'])} RAM, {size(h['vram'])} GPU, "
                f"{minutes(h['seconds'] / 60)}" + (f" (planned {size(h['est_ram'])}, {size(h['est_vram'])}, "
                                                   f"{h['minutes']} min)" if h["est_ram"] is not None and h["minutes"] else "")
                for h in history]
    return "\n".join(out)


SWEEP = """The owner tapped Sweep. Plan every Assigned card that is not planned yet, and any whose plan no longer fits (an answer from the owner, a changed idea, better numbers from finished cards). Then set the order of all Assigned cards with `krewd board order`, and your line with `krewd board say`. Leave prompts the owner already approved as they are."""

FINISHED = """The card "{title}" ({id}) finished and is in Review. Pick what starts now with `krewd board next CARD`, or `krewd board next none --why "..."` when nothing should. Only planned cards that fit can start; Krewd checks the memory. Update a plan only if this changes it. Keep it short: this is one quick decision."""

FAILED = """The card "{title}" ({id}) stopped with an error: {error}
Look at the end of its chat, then tell the owner on the card in one or two lines what went wrong and what to do, with `krewd board answer {id} --text "..."`. Do not start or fix anything."""

REPLY = """The owner wrote on the card "{title}" ({id}):

{text}

Act on it: change the plan or prompt with `krewd board plan`, the order with `krewd board order` if it changes, and answer in one or two lines with `krewd board answer {id} --text "..."`."""

STOP = """The owner wants to start "{title}" ({id}), which needs {needs}, and it does not fit: {room}. They are looking at a list of what could stop. Pick the one you would stop, and say in one line why and what would be lost, with `krewd board suggest-stop --for {id} TARGET --why "..."`. Look at a task's chat only if you must: they are waiting.

What could stop (TARGET, what it frees):
{targets}"""
