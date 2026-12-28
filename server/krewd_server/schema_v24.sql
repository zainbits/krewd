-- Version 24: which chat made a card (`krewd board add`), so the chat shows it and the two cards point at each other.
alter table board_cards add column if not exists from_session uuid references sessions(id) on delete set null;
-- That chat has shown it: under the reply of the turn it was made in.
alter table board_cards add column if not exists from_shown boolean not null default false;
create index if not exists board_cards_from on board_cards (from_session) where from_session is not null;

-- The cards agents added before: the chat whose tool call got the answer "Added to the Backlog: ... (<the card's id>)".
update board_cards c set from_shown = true, from_session = (
    select e.session_id from events e
    where e.kind = 'tool' and e.created_at between c.created_at and c.created_at + interval '1 minute'
      and e.payload::text like '%Added to the Backlog:%' and e.payload::text like '%(' || left(c.id::text, 8) || ')%'
    order by e.seq limit 1)
where c.created_by = 'agent';
