"""Normalize agent results once, before history, the board, waits and notifications consume them."""
from __future__ import annotations

import re
from dataclasses import dataclass

QUOTA = re.compile(r"(?:you(?:'|’)ve hit your (?:usage|plan|weekly|session) limit|usage limit (?:has been )?(?:reached|exceeded)|"
                   r"(?:weekly|session|plan) limit reached|quota exceeded|out of (?:credits|usage))", re.I)
LOGIN = re.compile(r"(?:not signed in|please (?:sign|log) in|authentication required|sign-in (?:has )?expired)", re.I)
LIMITS = {"max_tokens": "The agent reached its token limit.",
          "max_turn_requests": "The agent reached its request limit.",
          "refusal": "The agent declined this request."}


@dataclass(frozen=True)
class Outcome:
    stop: str
    kind: str
    detail: str = ""

    @property
    def job_status(self) -> str:
        return "done" if self.stop == "end_turn" else self.stop


def classify(reason: str, error: str | None = None, *, stopped: bool = False) -> Outcome:
    if reason == "end_turn":
        return Outcome(reason, "completed")
    if reason == "cancelled" and stopped:
        return Outcome(reason, "stopped")
    if reason in LIMITS:
        return Outcome("error", reason, LIMITS[reason])
    detail = error or ("The agent cancelled the request." if reason == "cancelled" else "The agent stopped unexpectedly.")
    kind = "quota" if QUOTA.search(detail) else "login" if LOGIN.search(detail) else "failure"
    return Outcome("error", kind, detail)
