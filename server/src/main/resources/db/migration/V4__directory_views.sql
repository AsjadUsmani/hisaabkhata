create table saved_views (
 business_id uuid not null, membership_id uuid not null, id uuid not null,
 label_key text not null, definition text not null,
 created_at timestamptz not null default now(),
 primary key (business_id,membership_id,id),
 unique(business_id,membership_id,label_key),
 foreign key (business_id,membership_id) references memberships(business_id,id)
);
create table customer_status_history (
 business_id uuid not null, customer_id uuid not null, id uuid not null default gen_random_uuid(),
 membership_id uuid not null, archived boolean not null, reason text not null,
 created_at timestamptz not null default now(),
 primary key (business_id,id),
 foreign key (business_id,membership_id) references memberships(business_id,id),
 foreign key (business_id,customer_id) references customers
);
alter table customer_status_history enable row level security;
alter table customer_status_history force row level security;
create policy isolate on customer_status_history using (business_id=current_business());
alter table saved_views enable row level security;
alter table saved_views force row level security;
create policy isolate on saved_views using (
 business_id=current_business() and exists(
 select 1 from memberships m where m.business_id=current_business() and m.id=membership_id and m.user_id=current_actor() and m.active)
);
grant select,insert on customer_status_history,saved_views to hd_app;
