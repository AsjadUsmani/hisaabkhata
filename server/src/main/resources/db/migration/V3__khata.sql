create extension if not exists pg_trgm;

create table customers (
 business_id uuid not null references businesses, id uuid not null, display_name varchar(120) not null,
 profile text not null, phone_key text not null, fragments text[] not null, tags text[] not null,
 archived boolean not null default false, version bigint not null default 0,
 created_at timestamptz not null default now(), updated_at timestamptz not null default now(),
 primary key (business_id,id)
);
create index customer_phone on customers (business_id,phone_key);
create index customer_words on customers using gin (lower(display_name) gin_trgm_ops);
create index customer_fragments on customers using gin (fragments);

create table accounts (
 business_id uuid not null, id uuid not null, customer_id uuid not null, kind text not null check(kind in ('CUSTOMER','SUPPLIER')),
 credit_limit bigint check(credit_limit>=0), limit_action text not null check(limit_action in ('WARN','BLOCK')),
 term_days integer check(term_days>=0), balance bigint not null default 0, oldest_due date, sequence bigint not null default 0,
 version bigint not null default 0, created_at timestamptz not null default now(), updated_at timestamptz not null default now(),
 primary key(business_id,id), unique(business_id,customer_id,kind),
 foreign key(business_id,customer_id) references customers
);
create index recent_accounts on accounts(business_id,updated_at desc,id);
create index due_accounts on accounts(business_id,oldest_due,id) where balance>0;
create index largest_balances on accounts(business_id,balance desc,id);

create table account_access (
 business_id uuid not null, account_id uuid not null, membership_id uuid not null,
 assigned boolean not null default false, pinned boolean not null default false, favourite boolean not null default false,
 primary key(business_id,membership_id,account_id),
 foreign key(business_id,account_id) references accounts, foreign key(business_id,membership_id) references memberships(business_id,id)
);

create table ledger_entries (
 business_id uuid not null, account_id uuid not null, id uuid not null, posting_id uuid not null,
 sequence bigint not null check(sequence>0), actor_id uuid not null,
 kind text not null check(kind in ('YOU_GAVE','YOU_GOT','BOUGHT_ON_CREDIT','YOU_PAID','OPENING','DISCOUNT','WRITE_OFF','REVERSAL')),
 delta bigint not null check(delta<>0 and delta>=-9223372036854775807),
 entry_date date not null, due_date date, created_at timestamptz not null default clock_timestamp(),
 original_id uuid, details text not null, mode text check(mode in ('CASH','UPI','BANK','CHEQUE','OTHER')),
 primary key(business_id,account_id,id),
 unique(business_id,account_id,sequence), unique(business_id,account_id,original_id),
 foreign key(business_id,account_id) references accounts,
 foreign key(business_id,actor_id) references memberships(business_id,id),
 foreign key(business_id,account_id,original_id) references ledger_entries,
 check((kind='REVERSAL')=(original_id is not null)),
 check(kind in ('REVERSAL','OPENING') or (delta>0)=(kind in ('YOU_GAVE','BOUGHT_ON_CREDIT'))),
 check(due_date is null or (delta>0 and due_date>=entry_date))
);
create index statement_order on ledger_entries (business_id,account_id,entry_date,sequence);
create index daily_entries on ledger_entries (business_id,entry_date,actor_id);
create table payment_allocations (
 business_id uuid not null, account_id uuid not null, id uuid not null default gen_random_uuid(),
 posting_id uuid not null, settlement_id uuid not null, due_id uuid not null,
 amount bigint not null check(amount>0), action text not null check(action in ('APPLY','RELEASE')),
 created_at timestamptz not null default clock_timestamp(),
 primary key(business_id,id),
 foreign key(business_id,account_id,settlement_id) references ledger_entries,
 foreign key(business_id,account_id,due_id) references ledger_entries
);
create index allocation_history on payment_allocations(business_id,account_id,settlement_id,due_id);

do $$
declare t text;
begin
 foreach t in array array['customers','accounts','account_access','ledger_entries','payment_allocations'] loop
   execute format('alter table %I enable row level security',t);
   execute format('alter table %I force row level security',t);
   execute format('create policy isolate on %I using (business_id=current_business()) with check (business_id=current_business())',t);
 end loop;
end $$;
grant select,insert,update on customers,accounts,account_access to hd_app;
grant select,insert on ledger_entries,payment_allocations to hd_app;
