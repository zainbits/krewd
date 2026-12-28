-- Version 25: waits (waits.py). A chat ends its turn and Krewd wakes it when a program ends, a file appears or a time comes.
create table if not exists waits (
    id          uuid primary key,
    session_id  uuid not null references sessions(id) on delete cascade,
    what        text not null check (length(what) between 1 and 300),
    programs    jsonb not null default '[]',    -- [{pid, start, cmd, inside}]: all of them have to end
    boot        text not null,                  -- the boot these pids belong to
    file        text,                           -- or this path appears
    at          timestamptz,                    -- or this time comes
    expect_at   timestamptz,                    -- when the agent thinks it is ready: only shown
    until       timestamptz not null,           -- woken then in any case, so no wait is forgotten
    status      text not null default 'waiting' check (status in ('waiting', 'firing', 'woken', 'done', 'failed', 'cancelled')),
    reason      text,
    message_id  uuid,                           -- the message that wakes the chat; waits due together share it
    tries       int not null default 0,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now()
);
create index if not exists waits_open on waits (status) where status in ('waiting', 'firing', 'woken');
create index if not exists waits_message on waits (message_id) where message_id is not null;
