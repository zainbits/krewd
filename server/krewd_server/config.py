"""Settings from the environment and ~/.config/krewd/: database URL, token, engines, profiles."""

from __future__ import annotations

import os
import re
import secrets
import tomllib
from dataclasses import dataclass, field
from pathlib import Path

CONFIG_DIR = Path(os.environ.get("KREWD_CONFIG_DIR", Path.home() / ".config" / "krewd"))
ENV_FILE = CONFIG_DIR / "krewd.env"

# 24 lowercase base32 characters (120 bits), grouped by 4 so it can be typed on a phone.
TOKEN_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"


# How an engine is pointed at a gateway: "codex" (OpenAI Responses API, Codex settings) or "claude"
# (Anthropic Messages API, Claude Code settings). Engines without one only run on their own login.
GATEWAYS = ("codex", "claude")
PROFILE_ID = re.compile(r"^[a-z0-9][a-z0-9_-]{0,30}$")


@dataclass(frozen=True)
class Profile:
    """A gateway (OpenRouter, a company proxy...) an agent can use instead of its own subscription login.

    It names the gateway and where its key is, nothing more: the models come from the gateway itself.
    """

    id: str
    name: str
    key: str  # the environment variable that holds the gateway key
    key_file: Path  # where that variable is set (KEY=value lines); the process environment is the fallback
    openai: str | None = None  # Responses API base URL, for engines with gateway = "codex"
    anthropic: str | None = None  # Messages API base URL, for engines with gateway = "claude"

    def url_for(self, gateway: str | None) -> str | None:
        return {"codex": self.openai, "claude": self.anthropic}.get(gateway or "")

    def read_key(self) -> str | None:
        if self.key_file.is_file():
            for line in self.key_file.read_text().splitlines():
                line = line.strip()
                if line.startswith("export "):
                    line = line[len("export "):].lstrip()
                name, sep, value = line.partition("=")
                if sep and name.strip() == self.key:
                    return value.strip().strip("'\"") or None
        return os.environ.get(self.key) or None


@dataclass(frozen=True)
class Engine:
    id: str
    name: str
    command: list[str]
    env: dict[str, str] = field(default_factory=dict)
    gateway: str | None = None  # see GATEWAYS
    usage_command: str | None = None  # the slash command that reports plan usage (plan_usage.py); None: found by itself


@dataclass(frozen=True)
class VoiceSettings:
    """Voice input (see voice.py). Without a transcription URL, voice input is off and the app says why."""

    stt_url: str = ""  # the Model Warehouse API base, e.g. http://127.0.0.1:8780/v1 (WebSocket {stt_url}/realtime)
    live_model: str = ""  # its live speech-to-text model with speaker labels, e.g. nemotron-live
    reference_file: Path = CONFIG_DIR / "voice-reference.wav"  # the owner's 15 s voice reference (My voice), mode 600
    old_voiceprint_file: Path = CONFIG_DIR / "voiceprint.json"  # 0.33's WeSpeaker voiceprint, deleted on setup


