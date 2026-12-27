"""The context limit of a Claude agent (Settings > Agents), and the window its chats' context ring shows.

Claude Code compacts a chat a little before `CLAUDE_CODE_AUTO_COMPACT_WINDOW` tokens. Krewd starts it with the owner's
limit in that variable and shows the same number, because the agent's own reports cannot be trusted with it:
claude-agent-acp (0.119) gives the limit during a turn and the model's whole window (1,000,000) at the end of each.
Checked with Claude Code 2.1.355: the variable wins over `autoCompactWindow` in Claude's settings files (also the one
per model, which `/autocompact` saves), but a value in the `env` part of such a file wins over the variable. Claude
takes no limit under 100,000 and none over the model's own window. Codex has no such limit here: its chats show what
it reports."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

from .config import Engine

VARIABLE = "CLAUDE_CODE_AUTO_COMPACT_WINDOW"
DEFAULT, LEAST, MOST = 400_000, 100_000, 1_000_000
PREF = "context_limits"  # app_prefs: {engine id: tokens}


def tokens(value: Any) -> int | None:
    """A limit as Claude reads it: whole tokens, at least LEAST; None for anything else."""
    text = str(value).strip()
    return max(LEAST, int(text)) if text.isascii() and text.isdigit() and int(text) > 0 else None


def has_limit(engine: Engine) -> bool:
    return engine.gateway == "claude"


def default(engine: Engine) -> int:
    """Without a pick in the app: what engines.toml gives the agent, else 400k."""
    return tokens(engine.env.get(VARIABLE, "")) or DEFAULT


def from_settings(user_file: Path | None, workdir: Path) -> tuple[bool, int | None]:
    """Whether a settings file Claude reads for Krewd's chats sets the variable itself (it then wins over Krewd's),
    and to what (None: nothing Claude can use, so it falls back to its own choice)."""
    for path in (workdir / ".claude" / "settings.local.json", workdir / ".claude" / "settings.json", user_file):
        if path is None:
            continue
        try:
            env = json.loads(path.read_text()).get("env")
        except (OSError, ValueError, AttributeError):
            continue
        if isinstance(env, dict) and VARIABLE in env:
            return True, tokens(env[VARIABLE])
    return False, None


def shown(usage: dict[str, Any] | None, limit: int | None) -> dict[str, Any] | None:
    """The usage the apps get: the window is the limit, or the model's own when that is smaller."""
    size = (usage or {}).get("size")
    if limit is None or not isinstance(size, (int, float)) or size <= limit:
        return usage
    return {**usage, "size": limit}  # type: ignore[dict-item]


def codex_env(env: dict[str, str], limit: int) -> dict[str, str]:
    """The environment of a Codex process that compacts at `limit`: Codex has no limit per chat, only one for the whole
    process (codex-acp 2.16 reads CODEX_CONFIG at start), so the board's manager runs in a process of its own."""
    try:
        config = json.loads(env.get("CODEX_CONFIG") or "{}")
    except ValueError:
        config = {}
    return {"CODEX_CONFIG": json.dumps({**(config if isinstance(config, dict) else {}),
                                        "model_auto_compact_token_limit": limit})}
