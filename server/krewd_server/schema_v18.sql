-- Version 18: a Needs you card the owner put in their phone's calendar. calendar_at is the event's start (the phone
-- finds the event it opened with the card, or the owner says it was added); null when it is not in a calendar.
alter table needs_items add column if not exists calendar_at timestamptz;
