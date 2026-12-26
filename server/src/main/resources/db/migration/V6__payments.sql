alter table share_links add column allow_payment boolean not null default false;

-- The scheduler and webhook resolver can only enumerate opaque route identifiers.
create table gateway_routes (
 business_id uuid primary key references businesses, endpoint uuid unique not null
);
create table gateways (
 business_id uuid primary key references businesses, enabled boolean not null, secret text not null,
 version bigint not null default 1,created_at timestamptz not null default now(),updated_at timestamptz not null default now()
);
create table payment_requests(
 business_id uuid not null, id uuid not null, account_id uuid not null, link_id uuid,
 mode text not null check(mode in ('UPI','SANDBOX')),requested bigint not null check(requested>0),
 destination text,created_at timestamptz not null default now(), expires_at timestamptz not null,
 cancelled_at timestamptz, primary key(business_id,id),unique(business_id,id,account_id),
 foreign key(business_id,account_id) references accounts,
 foreign key(business_id,account_id,link_id) references share_links(business_id,account_id,id),
 check(expires_at>created_at), check((mode='UPI')=(destination is not null))
);
create index account_requests on payment_requests(business_id,account_id,created_at desc,id);
create index recent_requests on payment_requests(business_id,created_at desc,id desc);
create table payments (
 business_id uuid not null,id uuid not null,request_id uuid not null,account_id uuid not null,
 mode text not null check(mode in ('UPI','SANDBOX')), amount bigint not null check(amount>0),
 reference_digest text not null, reference_value text not null, entry_id uuid not null, current_entry uuid not null,
 refunded bigint not null default 0 check(refunded between 0 and amount),
 created_at timestamptz not null default now(),updated_at timestamptz not null default now(),
 reversed_at timestamptz,check(reversed_at is null or mode='UPI'),
 primary key(business_id,id),unique(business_id,entry_id),
 foreign key(business_id,request_id,account_id) references payment_requests(business_id,id,account_id),
 foreign key(business_id,account_id,entry_id) references ledger_entries,
 foreign key(business_id,account_id,current_entry) references ledger_entries
);
create unique index active_receipt_reference on payments(business_id,mode,reference_digest) where reversed_at is null;
create index request_payments on payments(business_id,request_id,id);
create index payment_entry on payments(business_id,current_entry);
create table refunds(
 business_id uuid not null,id uuid not null,payment_id uuid not null, amount bigint not null check(amount>0),
 reason text not null,state text not null check(state in ('PENDING','CONFIRMED','FAILED')), posting_id uuid,
 created_at timestamptz not null default now(),updated_at timestamptz not null default now(),
 primary key(business_id,id),foreign key(business_id,payment_id) references payments
);
create index payment_refunds on refunds(business_id,payment_id);
-- Sandbox provider ledger is deliberately separate from incoming webhook deliveries.
create table sandbox_transfers(
 business_id uuid not null,id uuid not null,request_id uuid not null, payload text not null,
 deferred boolean not null,created_at timestamptz not null default now(),primary key(business_id,id),
 foreign key(business_id,request_id) references payment_requests
);
create table payment_events(
 business_id uuid not null,id uuid not null,request_id uuid not null,kind text not null,
 fingerprint text not null, payload text not null,outcome text not null,created_at timestamptz not null default now(),
 primary key(business_id,id),foreign key(business_id,request_id) references payment_requests
);
create index request_events on payment_events(business_id,request_id,created_at desc);
create table reconciliation_runs(
 business_id uuid not null,id uuid not null,requester uuid,state text not null, recovered integer not null default 0,
 flagged integer not null default 0,created_at timestamptz not null default now(),finished_at timestamptz,
 primary key(business_id,id),foreign key(business_id,requester) references memberships(business_id,id)
);
do $$
declare t text;
begin
 foreach t in array array['gateways','payment_requests','payments','refunds','payment_events','sandbox_transfers','reconciliation_runs'] loop
 execute format('alter table %I enable row level security',t);
 execute format('alter table %I force row level security',t);
 execute format('create policy isolate on %I using(business_id=current_business()) with check(business_id=current_business())',t);
 end loop;
end $$;
grant select,insert on gateway_routes,payment_events,sandbox_transfers to hd_app;
grant select,insert,update on gateways,payment_requests,payments,refunds,reconciliation_runs to hd_app;
create table payment_routes(
 business_id uuid not null references businesses, object_id uuid not null, due_at timestamptz not null default now(),
 primary key(business_id,object_id)
);
create index payment_dispatch on payment_routes(due_at);
grant select,insert,update,delete on payment_routes to hd_app;
