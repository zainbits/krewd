-- Version 21: the task board. Cards the owner adds, a manager agent that plans them when it is asked to (its chat is
-- an ordinary chat), and what finished cards really used, for better estimates.
create table if not exists board (
    id            int primary key default 1 check (id = 1),
    engine        text,                                  -- the one agent for the manager and every card
    picks         jsonb not null default '{}',           -- each agent's last settings: {engine: {config, mode, auto_approve}}
    context_limit int not null default 400000 check (context_limit between 100000 and 1000000),  -- the manager's own
    wakes         boolean not null default true,         -- the manager wakes when a card finishes or fails
    session_id    uuid references sessions(id) on delete set null,   -- the manager's chat
    swept_at      timestamptz,
    summary       text not null default '',              -- the manager's line on the board
    updated_at    timestamptz not null default now()
);
insert into board (id) values (1) on conflict do nothing;

create table if not exists board_cards (
    id           uuid primary key,                       -- also the id of its chat, once it has one
    client_id    text unique,
    title        text not null,
    title_locked boolean not null default false,         -- the owner named it: the manager leaves it
    idea         text not null default '',               -- the owner's words
    files        jsonb not null default '[]',
    prompt       text,                                   -- the manager's prompt, or the owner's edit of it
    prompt_state text not null default 'none' check (prompt_state in ('none', 'own', 'check', 'ok')),
    guessed      text not null default '',               -- what the manager guessed in its prompt
    project      text,
    stage        text not null default 'backlog'
                 check (stage in ('backlog', 'assigned', 'progress', 'paused', 'review', 'done')),
    state        text check (state in ('starting', 'running', 'background', 'needs', 'stopping')),   -- while in progress
    line         text not null default '',               -- the one line the card shows
    position     double precision not null default 0,    -- its place in its stage, smallest first
    by_owner     boolean not null default false,         -- the owner placed it: the manager's order goes around it
    urgent       boolean not null default false,
    need_ram     bigint check (need_ram >= 0),           -- the manager's estimates, in bytes
    need_vram    bigint check (need_vram >= 0),
    minutes      int check (minutes between 1 and 10000),
    heavy        boolean,
    planned_at   timestamptz,
    thread       jsonb not null default '[]',            -- the owner and the manager about this card: [{by, text, at}]
    asks         boolean not null default false,         -- the manager waits for the owner's answer in that thread
    progress     int check (progress between 0 and 100),
    said_done    boolean not null default false,         -- its agent reported it finished, in the running turn
    came_from    text,                                   -- the stage it left for changes that wait in line
    keep_running boolean not null default false,         -- ... and asked to leave its programs running
    session_id   uuid references sessions(id) on delete set null,
    peak_ram     bigint not null default 0,
    peak_vram    bigint not null default 0,
    seconds      int not null default 0,                 -- time in progress before `running_at`
    running_at   timestamptz,                            -- in progress since
    created_by   text not null default 'owner' check (created_by in ('owner', 'agent')),
    stage_at     timestamptz not null default now(),
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    check ((stage = 'progress') = (state is not null))
);
create index if not exists board_cards_stage on board_cards (stage, position);
create index if not exists board_cards_session on board_cards (session_id) where session_id is not null;

-- What finished cards really used (newest 200 kept): the manager's estimates start from it.
create table if not exists board_history (
    id      bigserial primary key,
    card_id uuid unique,
    title   text not null,
    project text,
    ram     bigint not null,
    vram    bigint not null,
    seconds int not null,
    est_ram bigint,
    est_vram bigint,
    minutes int,
    at      timestamptz not null default now()
);
