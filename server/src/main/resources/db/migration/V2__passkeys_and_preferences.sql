alter table devices add column authenticated_at timestamptz not null default now();
create table passkeys (
 credential bytea primary key, user_id uuid not null references users, public_key bytea not null,
 counter bigint not null, created_at timestamptz not null default now()
);
create index user_keys on passkeys(user_id);
grant select,insert,update(counter) on passkeys to hd_app;

alter table memberships add column preferences jsonb, add column preference_version bigint not null default 0,
 add column grants text[] not null default '{}', add column removed boolean not null default false;
