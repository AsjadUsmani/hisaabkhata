-- The dispatcher may enumerate opaque routing IDs, never contact details.
create table notice_businesses (business_id uuid primary key references businesses);
insert into notice_businesses select id from businesses;
create function notice_onboarding() returns trigger language plpgsql as $$
begin insert into notice_businesses values(new.id); return new; end $$;
create trigger notice_onboarding after insert on businesses for each row execute function notice_onboarding();
grant select,insert on notice_businesses to hd_app;
create table notice_routes(business_id uuid not null references businesses,job uuid not null,ready timestamptz not null,
 primary key(business_id,job));
create index notice_due on notice_routes(ready);
grant select,insert,update,delete on notice_routes to hd_app;

create table reminder_settings(business_id uuid primary key references businesses,paused boolean not null default true,
 daily integer not null default 1 check(daily between 1 and 3),version bigint not null default 0);
create table consents(business_id uuid not null,id uuid not null,account_id uuid not null,channel text not null,
 granted boolean not null,recipient text not null,language text not null,evidence text not null,actor uuid,
 created_at timestamptz not null default clock_timestamp(),primary key(business_id,id),
 foreign key(business_id,account_id) references accounts,foreign key(business_id,actor) references memberships(business_id,id));
create index consent_history on consents(business_id,account_id,channel,created_at desc,id desc);

create table reminder_rules(business_id uuid not null,id uuid not null,config text not null,
 version bigint not null default 1,updated_at timestamptz not null default now(),primary key(business_id,id));
create table channel_rates(business_id uuid not null references businesses,id uuid not null,channel text not null,
 rate bigint not null check(rate>=0),effective timestamptz not null default now(),primary key(business_id,id));
create index current_rate on channel_rates(business_id,channel,effective desc);
create table notice_channels(business_id uuid not null references businesses,channel text not null,mode text not null,
 version bigint not null,primary key(business_id,channel));
create table message_templates(business_id uuid not null references businesses,id uuid not null,channel text not null,
 language text not null,revision bigint not null,body text not null,status text not null,
 created_at timestamptz not null default now(),primary key(business_id,id),unique(business_id,channel,language,revision));
create table reminder_previews(business_id uuid not null,id uuid not null,actor uuid not null,selection text not null,
 expires_at timestamptz not null,claimed boolean not null default false,primary key(business_id,id),
 foreign key(business_id,actor) references memberships(business_id,id));

create table messages(business_id uuid not null, id uuid not null,account_id uuid not null,occurrence text not null,
 channel text not null, audience text not null, recipient text not null, state text not null,reason text,
 estimated bigint not null default 0, provider_id text, payload text, attempts int not null default 0,
 created_at timestamptz not null default clock_timestamp(),updated_at timestamptz not null default now(),reserved_at timestamptz,
 primary key(business_id,id),unique(business_id,account_id,occurrence),unique(business_id,provider_id),
 foreign key(business_id,account_id) references accounts);
create index recent_messages on messages(business_id,created_at desc,id desc);
create index reminder_cap on messages(business_id,account_id,reserved_at);
create table message_events(business_id uuid not null,id uuid not null default gen_random_uuid(),message_id uuid not null,
 source_id text,state text not null,reason text,created_at timestamptz not null default clock_timestamp(),
 primary key(business_id,id),unique(business_id,source_id),foreign key(business_id,message_id) references messages);
create table notice_preferences(business_id uuid not null,member uuid not null,config text not null,version bigint not null,
 primary key(business_id,member),foreign key(business_id,member) references memberships(business_id,id));
create table push_subscriptions(business_id uuid not null,member uuid not null,hash text not null,endpoint text not null,
 primary key(business_id,member,hash),foreign key(business_id,member) references memberships(business_id,id));
create table notifications(business_id uuid not null,id uuid not null default gen_random_uuid(),kind text not null,
 event_key text not null,detail text not null,seen boolean not null default false,created_at timestamptz not null default clock_timestamp(),
 external text,primary key(business_id,id),unique(business_id,kind,event_key));