@dataclass(frozen=True)
class Settings:
    database_url: str
    host: str
    port: int
    workdir: Path
    token_file: Path
    state_dir: Path
    engines: dict[str, Engine]
    default_engine: str
    profiles: dict[str, Profile] = field(default_factory=dict)
    profiles_file: Path | None = None  # where the app's profile changes are saved; None: not managed from the app
    # Agent -> the profile it runs on; an agent not listed runs on its own sign-in account.
    agent_profiles: dict[str, str] = field(default_factory=dict)
    cdp_port: int = 9222
    # The main Brave's profile folder (KREWD_BROWSER_PROFILE); people's browsers get folders beside it (browsers.py).
    browser_profile: Path = Path.home() / ".local" / "share" / "krewd" / "agent-brave"
    browser_idle_minutes: float = 30  # KREWD_BROWSER_IDLE_MINUTES: a person's idle Brave is stopped after this; 0 never
    # KREWD_BROWSER_LOCATION ("LAT,LON[,ACCURACY_M]"): the agents' Brave location until one is applied in the app.
    browser_location: str = ""
    data_dir: Path = Path.home() / ".krewd"
    max_upload_mb: int = 1024
    # The owner's services (KREWD_SERVICES_FILE, YAML; resources.py): the board never closes them with a task.
    services_file: Path | None = None
    tool_image_dirs: tuple[Path, ...] = ()  # extra roots for successful image reads only
    share_dirs: tuple[Path, ...] = ()  # folders the agents hand files back from; empty means workdir/outputs
    # HTTPS on every non-loopback address with Krewd's own certificate ("auto"), or plain HTTP everywhere ("off").
    tls: str = "auto"
    tls_cert: Path = CONFIG_DIR / "tls.crt"
    tls_key: Path = CONFIG_DIR / "tls.key"
    mdns: bool = True  # announce the HTTPS address on the local network, so the app finds it by itself
    # Other addresses the app should know (a Tailscale or public HTTPS name), for the connect link.
    urls: tuple[str, ...] = ()
    # Phone passkeys as owner keys: the relying party id (a public domain whose /.well-known/assetlinks.json names
    # the app) and the SHA-256 of the app's signing certificate(s). No rp id: passkeys are off.
    passkey_rp_id: str | None = None
    passkey_certs: tuple[str, ...] = ()
    # The web app (web/, built to web/dist and served at /): the HTTPS origins it is opened at, such as
    # https://krewd.home.example.com (each a name under passkey_rp_id). Their passkeys and browsers are accepted;
    # none: browsers cannot pair.
    web_origins: tuple[str, ...] = ()
    web_dir: Path = Path(__file__).resolve().parents[2] / "web" / "dist"
    # Where the agents keep their session transcripts (storage report and cleanup). None: their defaults.
    claude_dir: Path | None = None
    codex_dir: Path | None = None
    # The owner's own Claude Code settings, kept on the Claude agent's profile (KREWD_CLAUDE_SETTINGS, "off": left
    # alone). None here (tests): never touched.
    claude_settings: Path | None = None
    voice: "VoiceSettings" = field(default_factory=lambda: VoiceSettings())

    @property
    def shared(self) -> list[Path]:
        return list(self.share_dirs) or [self.workdir / "outputs"]


def load_env_file(path: Path = ENV_FILE) -> None:
    """Load KEY=VALUE lines into os.environ without overriding values already set."""
    if not path.is_file():
        return
    for line in path.read_text().splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        os.environ.setdefault(key.strip(), value.strip())


# These hold a password, and everything Krewd starts (agents, their commands, sign-in tools) inherits its environment.
DATABASE_VARS = ("KREWD_DATABASE_URL", "KREWD_TEST_DATABASE_URL")


def forget_database_urls() -> None:
    """Drop the database URLs from os.environ, so no child process gets them (one `env` would print the password)."""
    for name in DATABASE_VARS:
        os.environ.pop(name, None)


def _default_engines() -> dict[str, Engine]:
    return {
        "claude": Engine(id="claude", name="Claude Code", command=["claude-agent-acp"]),
    }


USAGE_COMMAND = re.compile(r"^/?[A-Za-z0-9][A-Za-z0-9_:.-]{0,63}$")


def load_engines(path: Path) -> tuple[dict[str, Engine], str]:
    if not path.is_file():
        engines = _default_engines()
        return engines, "claude"
    data = tomllib.loads(path.read_text())
    engines: dict[str, Engine] = {}
    default = data.get("default")
    for engine_id, spec in data.get("engines", {}).items():
        command = spec["command"]
        if isinstance(command, str):
            command = [command]
        gateway = spec.get("gateway")
        if gateway is not None and gateway not in GATEWAYS:
            raise ValueError(f"{path}: engine {engine_id} has gateway {gateway!r}; use one of {', '.join(GATEWAYS)}")
        usage_command = spec.get("usage_command")
        if usage_command is not None and (not isinstance(usage_command, str) or not USAGE_COMMAND.match(usage_command)):
            raise ValueError(f"{path}: engine {engine_id} has usage_command {usage_command!r}; name one slash command, such as \"/usage\"")
        engines[engine_id] = Engine(
            id=engine_id,
            name=spec.get("name", engine_id),
            command=[os.path.expanduser(part) for part in command],
            env={k: str(v) for k, v in spec.get("env", {}).items()},
            gateway=gateway,
            usage_command=usage_command,
        )
    if not engines:
        raise ValueError(f"{path} defines no engines")
    if default not in engines:
        default = next(iter(engines))
    return engines, default


