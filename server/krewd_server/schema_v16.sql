-- Version 16: earlier texts of a routine's notes, so a wrong edit can be seen and undone (newest 50 per routine).
create table if not exists routine_notes_history (
    id bigserial primary key,
    routine_id uuid not null references routines(id) on delete cascade,
    notes text not null,
    change text not null check (change in ('set', 'append', 'replace', 'restore')),
    changed_by text not null default 'agent',
    changed_at timestamptz not null default now()
);
create index if not exists routine_notes_history_routine on routine_notes_history (routine_id, id desc);