create index inbox_recent on notifications(business_id,created_at desc,id desc);
-- Shared provider budget counts contain no tenant or recipient data.
create table notice_budget(bucket text primary key,used integer not null);
grant select,insert,update on notice_budget to hd_app;
do $$
declare t text;
begin
 foreach t in array array['reminder_settings','consents','reminder_rules','channel_rates','notice_channels','message_templates','reminder_previews','messages','message_events','notice_preferences','push_subscriptions','notifications'] loop
 execute format('alter table %I enable row level security',t);
 execute format('alter table %I force row level security',t);
 execute format('create policy isolate on %I using(business_id=current_business()) with check (business_id=current_business())',t);
 end loop;
end $$;
grant select,insert on consents,channel_rates,message_events to hd_app;
grant select,insert,update on reminder_settings,reminder_rules,notice_channels,message_templates,reminder_previews,messages,notice_preferences,notifications to hd_app;
grant select,insert,delete on push_subscriptions to hd_app;

create function queue_notice(b uuid,topic_name text,subject uuid,available timestamptz) returns void language plpgsql as $$
declare task uuid:=gen_random_uuid();
begin
 insert into outbox(id,business_id,topic,event_key,object_id,available_at) values(task,b,topic_name,task::text,subject,available);
 insert into notice_routes values(b,task,available);
end $$;
create function owner_notice(b uuid,k text,event text,summary text) returns void language plpgsql as $$
declare notice uuid;
begin
 if exists(select 1 from notice_preferences p join memberships m on m.business_id=p.business_id and m.id=p.member
           where p.business_id=b and m.active and m.role='OWNER' and (p.config::jsonb->'muted') ? k) then return; end if;
 insert into notifications(business_id,kind,event_key,detail) values(b,k,event,summary)
 on conflict do nothing returning id into notice;
 if notice is not null and exists(select 1 from notice_preferences p where p.business_id=b) then
   perform queue_notice(b,'notice.owner',notice,now());
 end if;
end $$;
create function notice_events() returns trigger language plpgsql as $$
begin
 case TG_TABLE_NAME
 when 'ledger_entries' then
  if new.kind='YOU_GOT' and new.delta<0 and not exists(
    select 1 from ledger_entries prior where prior.business_id=new.business_id and prior.account_id=new.account_id
    and prior.posting_id=new.posting_id and prior.kind='REVERSAL') then
    perform owner_notice(new.business_id,'PAYMENT',new.id::text,'Receipt recorded in the ledger');
  end if;
 when 'payment_events' then
  if new.outcome in ('FAILED','REFUND_FAILED') then perform owner_notice(new.business_id,'PAYMENT_FAILED',new.id::text,'Payment or refund attempt failed'); end if;
 when 'accounts' then
  if new.balance>new.credit_limit and old.balance<=new.credit_limit then perform owner_notice(new.business_id,'LIMIT',new.id::text||'/'||new.sequence,'Customer credit limit crossed'); end if;
 when 'disputes' then perform owner_notice(new.business_id,'DISPUTE',new.id::text,'Customer disputed a statement entry');
 when 'messages' then
   if new.state in ('FAILED','UNKNOWN','BOUNCED') then perform owner_notice(new.business_id,'MESSAGE_FAILED',new.id::text||'/'||new.attempts,'Reminder needs review in the message log'); end if;
 end case;
 return new;
end $$;
create trigger receipt_notice after insert on ledger_entries for each row execute function notice_events();
create trigger payment_notice after insert on payment_events for each row execute function notice_events();
create trigger limit_notice after update of balance on accounts for each row execute function notice_events();
create trigger dispute_notice after insert on disputes for each row execute function notice_events();
create trigger message_notice after update of state on messages for each row execute function notice_events();

create table delivery_routes (digest text primary key,business_id uuid not null references businesses);
grant select,insert on delivery_routes to hd_app;
create function message_progress() returns trigger language plpgsql as $$
begin
 -- Signed provider events are inserted explicitly with their source ID, even when late.
 if TG_OP='INSERT' or (old.state is distinct from new.state and new.state not in ('SENT','DELIVERED','READ','BOUNCED')) then
   insert into message_events(business_id,message_id,state,reason) values(new.business_id,new.id,new.state,new.reason);
 end if;
 return new;
end $$;
create trigger message_progress after insert or update of state on messages for each row execute function message_progress();
