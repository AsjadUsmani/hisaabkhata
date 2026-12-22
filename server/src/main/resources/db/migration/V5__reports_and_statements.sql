-- The xid belongs to the top-level posting transaction. MVCC snapshots exclude
-- concurrent, still uncommitted postings even when their timestamps are earlier.
alter table ledger_entries add column posting_xid xid8 not null default pg_current_xact_id();

create table share_links(
 business_id uuid not null, id uuid not null,account_id uuid not null, creator uuid not null,
 token_digest text not null unique, from_date date not null, to_date date not null,
 ceiling bigint not null, allow_pdf boolean not null, allow_dispute boolean not null,
 created_at timestamptz not null default now(), expires_at timestamptz not null,revoked_at timestamptz,
 primary key(business_id,id), unique(business_id,account_id,id),
 foreign key(business_id,account_id) references accounts, foreign key(business_id,creator) references memberships(business_id,id),
 check(from_date<=to_date and expires_at>created_at)
);
create table share_sessions(
 business_id uuid not null, id uuid not null, link_id uuid not null, digest text not null unique,
 created_at timestamptz not null default now(),expires_at timestamptz not null,
 primary key(business_id,id), foreign key(business_id,link_id) references share_links
);
create index session_expiry on share_sessions(business_id,link_id,expires_at);
create table disputes(
 business_id uuid not null,account_id uuid not null,id uuid not null,link_id uuid not null,entry_id uuid not null,
 reason text not null, state text not null default 'OPEN' check (state in ('OPEN','UNDER_REVIEW','RESOLVED','DECLINED')),
 command_id uuid not null, fingerprint text not null,created_at timestamptz not null default now(),
 decision text,reviewer uuid, updated_at timestamptz not null default now(), version bigint not null default 0,
 primary key(business_id,id),unique(business_id,link_id,command_id),unique(business_id,link_id,entry_id),
 foreign key(business_id,account_id,link_id) references share_links(business_id,account_id,id),
 foreign key(business_id,account_id,entry_id) references ledger_entries,
 foreign key(business_id,reviewer) references memberships(business_id,id)
);
create table export_jobs(
 business_id uuid not null,id uuid not null,requester uuid,link_id uuid,account_id uuid,
 command_id uuid not null, permissions text, format text not null check(format in ('PDF','CSV','XLSX')),
 state text not null default 'PENDING' check(state in ('PENDING','READY','FAILED','CANCELLED')),
 payload text, created_at timestamptz not null default now(),expires_at timestamptz not null,
 primary key(business_id,id), unique(business_id,link_id,command_id),
 check((requester is null)<>(link_id is null)),
 foreign key(business_id,requester) references memberships(business_id,id),
 foreign key(business_id,account_id) references accounts,
 foreign key(business_id,account_id,link_id) references share_links(business_id,account_id,id)
);
create table export_sandbox(
 business_id uuid not null,job_id uuid not null,content text not null,
 primary key(business_id,job_id),foreign key(business_id,job_id) references export_jobs
);
-- Only opaque routing IDs cross tenant boundaries. The worker binds the
-- transaction before it can access any job, outbox event or file.
create table export_routes(
 business_id uuid not null,job_id uuid not null, wake_at timestamptz not null default now(),
 primary key(business_id,job_id), foreign key(business_id,job_id) references export_jobs
);
create index due_exports on export_routes(wake_at);
create table shedlock(name varchar(64) primary key,lock_until timestamp not null,locked_at timestamp not null,locked_by varchar(255) not null);
do $$
declare t text;
begin
 foreach t in array array['share_links','share_sessions','disputes','export_jobs','export_sandbox'] loop
 execute format('alter table %I enable row level security',t);
 execute format('alter table %I force row level security',t);
 execute format('create policy isolate on %I using(business_id=current_business()) with check(business_id=current_business())',t);
 end loop;
end $$;
create policy exchange_by_digest on share_links for select using(token_digest=current_setting('hd.capability',true));
create policy session_by_digest on share_sessions for select using(digest=current_setting('hd.capability',true));
grant select,insert,update on share_links,share_sessions,disputes,export_jobs,shedlock to hd_app;
grant select,insert,update,delete on export_routes,export_sandbox to hd_app;
grant delete on share_sessions to hd_app;
