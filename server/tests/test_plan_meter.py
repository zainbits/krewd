from datetime import UTC, datetime
from krewd_server.plan_meter import claude_windows, meter_windows

NOW = datetime(2026, 12, 29, 5, 10, tzinfo=UTC)


def test_only_account_wide_limits_and_local_resets_across_new_year():
    windows = claude_windows("""### Limits
**Weekly · Fable** — **2%** · Resets Jan 3, 4:29 PM GMT+5:30
**Weekly · all models** — **92%** · Resets Jan 3, 4:29 PM GMT+5:30
**5-hour limit** — **46%** · Resets Dec 29, 12:00 PM GMT+5:30
- **67%** Start fresh when you switch tasks""", NOW)
    assert meter_windows(windows, NOW) == [
        {"minutes": 300, "used_percent": 46, "resets_at": "2026-12-29T06:30:00+00:00"},
        {"minutes": 10080, "used_percent": 92, "resets_at": "2027-01-03T10:59:00+00:00"},
    ]
    assert not claude_windows("**5-hour limit** — **123%**\n- **37%** Review sessions", NOW)


def test_missing_or_expired_windows():
    daily = {"minutes": 1440, "used_percent": 0, "resets_at": None}
    week = {"minutes": 10080, "used_percent": 100, "resets_at": None}
    old = {"minutes": 300, "used_percent": 90, "resets_at": NOW.isoformat()}
    assert meter_windows([week, old, daily], NOW) == [daily, week]
    assert meter_windows([week, old], NOW) == [week]
    assert meter_windows([dict(old, resets_at=None), week, daily], NOW)[0]["minutes"] == 300