def load_profiles(path: Path) -> dict[str, Profile]:
    """Profiles from profiles.toml. None at all is fine: every agent then runs on its own login."""
    if not path.is_file():
        return {}
    data = tomllib.loads(path.read_text())
    profiles: dict[str, Profile] = {}
    for profile_id, spec in data.get("profiles", {}).items():
        if not PROFILE_ID.match(profile_id):
            raise ValueError(f"{path}: profile id {profile_id!r} must be lowercase letters, digits, - or _")
        if not spec.get("key"):
            raise ValueError(f"{path}: profile {profile_id} needs key (the variable that holds its key)")
        if not (spec.get("openai") or spec.get("anthropic")):
            raise ValueError(f"{path}: profile {profile_id} needs an openai or anthropic URL")
        profiles[profile_id] = Profile(
            id=profile_id,
            name=spec.get("name", profile_id),
            key=spec["key"],
            key_file=Path(os.path.expanduser(spec.get("key_file", str(path.parent / "keys.env")))),
            openai=(spec.get("openai") or "").rstrip("/") or None,
            anthropic=(spec.get("anthropic") or "").rstrip("/") or None,
        )
    return profiles


def load_agent_profiles(path: Path) -> dict[str, str]:
    """The `[agents]` table of profiles.toml: agent id -> the profile it runs on."""
    if not path.is_file():
        return {}
    return {k: str(v) for k, v in tomllib.loads(path.read_text()).get("agents", {}).items() if v}


def load_settings() -> Settings:
    load_env_file()
    database_url = os.environ.get("KREWD_DATABASE_URL")
    forget_database_urls()
    if not database_url:
        raise SystemExit(f"KREWD_DATABASE_URL is not set (put it in {ENV_FILE})")
    engines, default_engine = load_engines(Path(os.environ.get("KREWD_ENGINES_FILE", CONFIG_DIR / "engines.toml")))
    profiles_file = Path(os.environ.get("KREWD_PROFILES_FILE", CONFIG_DIR / "profiles.toml"))
    profiles = load_profiles(profiles_file)
    return Settings(
        database_url=database_url,
        host=os.environ.get("KREWD_HOST", "127.0.0.1,lan"),
        port=int(os.environ.get("KREWD_PORT", "8800")),
        workdir=Path(os.path.expanduser(os.environ.get("KREWD_WORKDIR", "~"))),
        token_file=Path(os.environ.get("KREWD_TOKEN_FILE", CONFIG_DIR / "token")),
        state_dir=Path(os.environ.get("KREWD_STATE_DIR", Path.home() / ".local" / "state" / "krewd")),
        engines=engines,
        default_engine=default_engine,
        profiles=profiles,
        profiles_file=profiles_file,
        agent_profiles=load_agent_profiles(profiles_file),
        cdp_port=int(os.environ.get("KREWD_CDP_PORT", "9222")),
        browser_profile=Path(os.path.expanduser(os.environ.get("KREWD_BROWSER_PROFILE", "~/.local/share/krewd/agent-brave"))),
        browser_idle_minutes=float(os.environ.get("KREWD_BROWSER_IDLE_MINUTES", "30") or 30),
        browser_location=os.environ.get("KREWD_BROWSER_LOCATION", "").strip(),
        data_dir=Path(os.path.expanduser(os.environ.get("KREWD_DATA_DIR", "~/.krewd"))),
        max_upload_mb=int(os.environ.get("KREWD_MAX_UPLOAD_MB", "1024")),
        services_file=Path(os.path.expanduser(os.environ["KREWD_SERVICES_FILE"])) if os.environ.get("KREWD_SERVICES_FILE") else None,
        tool_image_dirs=tuple(
            Path(d.strip()).expanduser() for d in os.environ.get("KREWD_TOOL_IMAGE_DIRS", "").split(os.pathsep)
            if d.strip() and Path(d.strip()).expanduser().is_absolute()
        ),
        share_dirs=tuple(
            Path(os.path.expanduser(d)) for d in os.environ.get("KREWD_SHARE_DIRS", "").split(os.pathsep) if d.strip()
        ),
        tls=_choice("KREWD_TLS", "auto", ("auto", "off")),
        tls_cert=Path(os.path.expanduser(os.environ.get("KREWD_TLS_CERT", str(CONFIG_DIR / "tls.crt")))),
        tls_key=Path(os.path.expanduser(os.environ.get("KREWD_TLS_KEY", str(CONFIG_DIR / "tls.key")))),
        mdns=os.environ.get("KREWD_MDNS", "1").strip().lower() not in ("0", "off", "no", "false"),
        urls=tuple(u.strip().rstrip("/") for u in os.environ.get("KREWD_URLS", "").split(",") if u.strip()),
        passkey_rp_id=os.environ.get("KREWD_PASSKEY_RP_ID", "").strip().lower() or None,
        passkey_certs=tuple(c.strip().replace(":", "").lower() for c in os.environ.get("KREWD_PASSKEY_CERTS", "").split(",")
                            if c.strip()),
        web_origins=web_origins(os.environ.get("KREWD_WEB_ORIGINS", "")),
        **({"web_dir": Path(os.path.expanduser(os.environ["KREWD_WEB_DIR"]))} if os.environ.get("KREWD_WEB_DIR") else {}),
        voice=load_voice_settings(Path(os.path.expanduser(os.environ.get("KREWD_DATA_DIR", "~/.krewd")))),
        claude_settings=claude_settings_path(),
    )


