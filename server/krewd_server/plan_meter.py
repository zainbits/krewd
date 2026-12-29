"""The two account-wide windows for chat. Settings keeps the full, unmodified report."""
from __future__ import annotations

import re
from datetime import UTC, datetime, timedelta, timezone
from typing import Any

# Only an explicit quota line. Claude also prints percentages for local activity and
# model-specific weekly limits, neither of which measures the shared subscription.
_LIMIT = re.compile(
    r"^(5[- ]hour limit|weekly\s*[·-]\s*all models)\s*[—–:-]\s*(\d{1,3})%(?: used)?"
    r"(?:\s*·\s*resets\s+(.+))?$", re.I,
)


def _reset(text: str, checked: datetime, minutes: int) -> str | None:
    # e.g. Dec 10, 4:29 PM GMT+5:30. Never assume the phone's zone, or invent a reset.
    match = re.fullmatch(r"([A-Za-z]{3} \d{1,2}, \d{1,2}:\d\d [AP]M) (?:GMT|UTC)(?:([+-])(\d{1,2})(?::(\d\d))?)?", text)
    if not match:
        return None
    stamp, sign, hours, mins = match.groups()
    try:
        offset = timedelta(hours=int(hours or 0), minutes=int(mins or 0))
        zone = timezone(-offset if sign == "-" else offset)
        year = checked.astimezone(zone).year
        for y in (year, year + 1):
            reset = datetime.strptime(f"{stamp} {y}", "%b %d, %I:%M %p %Y").replace(tzinfo=zone)
            if checked < reset <= checked + timedelta(minutes=minutes + 1):
                return reset.astimezone(UTC).isoformat()
    except ValueError:
        return None
    return None


def claude_windows(report: str, checked: datetime) -> list[dict[str, Any]]:
    windows = []
    for line in report.splitlines():
        match = _LIMIT.fullmatch(line.replace("**", "").strip())
        if not match or int(match[2]) > 100:
            continue
        minutes = 300 if match[1].startswith("5") else 10080
        windows.append({"minutes": minutes, "used_percent": int(match[2]),
                        "resets_at": _reset(match[3] or "", checked, minutes)})
    return windows


def meter_windows(windows: list[dict[str, Any]], now: datetime) -> list[dict[str, Any]]:
    """First is the centre and top arc. Prefer five hours, then the shortest duration."""
    valid = {}
    for w in windows:
        if w["minutes"] <= 0 or not 0 <= w["used_percent"] <= 100:
            continue
        if w.get("resets_at") and datetime.fromisoformat(w["resets_at"]) <= now:
            continue
        valid[w["minutes"]] = w
    ordered = sorted(valid, key=lambda n: (n != 300, n))
    if len(ordered) > 2 and 10080 in valid and ordered[0] != 10080:
        ordered[1] = 10080
    return [valid[n] for n in ordered[:2]]
