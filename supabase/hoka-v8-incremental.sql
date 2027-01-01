-- Hoka v8 incremental: collectibles + drift + announcements fix.
-- Small file for SQL Editor typing. Idempotent, safe to re-run.
do $$
declare t text; c text; d text; i int;
  cols text[][] := array[
    ['profiles','is_admin','boolean not null default false'],
    ['profiles','is_banned','boolean not null default false'],
    ['profiles','ban_reason','text'],['profiles','username','text'],
    ['profiles','display_name','text'],
    ['gift_catalog','id','text'],['gift_catalog','name','text'],
    ['gift_catalog','name_ar','text'],['gift_catalog','title_ar','text'],
    ['gift_catalog','emoji','text'],['gift_catalog','emoji_alt','text'],
    ['gift_catalog','price','bigint'],['gift_catalog','price_stars','bigint'],
    ['gift_catalog','tier','text'],['gift_catalog','animation','text'],
    ['gift_catalog','asset_name','text'],
    ['gift_catalog','animated','boolean not null default true'],
    ['gift_catalog','sort','int not null default 0'],
    ['gift_catalog','active','boolean not null default true'],
    ['gifts','id','text'],['gifts','name','text'],['gifts','name_ar','text'],
    ['gifts','title_ar','text'],['gifts','emoji','text'],
    ['gifts','emoji_alt','text'],['gifts','price','bigint'],
    ['gifts','price_stars','bigint'],['gifts','tier','text'],
    ['gifts','animation','text'],['gifts','asset_name','text'],
    ['gifts','sort','int'],['gifts','active','boolean'],
    ['star_ledger','id','uuid default gen_random_uuid()'],
    ['star_ledger','user_id','uuid'],
    ['star_ledger','delta','bigint not null default 0'],
    ['star_ledger','reason','text'],['star_ledger','ref','text'],
    ['star_ledger','created_by','uuid'],
    ['star_ledger','created_at','timestamptz not null default now()'],
    ['user_gifts','id','uuid default gen_random_uuid()'],
    ['user_gifts','sender_id','uuid'],['user_gifts','receiver_id','uuid'],
    ['user_gifts','gift_id','text'],['user_gifts','message','text'],
    ['user_gifts','is_anonymous','boolean not null default false'],
    ['user_gifts','opened_at','timestamptz'],
    ['user_gifts','created_at','timestamptz not null default now()'],
    ['system_announcements','id','uuid default gen_random_uuid()'],
    ['system_announcements','sender_id','uuid'],
    ['system_announcements','receiver_id','uuid'],
    ['system_announcements','body','text'],
    ['system_announcements','title','text'],
    ['system_announcements','is_anonymous','boolean not null default false'],
    ['system_announcements','created_at','timestamptz not null default now()']
  ];
begin
  for i in 1 .. array_length(cols, 1) loop
    t := cols[i][1]; c := cols[i][2]; d := cols[i][3];
    if to_regclass('public.' || t) is not null then
      execute format('alter table public.%I add column if not exists %I %s', t, c, d);
    end if;
  end loop;
end $$;
create table if not exists public.gift_catalog (
  id text primary key, title_ar text not null default '',
  name_ar text not null default '', name text, emoji text,
  emoji_alt text not null default 'gift', asset_name text not null default '',
  price_stars bigint not null default 0, price bigint, tier text,
  animation text, animated boolean not null default true,
  sort int not null default 0, active boolean not null default true);
create table if not exists public.star_ledger (
  id uuid primary key default gen_random_uuid(), user_id uuid not null,
  delta bigint not null default 0, reason text not null default '',
  ref text, created_by uuid,
  created_at timestamptz not null default now());
create table if not exists public.user_gifts (
  id uuid primary key default gen_random_uuid(), sender_id uuid,
  receiver_id uuid not null, gift_id text not null, message text,
  is_anonymous boolean not null default false, opened_at timestamptz,
  created_at timestamptz not null default now());
create table if not exists public.system_announcements (
  id uuid primary key default gen_random_uuid(), sender_id uuid,
  receiver_id uuid, body text not null default '', title text,
  is_anonymous boolean not null default false,
  created_at timestamptz not null default now());
create unique index if not exists gift_catalog_id_uidx
  on public.gift_catalog(id);
update public.profiles set is_admin = true
 where id = 'cf82983a-d4fc-4a0e-b177-e32676eccbb8';
insert into public.gift_catalog
  (id, title_ar, name_ar, name, emoji_alt, emoji, asset_name,
   price_stars, price, tier, animation, sort, active)
