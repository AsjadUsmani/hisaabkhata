create table users (
 id uuid primary key, identifier varchar(64) unique not null, contact text not null,
 method varchar(8) not null check (method in ('EMAIL','PHONE')), password_hash text,
 created_at timestamptz not null default now(), version bigint not null default 0
);
create table devices (
 id uuid primary key, user_id uuid references users not null, access_hash text unique not null,
 access_until timestamptz not null, expires_at timestamptz not null, label text not null,
 last_active timestamptz not null default now(), pin_hash text, locked boolean not null default false,
 revoked boolean not null default false
);
create index devices_user on devices(user_id) where not revoked;
create table refresh_tokens (
 digest text primary key, device_id uuid references devices not null,
 used_at timestamptz, created_at timestamptz not null default now()
);
create index refresh_devices on refresh_tokens(device_id);
create table security_events (
 id uuid primary key default gen_random_uuid(), user_id uuid references users, action text not null,
 created_at timestamptz not null default now()
);
create table businesses (
 id uuid primary key, name varchar(100) not null, type varchar(60) not null, profile text not null,
 created_at timestamptz not null default now(), updated_at timestamptz not null default now(), version bigint not null default 0
);
create table memberships (
 id uuid primary key, business_id uuid not null references businesses, user_id uuid not null references users,
 role varchar(10) not null check (role in ('OWNER','MANAGER','STAFF')), active boolean not null default true,
 version bigint not null default 0, created_at timestamptz not null default now(),
 unique(business_id,user_id), unique(business_id,id)
);
create unique index one_owner on memberships(business_id) where active and role='OWNER';
create index my_memberships on memberships(user_id,business_id) where active;
create table audit_logs (
 id uuid primary key default gen_random_uuid(), business_id uuid not null references businesses, actor_id uuid references users not null,
 action text not null, object_id uuid not null, created_at timestamptz not null default now()
);
create index audit_view on audit_logs(business_id,created_at desc,id desc);
create table commands (
 actor uuid not null references users, key uuid not null, business_id uuid not null,
 operation text not null, fingerprint text not null, result text, created_at timestamptz not null default now(),
 primary key(actor,key)
);
create table outbox(
 id uuid primary key default gen_random_uuid(), business_id uuid not null references businesses,
 topic text not null, event_key text not null, object_id uuid not null, attempts integer not null default 0,
 available_at timestamptz not null default now(), lease_until timestamptz, completed_at timestamptz,
 unique(business_id,topic,event_key)
);
create index outbox_ready on outbox(available_at) where completed_at is null;

create function current_business() returns uuid language sql stable as $$
 select nullif(current_setting('hd.business',true),'')::uuid
$$;
create function current_actor() returns uuid language sql stable as $$
 select nullif(current_setting('hd.actor',true),'')::uuid
$$;
alter table businesses enable row level security;
alter table businesses force row level security;
create policy isolate on businesses using (id=current_business()) with check (id=current_business());
alter table memberships enable row level security;
alter table memberships force row level security;
create policy isolate on memberships using (business_id=current_business()) with check (business_id=current_business());
create policy own_memberships on memberships for select using (user_id=current_actor());
alter table commands enable row level security;
alter table commands force row level security;
create policy isolate on commands using (actor=current_actor() and business_id=current_business());
alter table audit_logs enable row level security;
alter table audit_logs force row level security;
create policy isolate on audit_logs using (business_id=current_business());
alter table outbox enable row level security;
alter table outbox force row level security;
create policy isolate on outbox using (business_id=current_business());
revoke create on schema public from public;
grant usage on schema public to hd_app;
grant select,insert,update on users,devices,refresh_tokens,businesses,memberships,commands,outbox to hd_app;
grant select,insert on audit_logs,security_events to hd_app;
