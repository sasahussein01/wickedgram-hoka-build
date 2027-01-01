-- Wickedgram Hoka v8: stars economy, gifts, developer admin, bans.
-- Run ONCE in Supabase Dashboard > SQL Editor (project lqdnnfghdqouuflfaovx).
-- Idempotent: safe to re-run. No service_role key is used by the app;
-- every privileged operation is a SECURITY DEFINER RPC that checks
-- auth.uid() server-side. Admin = Ava's authenticated account only:
--   Supabase uid cf82983a-d4fc-4a0e-b177-e32676eccbb8
--   (= tg://user?id=15053536673956278 via the bridge id derivation)

-- ---------- FIRST: schema-drift guard for pre-existing tables ----------
-- Older deployments already have some of these tables with fewer columns.
-- Add EVERY column used anywhere in this file (including legacy aliases
-- name/emoji/price/tier/animation) before any create/insert/RPC runs.
do $$
declare
  t text; c text; d text;
  cols text[][] := array[
    ['profiles','is_admin','boolean not null default false'],
    ['profiles','is_banned','boolean not null default false'],
    ['profiles','ban_reason','text'],
    ['profiles','username','text'],
    ['profiles','display_name','text'],
    ['profiles','created_at','timestamptz default now()'],
    ['gift_catalog','id','text'],
    ['gift_catalog','name','text'],
    ['gift_catalog','name_ar','text'],
    ['gift_catalog','title_ar','text'],
    ['gift_catalog','emoji','text'],
    ['gift_catalog','emoji_alt','text'],
    ['gift_catalog','price','bigint'],
    ['gift_catalog','price_stars','bigint'],
    ['gift_catalog','tier','text'],
    ['gift_catalog','animation','text'],
    ['gift_catalog','asset_name','text'],
    ['gift_catalog','animated','boolean not null default true'],
    ['gift_catalog','sort','int not null default 0'],
    ['gift_catalog','active','boolean not null default true'],
    ['gifts','id','text'],['gifts','name','text'],['gifts','name_ar','text'],
    ['gifts','title_ar','text'],['gifts','emoji','text'],['gifts','emoji_alt','text'],
    ['gifts','price','bigint'],['gifts','price_stars','bigint'],
    ['gifts','tier','text'],['gifts','animation','text'],
    ['gifts','asset_name','text'],['gifts','sort','int'],['gifts','active','boolean'],
    ['star_ledger','id','uuid default gen_random_uuid()'],
    ['star_ledger','user_id','uuid'],['star_ledger','delta','bigint not null default 0'],
    ['star_ledger','reason','text'],['star_ledger','ref','text'],
    ['star_ledger','created_by','uuid'],
    ['star_ledger','created_at','timestamptz not null default now()'],
    ['user_gifts','id','uuid default gen_random_uuid()'],
    ['user_gifts','sender_id','uuid'],['user_gifts','receiver_id','uuid'],
    ['user_gifts','gift_id','text'],['user_gifts','message','text'],
    ['user_gifts','is_anonymous','boolean not null default false'],
    ['user_gifts','opened_at','timestamptz'],
    ['user_gifts','created_at','timestamptz not null default now()'],
    ['star_reactions','id','uuid default gen_random_uuid()'],
    ['star_reactions','message_ref','text'],
    ['star_reactions','sender_id','uuid'],['star_reactions','receiver_id','uuid'],
    ['star_reactions','amount','bigint not null default 0'],
    ['star_reactions','show_in_top','boolean not null default true'],
    ['star_reactions','created_at','timestamptz not null default now()'],
    ['admin_audit','id','uuid default gen_random_uuid()'],
    ['admin_audit','admin_id','uuid'],['admin_audit','action','text'],
    ['admin_audit','target_id','uuid'],
    ['admin_audit','details','jsonb not null default ''{}''::jsonb'],
    ['admin_audit','created_at','timestamptz not null default now()'],
    ['system_announcements','id','uuid default gen_random_uuid()'],
    ['system_announcements','sender_id','uuid'],
    ['system_announcements','receiver_id','uuid'],
    ['system_announcements','body','text'],
    ['system_announcements','title','text'],
    ['system_announcements','is_anonymous','boolean not null default false'],
    ['system_announcements','created_at','timestamptz not null default now()'],
    ['announcements','sender_id','uuid'],['announcements','receiver_id','uuid'],
    ['announcements','body','text'],['announcements','title','text'],
    ['announcements','is_anonymous','boolean default false'],
    ['announcements','created_at','timestamptz default now()']
  ];
  i int;
begin
  for i in 1 .. array_length(cols, 1) loop
    t := cols[i][1]; c := cols[i][2]; d := cols[i][3];
    if to_regclass('public.' || t) is not null then
      execute format('alter table public.%I add column if not exists %I %s', t, c, d);
    end if;
  end loop;
end $$;

-- ---------- profile flags ----------
alter table public.profiles add column if not exists is_admin boolean not null default false;
alter table public.profiles add column if not exists is_banned boolean not null default false;
alter table public.profiles add column if not exists ban_reason text;
alter table public.profiles add column if not exists username text;
alter table public.profiles add column if not exists display_name text;
alter table public.profiles add column if not exists created_at timestamptz default now();

update public.profiles set is_admin = true
where id = 'cf82983a-d4fc-4a0e-b177-e32676eccbb8';

-- ---------- tables ----------
create table if not exists public.star_ledger (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references public.profiles(id) on delete cascade,
  delta bigint not null,
  reason text not null,
  ref text,
  created_by uuid,
  created_at timestamptz not null default now()
);

create table if not exists public.gift_catalog (
  id text primary key,
  title_ar text not null,
  emoji_alt text not null default '🎁',
  asset_name text not null,
  price_stars bigint not null check (price_stars >= 0),
  animated boolean not null default true,
  sort int not null default 0,
  active boolean not null default true
);

create table if not exists public.user_gifts (
  id uuid primary key default gen_random_uuid(),
  sender_id uuid references public.profiles(id) on delete set null,
  receiver_id uuid not null references public.profiles(id) on delete cascade,
  gift_id text not null references public.gift_catalog(id),
  message text,
  is_anonymous boolean not null default false,
  opened_at timestamptz,
  created_at timestamptz not null default now()
);

create table if not exists public.star_reactions (
  id uuid primary key default gen_random_uuid(),
  message_ref text not null,
  sender_id uuid not null references public.profiles(id) on delete cascade,
  receiver_id uuid references public.profiles(id) on delete set null,
  amount bigint not null check (amount > 0),
  show_in_top boolean not null default true,
  created_at timestamptz not null default now()
);
alter table public.star_reactions
  add column if not exists show_in_top boolean not null default true;

create table if not exists public.admin_audit (
  id uuid primary key default gen_random_uuid(),
  admin_id uuid not null,
  action text not null,
  target_id uuid,
  details jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now()
);

create table if not exists public.system_announcements (
  id uuid primary key default gen_random_uuid(),
  sender_id uuid,
  receiver_id uuid references public.profiles(id) on delete cascade,
  body text not null,
  is_anonymous boolean not null default false,
  created_at timestamptz not null default now()
);


-- ---------- schema-drift migration (older tables may already exist) ----------
-- create table if not exists does not add columns to a pre-existing
-- table, so add every column this file uses, idempotently, BEFORE any
-- insert/index/RPC touches them. Defaults keep existing rows valid.
alter table public.star_ledger add column if not exists user_id uuid;
alter table public.star_ledger add column if not exists delta bigint not null default 0;
alter table public.star_ledger add column if not exists reason text not null default '';
alter table public.star_ledger add column if not exists ref text;
alter table public.star_ledger add column if not exists created_by uuid;
alter table public.star_ledger add column if not exists created_at timestamptz not null default now();

alter table public.gift_catalog add column if not exists title_ar text not null default '';
alter table public.gift_catalog add column if not exists name_ar text not null default '';
alter table public.gift_catalog add column if not exists emoji_alt text not null default '🎁';
alter table public.gift_catalog add column if not exists asset_name text not null default '';
alter table public.gift_catalog add column if not exists price_stars bigint not null default 0;
alter table public.gift_catalog add column if not exists animated boolean not null default true;
alter table public.gift_catalog add column if not exists sort int not null default 0;
alter table public.gift_catalog add column if not exists active boolean not null default true;
-- keep the legacy name_ar column in sync with title_ar either way
update public.gift_catalog set name_ar = title_ar
 where (name_ar is null or name_ar = '') and title_ar is not null and title_ar <> '';
update public.gift_catalog set title_ar = name_ar
 where (title_ar is null or title_ar = '') and name_ar is not null and name_ar <> '';

alter table public.user_gifts add column if not exists sender_id uuid;
alter table public.user_gifts add column if not exists receiver_id uuid;
alter table public.user_gifts add column if not exists gift_id text;
alter table public.user_gifts add column if not exists message text;
alter table public.user_gifts add column if not exists is_anonymous boolean not null default false;
alter table public.user_gifts add column if not exists opened_at timestamptz;
alter table public.user_gifts add column if not exists created_at timestamptz not null default now();

alter table public.star_reactions add column if not exists message_ref text not null default '';
alter table public.star_reactions add column if not exists sender_id uuid;
alter table public.star_reactions add column if not exists receiver_id uuid;
alter table public.star_reactions add column if not exists amount bigint not null default 0;
alter table public.star_reactions add column if not exists show_in_top boolean not null default true;
alter table public.star_reactions add column if not exists created_at timestamptz not null default now();

alter table public.admin_audit add column if not exists admin_id uuid;
alter table public.admin_audit add column if not exists action text not null default '';
alter table public.admin_audit add column if not exists target_id uuid;
alter table public.admin_audit add column if not exists details jsonb not null default '{}'::jsonb;
alter table public.admin_audit add column if not exists created_at timestamptz not null default now();

alter table public.system_announcements add column if not exists sender_id uuid;
alter table public.system_announcements add column if not exists receiver_id uuid;
alter table public.system_announcements add column if not exists body text not null default '';
alter table public.system_announcements add column if not exists is_anonymous boolean not null default false;
alter table public.system_announcements add column if not exists created_at timestamptz not null default now();


-- ---------- legacy drift: id + legacy columns on every table ----------
-- Older deployments may have these tables (or a legacy public.gifts)
-- with a different column set; add everything used anywhere below.
do $$
begin
  if to_regclass('public.gifts') is not null then
    execute 'alter table public.gifts add column if not exists name text';
    execute 'alter table public.gifts add column if not exists name_ar text';
    execute 'alter table public.gifts add column if not exists title_ar text';
    execute 'alter table public.gifts add column if not exists emoji text';
    execute 'alter table public.gifts add column if not exists emoji_alt text';
    execute 'alter table public.gifts add column if not exists price bigint';
    execute 'alter table public.gifts add column if not exists price_stars bigint';
    execute 'alter table public.gifts add column if not exists asset_name text';
    execute 'alter table public.gifts add column if not exists sort int';
    execute 'alter table public.gifts add column if not exists active boolean';
    execute 'alter table public.gifts add column if not exists animated boolean';
    execute 'alter table public.gifts add column if not exists created_at timestamptz default now()';
  end if;
  if to_regclass('public.announcements') is not null then
    execute 'alter table public.announcements add column if not exists sender_id uuid';
    execute 'alter table public.announcements add column if not exists receiver_id uuid';
    execute 'alter table public.announcements add column if not exists body text';
    execute 'alter table public.announcements add column if not exists title text';
    execute 'alter table public.announcements add column if not exists is_anonymous boolean default false';
    execute 'alter table public.announcements add column if not exists created_at timestamptz default now()';
  end if;
  if to_regclass('public.direct_messages') is not null then
    execute 'alter table public.direct_messages add column if not exists sender_id uuid';
    execute 'alter table public.direct_messages add column if not exists receiver_id uuid';
    execute 'alter table public.direct_messages add column if not exists body text';
    execute 'alter table public.direct_messages add column if not exists created_at timestamptz default now()';
  end if;
  if to_regclass('public.group_messages') is not null then
    execute 'alter table public.group_messages add column if not exists sender_id uuid';
    execute 'alter table public.group_messages add column if not exists group_id uuid';
    execute 'alter table public.group_messages add column if not exists body text';
    execute 'alter table public.group_messages add column if not exists created_at timestamptz default now()';
  end if;
end $$;
alter table public.gift_catalog add column if not exists id text;
alter table public.gift_catalog add column if not exists name text;
alter table public.gift_catalog add column if not exists emoji text;
alter table public.gift_catalog add column if not exists price bigint;
alter table public.gift_catalog add column if not exists tier text;
alter table public.gift_catalog add column if not exists animation text;
alter table public.star_ledger add column if not exists id uuid default gen_random_uuid();
alter table public.user_gifts add column if not exists id uuid default gen_random_uuid();
alter table public.star_reactions add column if not exists id uuid default gen_random_uuid();
alter table public.admin_audit add column if not exists id uuid default gen_random_uuid();
alter table public.system_announcements add column if not exists id uuid default gen_random_uuid();
alter table public.system_announcements add column if not exists title text;
create unique index if not exists gift_catalog_id_uidx on public.gift_catalog(id);
update public.gift_catalog set name = title_ar where (name is null or name = '') and title_ar is not null and title_ar <> '';
update public.gift_catalog set emoji = emoji_alt where (emoji is null or emoji = '') and emoji_alt is not null and emoji_alt <> '';
update public.gift_catalog set price = price_stars where price is null and price_stars is not null;

create index if not exists star_ledger_user_idx on public.star_ledger(user_id, created_at desc);
create index if not exists user_gifts_receiver_idx on public.user_gifts(receiver_id, created_at desc);

-- ---------- gift catalog seed (assets bundled in the APK) ----------
insert into public.gift_catalog (id, title_ar, name_ar, name, emoji_alt, emoji, asset_name, price_stars, price, tier, animation, sort) select v.id, v.title_ar, v.name_ar, v.title_ar, v.emoji_alt, v.emoji_alt, v.asset_name, v.price_stars, v.price_stars, 'standard', v.asset_name, v.sort from (values
  ('5170145012310081615', 'قلب الحب', 'قلب الحب', '💝', 'gift_5170145012310081615.tgs', 15, 1),
  ('5170250947678437525', 'صندوق هدايا', 'صندوق هدايا', '🎁', 'gift_5170250947678437525.tgs', 25, 2),
  ('5168103777563050263', 'وردة حمراء', 'وردة حمراء', '🌹', 'gift_5168103777563050263.tgs', 25, 3),
  ('5884084605446784134', 'دب بابا نويل', 'دب بابا نويل', '🧸', 'gift_5884084605446784134.tgs', 50, 4),
  ('5170144170496491616', 'كعكة عيد ميلاد', 'كعكة عيد ميلاد', '🎂', 'gift_5170144170496491616.tgs', 50, 5),
  ('5170314324215857265', 'باقة ورد', 'باقة ورد', '💐', 'gift_5170314324215857265.tgs', 50, 6),
  ('5170564780938756245', 'صاروخ', 'صاروخ', '🚀', 'gift_5170564780938756245.tgs', 50, 7),
  ('6028601630662853006', 'زجاجة شمبين', 'زجاجة شمبين', '🍾', 'gift_6028601630662853006.tgs', 50, 8),
  ('5168043875654172773', 'كأس ذهبي', 'كأس ذهبي', '🏆', 'gift_5168043875654172773.tgs', 100, 9),
  ('5170690322832818290', 'خاتم ألماس', 'خاتم ألماس', '💍', 'gift_5170690322832818290.tgs', 100, 10),
  ('5170521118301225164', 'جوهرة', 'جوهرة', '💎', 'gift_5170521118301225164.tgs', 100, 11),
  ('vicecream-219304', 'Vice Cream #219304', 'Vice Cream #219304', '🍦', 'gift_vicecream-219304.tgs', 75, 12),
  ('plushpepe-1622', 'Plush Pepe #1622', 'Plush Pepe #1622', '🐸', 'gift_plushpepe-1622.tgs', 2000, 13),
  ('plushpepe-858', 'Plush Pepe #858', 'Plush Pepe #858', '🐸', 'gift_plushpepe-858.tgs', 2000, 14),
  ('plushpepe-375', 'Plush Pepe #375', 'Plush Pepe #375', '🐸', 'gift_plushpepe-375.tgs', 2000, 15),
  ('plushpepe-1852', 'Plush Pepe #1852', 'Plush Pepe #1852', '🐸', 'gift_plushpepe-1852.tgs', 2000, 16)
on conflict (id) do update set title_ar = excluded.title_ar, name_ar = excluded.name_ar, emoji_alt = excluded.emoji_alt,
  asset_name = excluded.asset_name, price_stars = excluded.price_stars,
  sort = excluded.sort, active = true;
update public.gift_catalog set active = false where id not in (
  '5170145012310081615','5170250947678437525','5168103777563050263','5884084605446784134',
  '5170144170496491616','5170314324215857265','5170564780938756245','6028601630662853006',
  '5168043875654172773','5170690322832818290','5170521118301225164','vicecream-219304',
  'plushpepe-1622','plushpepe-858','plushpepe-375','plushpepe-1852');

-- ---------- helpers ----------
-- Admin is Ava's authenticated account ONLY (hard-coded uid). The
-- profiles.is_admin flag is display-only and never grants admin, so a
-- patched client editing its own profile row cannot become admin.
create or replace function public.hoka_is_admin()
returns boolean language sql stable security definer set search_path = public as $$
  -- coalesce is critical: auth.uid() is NULL for anon, and
  -- "if not null" does not raise, which would let anon pass admin checks.
  select coalesce(auth.uid() = 'cf82983a-d4fc-4a0e-b177-e32676eccbb8'::uuid, false);
$$;

-- Protect admin/ban flags from direct profile edits by non-admins.
create or replace function public.hoka_protect_profile_flags()
returns trigger language plpgsql security definer set search_path = public as $$
begin
  if auth.uid() is not null and not public.hoka_is_admin() then
    if new.is_admin is distinct from old.is_admin
       or new.is_banned is distinct from old.is_banned
       or new.ban_reason is distinct from old.ban_reason then
      raise exception 'protected profile flags';
    end if;
  end if;
  return new;
end $$;
drop trigger if exists hoka_protect_profile_flags on public.profiles;
create trigger hoka_protect_profile_flags
  before update on public.profiles
  for each row execute function public.hoka_protect_profile_flags();

create or replace function public.hoka_is_banned(uid uuid)
returns boolean language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.profiles p where p.id = uid and p.is_banned);
$$;

create or replace function public.hoka_balance(uid uuid)
returns bigint language sql stable security definer set search_path = public as $$
  select coalesce(sum(delta), 0)::bigint from public.star_ledger where user_id = uid;
$$;

create or replace function public.hoka_audit(action text, target uuid, details jsonb)
returns void language sql security definer set search_path = public as $$
  insert into public.admin_audit(admin_id, action, target_id, details)
  values (auth.uid(), action, target, coalesce(details, '{}'::jsonb));
$$;

-- ---------- client RPCs ----------
create or replace function public.hoka_my_state()
returns jsonb language plpgsql stable security definer set search_path = public as $$
declare me uuid := auth.uid();
begin
  if me is null then raise exception 'not authenticated'; end if;
  return jsonb_build_object(
    'user_id', me,
    'balance', public.hoka_balance(me),
    'is_admin', public.hoka_is_admin(),
    'is_banned', public.hoka_is_banned(me),
    'ban_reason', (select ban_reason from public.profiles where id = me),
    'gifts_received', (select count(*) from public.user_gifts where receiver_id = me)
  );
end $$;

create or replace function public.hoka_send_gift(
  p_receiver uuid, p_gift text, p_message text default null,
  p_anonymous boolean default false)
returns jsonb language plpgsql security definer set search_path = public as $$
declare me uuid := auth.uid(); price bigint; gid uuid;
begin
  if me is null then raise exception 'not authenticated'; end if;
  if public.hoka_is_banned(me) then raise exception 'banned'; end if;
  perform pg_advisory_xact_lock(hashtext(me::text));
  select price_stars into price from public.gift_catalog
   where id = p_gift and active;
  if price is null then raise exception 'gift not found'; end if;
  if public.hoka_balance(me) < price then raise exception 'insufficient stars'; end if;
  insert into public.star_ledger(user_id, delta, reason, ref, created_by)
  values (me, -price, 'gift_send', p_gift, me);
  insert into public.user_gifts(sender_id, receiver_id, gift_id, message, is_anonymous)
  values (me, p_receiver, p_gift, p_message, coalesce(p_anonymous, false))
  returning id into gid;
  return jsonb_build_object('gift_row', gid, 'balance', public.hoka_balance(me));
end $$;

create or replace function public.hoka_send_stars(
  p_receiver uuid, p_amount bigint, p_ref text default null)
returns jsonb language plpgsql security definer set search_path = public as $$
declare me uuid := auth.uid();
begin
  if me is null then raise exception 'not authenticated'; end if;
  if public.hoka_is_banned(me) then raise exception 'banned'; end if;
  perform pg_advisory_xact_lock(hashtext(me::text));
  if p_amount <= 0 then raise exception 'amount must be positive'; end if;
  if public.hoka_balance(me) < p_amount then raise exception 'insufficient stars'; end if;
  insert into public.star_ledger(user_id, delta, reason, ref, created_by) values
    (me, -p_amount, 'stars_send', p_ref, me),
    (p_receiver, p_amount, 'stars_received', p_ref, me);
  return jsonb_build_object('balance', public.hoka_balance(me));
end $$;

-- Stars on a message / channel post (paid reaction), with the original
-- sheet's "show in top supporters" opt-in stored per reaction.
drop function if exists public.hoka_star_reaction(text, uuid, bigint);
create or replace function public.hoka_star_reaction(
  p_message_ref text, p_receiver uuid, p_amount bigint,
  p_show_top boolean default true)
returns jsonb language plpgsql security definer set search_path = public as $$
declare me uuid := auth.uid();
begin
  if me is null then raise exception 'not authenticated'; end if;
  if public.hoka_is_banned(me) then raise exception 'banned'; end if;
  perform pg_advisory_xact_lock(hashtext(me::text));
  if p_amount <= 0 then raise exception 'amount must be positive'; end if;
  if public.hoka_balance(me) < p_amount then raise exception 'insufficient stars'; end if;
  insert into public.star_ledger(user_id, delta, reason, ref, created_by) values
    (me, -p_amount, 'star_reaction_send', p_message_ref, me);
  if p_receiver is not null and p_receiver <> me then
    insert into public.star_ledger(user_id, delta, reason, ref, created_by) values
      (p_receiver, p_amount, 'star_reaction_received', p_message_ref, me);
  end if;
  insert into public.star_reactions(message_ref, sender_id, receiver_id, amount, show_in_top)
  values (p_message_ref, me, p_receiver, p_amount, coalesce(p_show_top, true));
  return jsonb_build_object(
    'balance', public.hoka_balance(me),
    'message_stars', (select coalesce(sum(amount),0) from public.star_reactions
                      where message_ref = p_message_ref));
end $$;

-- Gold star badge total + top supporters for a message/channel post.
create or replace function public.hoka_message_stars(p_message_ref text)
returns jsonb language plpgsql stable security definer set search_path = public as $$
begin
  if auth.uid() is null then raise exception 'not authenticated'; end if;
  return jsonb_build_object(
    'message_stars', (select coalesce(sum(amount),0) from public.star_reactions
                      where message_ref = p_message_ref),
    'my_stars', (select coalesce(sum(amount),0) from public.star_reactions
                 where message_ref = p_message_ref and sender_id = auth.uid()),
    'top_supporters', coalesce((
      select jsonb_agg(jsonb_build_object(
               'user_id', t.sender_id, 'stars', t.stars)
               order by t.stars desc)
      from (select sender_id, sum(amount) as stars
              from public.star_reactions
             where message_ref = p_message_ref and show_in_top
             group by sender_id order by stars desc limit 10) t), '[]'::jsonb));
end $$;

create or replace function public.hoka_open_gift(p_gift_row uuid)
returns jsonb language plpgsql security definer set search_path = public as $$
begin
  update public.user_gifts set opened_at = now()
   where id = p_gift_row and receiver_id = auth.uid() and opened_at is null;
  return jsonb_build_object('ok', true);
end $$;

-- Honest top-up request (no real payment on her server): the request
-- reaches the developer; only the developer charges stars for real.
create or replace function public.hoka_request_stars(p_amount bigint)
returns jsonb language plpgsql security definer set search_path = public as $$
declare me uuid := auth.uid(); mid uuid;
begin
  if me is null then raise exception 'not authenticated'; end if;
  if public.hoka_is_banned(me) then raise exception 'banned'; end if;
  if p_amount <= 0 then raise exception 'amount must be positive'; end if;
  insert into public.system_announcements(sender_id, receiver_id, body, is_anonymous)
  values (me, 'cf82983a-d4fc-4a0e-b177-e32676eccbb8',
          'طلب شحن ' || p_amount || ' نجمة ⭐ من مستخدم ' || me::text, false)
  returning id into mid;
  return jsonb_build_object('ok', true, 'request_id', mid,
                            'balance', public.hoka_balance(me));
end $$;


-- Buy a collectible: buyer pays the catalog price in stars, the owner
-- (Ava, who auto-owns the collectibles on this server) receives them,
-- and the gift lands in the receiver's profile. No TON, no fake payment.
create or replace function public.hoka_buy_collectible(
  p_gift text, p_receiver uuid default null)
returns jsonb language plpgsql security definer set search_path = public as $$
declare me uuid := auth.uid(); price bigint; gid uuid;
        owner uuid := 'cf82983a-d4fc-4a0e-b177-e32676eccbb8'::uuid;
        recv uuid := coalesce(p_receiver, auth.uid());
begin
  if me is null then raise exception 'not authenticated'; end if;
  if public.hoka_is_banned(me) then raise exception 'banned'; end if;
  perform pg_advisory_xact_lock(hashtext(me::text));
  select price_stars into price from public.gift_catalog
   where id = p_gift and active;
  if price is null then raise exception 'gift not found'; end if;
  if public.hoka_balance(me) < price then raise exception 'insufficient stars'; end if;
  insert into public.star_ledger(user_id, delta, reason, ref, created_by)
  values (me, -price, 'collectible_buy', p_gift, me);
  if owner <> me then
    insert into public.star_ledger(user_id, delta, reason, ref, created_by)
    values (owner, price, 'collectible_sale', p_gift, me);
  end if;
  insert into public.user_gifts(sender_id, receiver_id, gift_id, message)
  values (owner, recv, p_gift, 'هدية قابلة للجمع من سيرفر Hoka')
  returning id into gid;
  return jsonb_build_object('gift_row', gid, 'balance', public.hoka_balance(me));
end $$;

-- Transfer an owned gift to another user (free; ownership row moves by
-- creating the receiver row from the sender, original row stays as the
-- sender's history on this server).
create or replace function public.hoka_transfer_gift(
  p_gift text, p_receiver uuid)
returns jsonb language plpgsql security definer set search_path = public as $$
declare me uuid := auth.uid(); gid uuid;
begin
  if me is null then raise exception 'not authenticated'; end if;
  if public.hoka_is_banned(me) then raise exception 'banned'; end if;
  if not exists (select 1 from public.user_gifts
                  where receiver_id = me and gift_id = p_gift)
     and not public.hoka_is_admin() then
    raise exception 'gift not owned';
  end if;
  insert into public.user_gifts(sender_id, receiver_id, gift_id, message)
  values (me, p_receiver, p_gift, 'نقل هدية قابلة للجمع')
  returning id into gid;
  return jsonb_build_object('gift_row', gid, 'balance', public.hoka_balance(me));
end $$;

-- ---------- admin RPCs (server-side admin check on every call) ----------
create or replace function public.hoka_admin_grant_stars(
  p_target uuid, p_amount bigint, p_reason text default 'admin_grant')
returns jsonb language plpgsql security definer set search_path = public as $$
begin
  if not public.hoka_is_admin() then raise exception 'admin only'; end if;
  insert into public.star_ledger(user_id, delta, reason, created_by)
  values (p_target, p_amount, coalesce(p_reason, 'admin_grant'), auth.uid());
  perform public.hoka_audit('grant_stars', p_target,
    jsonb_build_object('amount', p_amount, 'reason', p_reason));
  return jsonb_build_object('target_balance', public.hoka_balance(p_target));
end $$;

create or replace function public.hoka_admin_grant_gift(
  p_target uuid, p_gift text, p_message text default null)
returns jsonb language plpgsql security definer set search_path = public as $$
declare gid uuid;
begin
  if not public.hoka_is_admin() then raise exception 'admin only'; end if;
  insert into public.user_gifts(sender_id, receiver_id, gift_id, message)
  values (auth.uid(), p_target, p_gift, p_message) returning id into gid;
  perform public.hoka_audit('grant_gift', p_target,
    jsonb_build_object('gift', p_gift));
  return jsonb_build_object('gift_row', gid);
end $$;

create or replace function public.hoka_admin_ban(
  p_target uuid, p_banned boolean, p_reason text default null)
returns jsonb language plpgsql security definer set search_path = public as $$
begin
  if not public.hoka_is_admin() then raise exception 'admin only'; end if;
  if p_target = auth.uid() then raise exception 'cannot ban yourself'; end if;
  update public.profiles
     set is_banned = p_banned,
         ban_reason = case when p_banned then p_reason else null end
   where id = p_target;
  perform public.hoka_audit(case when p_banned then 'ban' else 'unban' end,
    p_target, jsonb_build_object('reason', p_reason));
  return jsonb_build_object('ok', true, 'is_banned', p_banned);
end $$;

create or replace function public.hoka_admin_message(
  p_receiver uuid, p_body text, p_anonymous boolean default false)
returns jsonb language plpgsql security definer set search_path = public as $$
declare mid uuid;
begin
  if not public.hoka_is_admin() then raise exception 'admin only'; end if;
  insert into public.system_announcements(sender_id, receiver_id, body, is_anonymous)
  values (auth.uid(), p_receiver, p_body, coalesce(p_anonymous, false))
  returning id into mid;
  perform public.hoka_audit(
    case when p_receiver is null then 'broadcast' else 'admin_message' end,
    p_receiver, jsonb_build_object('anonymous', p_anonymous,
      'preview', left(p_body, 80)));
  return jsonb_build_object('message_id', mid);
end $$;

create or replace function public.hoka_admin_stats()
returns jsonb language plpgsql stable security definer set search_path = public as $$
begin
  if not public.hoka_is_admin() then raise exception 'admin only'; end if;
  return jsonb_build_object(
    'users', (select count(*) from public.profiles),
    'banned', (select count(*) from public.profiles where is_banned),
    'stars_in_circulation', (select coalesce(sum(delta),0) from public.star_ledger),
    'gifts_sent', (select count(*) from public.user_gifts),
    'star_reactions', (select count(*) from public.star_reactions),
    'messages', (select count(*) from public.direct_messages)
  );
end $$;

-- ---------- RLS ----------
alter table public.star_ledger enable row level security;
alter table public.gift_catalog enable row level security;
alter table public.user_gifts enable row level security;
alter table public.star_reactions enable row level security;
alter table public.admin_audit enable row level security;
alter table public.system_announcements enable row level security;

drop policy if exists hoka_ledger_own on public.star_ledger;
create policy hoka_ledger_own on public.star_ledger for select
  using (user_id = auth.uid() or public.hoka_is_admin());

drop policy if exists hoka_catalog_read on public.gift_catalog;
create policy hoka_catalog_read on public.gift_catalog for select
  using (auth.uid() is not null);

drop policy if exists hoka_gifts_mine on public.user_gifts;
create policy hoka_gifts_mine on public.user_gifts for select
  using (receiver_id = auth.uid() or sender_id = auth.uid()
         or public.hoka_is_admin());

drop policy if exists hoka_reactions_read on public.star_reactions;
create policy hoka_reactions_read on public.star_reactions for select
  using (auth.uid() is not null);

drop policy if exists hoka_audit_admin on public.admin_audit;
create policy hoka_audit_admin on public.admin_audit for select
  using (public.hoka_is_admin());

drop policy if exists hoka_announce_mine on public.system_announcements;
create policy hoka_announce_mine on public.system_announcements for select
  using (receiver_id is null or receiver_id = auth.uid()
         or public.hoka_is_admin());

-- Ban enforcement on messaging (restrictive = ANDed with existing policies).
drop policy if exists hoka_not_banned_dm on public.direct_messages;
create policy hoka_not_banned_dm on public.direct_messages
  as restrictive for insert
  with check (not public.hoka_is_banned(auth.uid()));

do $$ begin
  if exists (select 1 from information_schema.tables
             where table_schema = 'public' and table_name = 'group_messages') then
    execute 'drop policy if exists hoka_not_banned_gm on public.group_messages';
    execute 'create policy hoka_not_banned_gm on public.group_messages
             as restrictive for insert
             with check (not public.hoka_is_banned(auth.uid()))';
  end if;
end $$;

-- ---------- Ava welcome stars (once) ----------
insert into public.star_ledger(user_id, delta, reason, ref)
select 'cf82983a-d4fc-4a0e-b177-e32676eccbb8', 100000, 'admin_welcome', 'v8'
where not exists (select 1 from public.star_ledger
                  where user_id = 'cf82983a-d4fc-4a0e-b177-e32676eccbb8'
                    and reason = 'admin_welcome');

-- Helper functions are internal: not callable directly via PostgREST RPC.
revoke execute on function public.hoka_audit(text, uuid, jsonb) from public, anon, authenticated;
revoke execute on function public.hoka_balance(uuid) from public, anon, authenticated;
revoke execute on function public.hoka_protect_profile_flags() from public, anon, authenticated;
revoke execute on function public.hoka_my_state() from public, anon;
revoke execute on function public.hoka_send_gift(uuid, text, text, boolean) from public, anon;
revoke execute on function public.hoka_send_stars(uuid, bigint, text) from public, anon;
revoke execute on function public.hoka_star_reaction(text, uuid, bigint, boolean) from public, anon;
revoke execute on function public.hoka_message_stars(text) from public, anon;
revoke execute on function public.hoka_open_gift(uuid) from public, anon;
revoke execute on function public.hoka_request_stars(bigint) from public, anon;
revoke execute on function public.hoka_buy_collectible(text, uuid) from public, anon;
revoke execute on function public.hoka_transfer_gift(text, uuid) from public, anon;
revoke execute on function public.hoka_admin_grant_stars(uuid, bigint, text) from public, anon;
revoke execute on function public.hoka_admin_grant_gift(uuid, text, text) from public, anon;
revoke execute on function public.hoka_admin_ban(uuid, boolean, text) from public, anon;
revoke execute on function public.hoka_admin_message(uuid, text, boolean) from public, anon;
revoke execute on function public.hoka_admin_stats() from public, anon;
grant select on public.gift_catalog, public.user_gifts, public.star_ledger,
  public.star_reactions, public.system_announcements to authenticated;
grant execute on function public.hoka_is_admin() to authenticated;
grant execute on function public.hoka_is_banned(uuid) to authenticated;
grant execute on function public.hoka_my_state() to authenticated;
grant execute on function public.hoka_send_gift(uuid, text, text, boolean) to authenticated;
grant execute on function public.hoka_send_stars(uuid, bigint, text) to authenticated;
grant execute on function public.hoka_star_reaction(text, uuid, bigint, boolean) to authenticated;
grant execute on function public.hoka_message_stars(text) to authenticated;
grant execute on function public.hoka_open_gift(uuid) to authenticated;
grant execute on function public.hoka_request_stars(bigint) to authenticated;
grant execute on function public.hoka_buy_collectible(text, uuid) to authenticated;
grant execute on function public.hoka_transfer_gift(text, uuid) to authenticated;
grant execute on function public.hoka_admin_grant_stars(uuid, bigint, text) to authenticated;
grant execute on function public.hoka_admin_grant_gift(uuid, text, text) to authenticated;
grant execute on function public.hoka_admin_ban(uuid, boolean, text) to authenticated;
grant execute on function public.hoka_admin_message(uuid, text, boolean) to authenticated;
grant execute on function public.hoka_admin_stats() to authenticated;

-- ---------- Ava collectibles: automatically hers (once each) ----------
insert into public.user_gifts(sender_id, receiver_id, gift_id, message)
select null, 'cf82983a-d4fc-4a0e-b177-e32676eccbb8', g.id, 'هدية قابلة للجمع أصلية على سيرفر Hoka'
from public.gift_catalog g
where g.id in ('vicecream-219304','plushpepe-1622','plushpepe-858','plushpepe-375','plushpepe-1852')
  and not exists (select 1 from public.user_gifts u
                  where u.receiver_id = 'cf82983a-d4fc-4a0e-b177-e32676eccbb8'
                    and u.gift_id = g.id);

select 'hoka v8 stars/gifts/admin ready' as status,
       public.hoka_balance('cf82983a-d4fc-4a0e-b177-e32676eccbb8') as ava_balance;
