-- Version 22: one list of projects for the chats and the task board (projects.py). Until now a project was only the
-- same words on some cards.
create table if not exists projects (
    id         uuid primary key default gen_random_uuid(),
    name       text not null check (name <> ''),
    -- What makes two names the same project: capitals and spaces do not count.
    key        text not null generated always as (lower(regexp_replace(name, '\s+', '', 'g'))) stored,
    created_at timestamptz not null default now(),
    used_at    timestamptz not null default now(),       -- last given to a chat or a card
    deleted_at timestamptz                               -- gone for the owner; kept a day for Undo
);
create unique index if not exists projects_key on projects (key) where deleted_at is null;

alter table sessions add column if not exists project_id uuid references projects(id) on delete set null;
create index if not exists sessions_project on sessions (project_id) where project_id is not null;
alter table board_cards add column if not exists project_id uuid references projects(id) on delete set null;
-- The owner picked the card's project by hand (or picked none): the manager leaves it.
alter table board_cards add column if not exists project_locked boolean not null default false;
alter table board_history add column if not exists project_id uuid references projects(id) on delete set null;

-- The names in use, each once, in the spelling used last.
insert into projects (name, created_at, used_at)
    select distinct on (lower(regexp_replace(name, '\s+', '', 'g')))
           name, min(at) over w, max(at) over w
    from (select project as name, updated_at as at from board_cards union all select project, at from board_history) p
    where name ~ '\S'
    window w as (partition by lower(regexp_replace(name, '\s+', '', 'g')))
    order by lower(regexp_replace(name, '\s+', '', 'g')), at desc;
update board_cards c set project_id = p.id from projects p where p.key = lower(regexp_replace(c.project, '\s+', '', 'g'));
update board_history h set project_id = p.id from projects p where p.key = lower(regexp_replace(h.project, '\s+', '', 'g'));
-- A card's chat has its card's project (a chat has its card's id, so also once the card has left the board).
update sessions s set project_id = h.project_id from board_history h where h.card_id = s.id;
update sessions s set project_id = c.project_id from board_cards c where c.session_id = s.id;
alter table board_cards drop column project;
alter table board_history drop column project;
