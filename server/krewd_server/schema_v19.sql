-- Version 19: browsers next to phones (the web app). A browser's presence key is a WebAuthn credential (Touch ID or
-- the like) instead of a key in the phone's secure hardware; presence_credential says which one and for which site.
alter table devices add column if not exists kind text not null default 'phone';
alter table devices add column if not exists presence_credential jsonb;
alter table devices drop constraint if exists devices_kind_check;
alter table devices add constraint devices_kind_check check (kind in ('phone', 'browser'));
alter table devices drop constraint if exists devices_browser_credential_check;
alter table devices add constraint devices_browser_credential_check check (kind <> 'browser' or presence_credential is not null);
