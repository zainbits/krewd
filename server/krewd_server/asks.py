"""Questions to the owner: an agent asks for a normal answer (`krewd ask`), the owner types it in the app.

A phone question (`krewd phone start`, kind "phone") asks to use one of the owner's phones (phone.py): it lists
the phones whose Krewd phone control is on now; the owner answers with the one to use (Allow) or declines. A phone
can always allow itself (its service is off until then, see phone.py).

A location question (`krewd location`, kind "location") is answered with the phone's (or browser's) current
position instead of typed text: the owner taps Share each time, and the answer the agent reads is the
coordinates, accuracy, time and, when the device could name it, the address ([location_text]).

Unlike a secret, the answer is ordinary text: it goes back to the agent as the command's output and stays in the
chat (the `ask` events), so the agent can reuse it. Only a paired phone or browser answers, never the token the
agents use, so an agent cannot answer its own question. Pending questions live in memory; a restart ends the
turn that waits on one anyway.
"""

from __future__ import annotations

import asyncio
import time
import uuid
from dataclasses import dataclass, field
from typing import Any

MAX_SECONDS = 3600
DEFAULT_SECONDS = 1800
TERMINAL = ("answered", "cancelled", "expired")


@dataclass
class Ask:
    id: uuid.UUID
    session_id: uuid.UUID
    question: str
    kind: str = "text"  # "text" (typed answer), "location" (the device's current position) or "phone" (`krewd phone start`)
    placeholder: str = ""
    multiline: bool = False
    seconds: int = DEFAULT_SECONDS
    created: float = field(default_factory=time.time)
    status: str = "pending"
    answer: str | None = None
    answered_at: float | None = None
    location: dict[str, Any] | None = None  # kind "location": what the device shared
    phones: list[dict[str, Any]] | None = None  # kind "phone": the phones that could be used now (see phone.py)
    phone: str | None = None  # kind "phone": the device the owner allowed
    done: asyncio.Event = field(default_factory=asyncio.Event)

    @property
    def expires(self) -> float:
        return self.created + self.seconds

    def json(self) -> dict[str, Any]:
        return {
            "id": str(self.id), "session_id": str(self.session_id), "question": self.question,
            "placeholder": self.placeholder, "multiline": self.multiline, "status": self.status,
            "answer": self.answer, "created_at": self.created, "expires_at": self.expires,
            "answered_at": self.answered_at, "kind": self.kind, "location": self.location,
            **({"phones": self.phones or [], "phone": self.phone} if self.kind == "phone" else {}),
        }


class Asks:
    def __init__(self) -> None:
        self.asks: dict[uuid.UUID, Ask] = {}

    def add(self, ask: Ask) -> Ask:
        self.expire()
        self.asks[ask.id] = ask
        return ask

    def expire(self) -> list[Ask]:
        """Marks overdue questions expired (returned, to tell the clients) and forgets old finished ones."""
        now, expired = time.time(), []
        for ask in list(self.asks.values()):
            if ask.status == "pending" and ask.expires < now:
                ask.status = "expired"
                ask.done.set()
                expired.append(ask)
            if ask.status in TERMINAL and ask.expires + 600 < now:
                del self.asks[ask.id]
        return expired

    def pending(self) -> list[Ask]:
        self.expire()
        return [a for a in self.asks.values() if a.status == "pending"]

    def get(self, ask_id: uuid.UUID) -> Ask | None:
        return self.asks.get(ask_id)


def location_text(loc: dict[str, Any]) -> str:
    """The answer to a location question as the agent reads it: coordinates, accuracy, when, address, a map link."""
    from datetime import datetime

    lat, lon = loc["latitude"], loc["longitude"]
    lines = [f"Latitude {lat:.6f}, longitude {lon:.6f}"
             + (f" (accurate to about {round(loc['accuracy'])} m)" if loc.get("accuracy") is not None else "")]
    if loc.get("time"):
        when = datetime.fromtimestamp(loc["time"]).astimezone()  # this machine's time zone
        lines.append(f"Taken {when.strftime('%Y-%m-%d %H:%M %Z')} by the owner's {loc.get('source') or 'device'}"
                     + (" (shared without asking: the owner's setting)" if loc.get("auto") else ""))
    if loc.get("address"):
        lines.append(f"Address: {loc['address']}")
    lines.append(f"Map: https://www.google.com/maps/search/?api=1&query={lat:.6f},{lon:.6f}")
    return "\n".join(lines)
