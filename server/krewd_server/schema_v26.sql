-- Keep the intended delivery alongside the job until the message exists.
alter table routine_runs add column if not exists dispatch jsonb;
alter table reminders add column if not exists dispatch jsonb;
alter table waits add column if not exists recovery jsonb;
alter table waits add column if not exists failure jsonb;
alter table board_cards add column if not exists blocker jsonb;
create unique index if not exists one_chat_retry on waits(session_id)
    where recovery is not null and status in ('waiting','firing','woken','failed');
