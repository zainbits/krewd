-- Version 20: reminders. A reminder fires once at its time: Krewd notifies the owner with its text at once (a Needs
-- you card), and unless the agent is turned off it starts an agent in a new chat that makes the reminder useful
-- (memory, attached chats, the owner's instructions) and does what it was asked. Fired ones go after 30 days.
create table if not exists reminders (
    id                uuid primary key,
    text              text not null check (length(text) between 1 and 2000),
    due_at            timestamptz not null,
    timezone          text not null,
    agent             boolean not null default true,      -- run an agent when it fires
    instructions      text not null default '',           -- for that agent; the preamble around it is Krewd's
    chats             jsonb not null default '[]',        -- chats attached to it: [{id, title}]
    engine            text not null,
    source_session_id uuid references sessions(id) on delete set null,   -- the chat it was set from
    created_by        text not null default 'owner' check (created_by in ('owner', 'agent')),
    status            text not null default 'pending' check (status in ('pending', 'fired')),
    fired_at          timestamptz,
    late              boolean not null default false,     -- fired after its time (Krewd was not running)
    agent_status      text check (agent_status in ('queued', 'running', 'done', 'error', 'cancelled', 'expired')),
    session_id        uuid references sessions(id) on delete set null,   -- the agent's chat
    message_id        uuid,
    summary           text,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    check (status = 'pending' or fired_at is not null)
);
create index if not exists reminders_due on reminders (due_at) where status = 'pending';
create index if not exists reminders_fired on reminders (fired_at) where status = 'fired';
create index if not exists reminders_message on reminders (message_id) where message_id is not null;
