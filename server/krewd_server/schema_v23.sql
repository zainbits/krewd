-- Version 23: the files of a chat (chat_files.py): every file in the shared folders that a chat's replies named or its
-- own work wrote, for the apps' Files screen.
create table if not exists session_files (
    session_id uuid not null references sessions(id) on delete cascade,
    path       text not null,                -- the real path, in a shared folder when it was found
    named_at   timestamptz,                  -- last named in a reply
    made_at    timestamptz,                  -- last written by the chat's own work
    primary key (session_id, path),
    check (named_at is not null or made_at is not null)
);
-- Up to when the shared folders were looked through for this chat. Null: never (its whole history is looked through once).
alter table sessions add column if not exists files_at timestamptz;

-- When chats worked, for finding whose work wrote a file.
create index if not exists events_turns on events (created_at) where kind in ('turn_start', 'turn_end');

-- What the replies of older chats handed back.
insert into session_files (session_id, path, named_at)
    select e.session_id, f->>'path', max(e.created_at)
    from events e, jsonb_array_elements(e.payload->'files') f
    where e.kind = 'turn_end' and jsonb_typeof(e.payload->'files') = 'array' and f->>'path' is not null
    group by 1, 2
    on conflict do nothing;
