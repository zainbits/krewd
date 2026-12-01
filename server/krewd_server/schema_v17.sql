-- Version 17: unread replies. reply_seq is the turn_end event of the chat's newest finished reply; read_seq the
-- newest event the owner has seen in it (the app reports it). The chat is unread while reply_seq > read_seq.
-- Existing chats start read (both 0).
alter table sessions add column if not exists reply_seq bigint not null default 0;
alter table sessions add column if not exists read_seq bigint not null default 0;