def web_origins(text: str) -> tuple[str, ...]:
    """KREWD_WEB_ORIGINS: comma-separated https://host[:port] origins, lowercased, without a path."""
    out = []
    for item in text.split(","):
        item = item.strip().lower().rstrip("/")
        if not item:
            continue
        # http only for localhost, which browsers treat as secure (development and tests).
        if not re.fullmatch(r"https://[a-z0-9.-]+(:[0-9]{1,5})?|http://localhost(:[0-9]{1,5})?", item):
            raise ValueError(f"KREWD_WEB_ORIGINS: {item!r} is not an https://host origin")
        out.append(item)
    return tuple(out)


def claude_settings_path() -> Path | None:
    """~/.claude/settings.json, which Krewd keeps on the Claude agent's profile; KREWD_CLAUDE_SETTINGS=off: none."""
    value = os.environ.get("KREWD_CLAUDE_SETTINGS", "").strip()
    if value.lower() in ("0", "off", "no", "false"):
        return None
    return Path(os.path.expanduser(value or "~/.claude/settings.json"))


def load_voice_settings(data_dir: Path) -> VoiceSettings:
    return VoiceSettings(
        stt_url=os.environ.get("KREWD_VOICE_STT_URL", "").strip().rstrip("/"),
        live_model=os.environ.get("KREWD_VOICE_LIVE_MODEL", "").strip(),
    )


def _choice(name: str, default: str, allowed: tuple[str, ...]) -> str:
    value = os.environ.get(name, default).strip().lower() or default
    if value not in allowed:
        raise SystemExit(f"{name}={value!r}: use one of {', '.join(allowed)}")
    return value


def new_token() -> str:
    raw = "".join(secrets.choice(TOKEN_ALPHABET) for _ in range(24))
    return "-".join(raw[i : i + 4] for i in range(0, 24, 4))


def read_or_create_token(path: Path) -> str:
    if path.is_file():
        return path.read_text().strip()
    path.parent.mkdir(parents=True, exist_ok=True)
    token = new_token()
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(token + "\n")
    return token