values
  ('vicecream-219304','Vice Cream #219304','Vice Cream #219304',
   'Vice Cream #219304','icecream','icecream',
   'gift_vicecream-219304.tgs',75,75,'collectible',
   'gift_vicecream-219304.tgs',12,true),
  ('plushpepe-1622','Plush Pepe #1622','Plush Pepe #1622',
   'Plush Pepe #1622','frog','frog','gift_plushpepe-1622.tgs',
   2000,2000,'collectible','gift_plushpepe-1622.tgs',13,true),
  ('plushpepe-858','Plush Pepe #858','Plush Pepe #858',
   'Plush Pepe #858','frog','frog','gift_plushpepe-858.tgs',
   2000,2000,'collectible','gift_plushpepe-858.tgs',14,true),
  ('plushpepe-375','Plush Pepe #375','Plush Pepe #375',
   'Plush Pepe #375','frog','frog','gift_plushpepe-375.tgs',
   2000,2000,'collectible','gift_plushpepe-375.tgs',15,true),
  ('plushpepe-1852','Plush Pepe #1852','Plush Pepe #1852',
   'Plush Pepe #1852','frog','frog','gift_plushpepe-1852.tgs',
   2000,2000,'collectible','gift_plushpepe-1852.tgs',16,true)
on conflict (id) do update set title_ar = excluded.title_ar,
  name_ar = excluded.name_ar, name = excluded.name,
  asset_name = excluded.asset_name, price_stars = excluded.price_stars,
  price = excluded.price, tier = excluded.tier,
  animation = excluded.animation, sort = excluded.sort, active = true;
create or replace function public.hoka_is_admin()
returns boolean language sql stable security definer
set search_path = public as $$
  select coalesce(auth.uid() =
    'cf82983a-d4fc-4a0e-b177-e32676eccbb8'::uuid, false);
$$;
create or replace function public.hoka_balance(uid uuid)
returns bigint language sql stable security definer
set search_path = public as $$
  select coalesce(sum(delta), 0)::bigint
    from public.star_ledger where user_id = uid;
$$;
insert into public.star_ledger(user_id, delta, reason, ref)
select 'cf82983a-d4fc-4a0e-b177-e32676eccbb8', 100000,
       'admin_welcome', 'v8'
where not exists (select 1 from public.star_ledger
  where user_id = 'cf82983a-d4fc-4a0e-b177-e32676eccbb8'
    and reason = 'admin_welcome');
insert into public.user_gifts(sender_id, receiver_id, gift_id, message)
select null, 'cf82983a-d4fc-4a0e-b177-e32676eccbb8', g.id,
       'Original collectible gift on Hoka server'
from public.gift_catalog g
where g.id in ('vicecream-219304','plushpepe-1622','plushpepe-858',
               'plushpepe-375','plushpepe-1852')
  and not exists (select 1 from public.user_gifts u
    where u.receiver_id = 'cf82983a-d4fc-4a0e-b177-e32676eccbb8'
      and u.gift_id = g.id);
alter table public.system_announcements enable row level security;
alter table public.gift_catalog enable row level security;
alter table public.user_gifts enable row level security;
alter table public.star_ledger enable row level security;
drop policy if exists hoka_announce_mine on public.system_announcements;
create policy hoka_announce_mine on public.system_announcements
  for select using (receiver_id is null or receiver_id = auth.uid()
                    or public.hoka_is_admin());
drop policy if exists hoka_catalog_read on public.gift_catalog;
create policy hoka_catalog_read on public.gift_catalog
  for select using (auth.uid() is not null);
drop policy if exists hoka_gifts_mine on public.user_gifts;
create policy hoka_gifts_mine on public.user_gifts
  for select using (receiver_id = auth.uid() or sender_id = auth.uid()
                    or public.hoka_is_admin());
drop policy if exists hoka_ledger_own on public.star_ledger;
create policy hoka_ledger_own on public.star_ledger
  for select using (user_id = auth.uid() or public.hoka_is_admin());
grant select on public.system_announcements, public.gift_catalog,
  public.user_gifts, public.star_ledger to authenticated;
grant execute on function public.hoka_is_admin() to authenticated;
revoke execute on function public.hoka_balance(uuid)
  from public, anon, authenticated;
select 'hoka v8 incremental ready' as status,
  public.hoka_balance('cf82983a-d4fc-4a0e-b177-e32676eccbb8')
    as ava_balance,
  (select count(*) from public.gift_catalog where active) as gifts_count,
  (select count(*) from public.user_gifts
    where receiver_id = 'cf82983a-d4fc-4a0e-b177-e32676eccbb8'
      and gift_id in ('vicecream-219304','plushpepe-1622',
        'plushpepe-858','plushpepe-375','plushpepe-1852'))
    as ava_collectibles;
