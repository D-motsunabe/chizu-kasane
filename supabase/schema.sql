-- 図を重ねる：クラウドに載せるピンと写真
-- Supabase の SQL Editor にそのまま貼って一回だけ流す。
-- 見える範囲は Row Level Security（行ごとの決まり）で守る。
--   private：自分だけ / shared：共有の合言葉（リンク）を受け取って入った人 / public：誰でも

create table if not exists public.pins (
  id          uuid primary key default gen_random_uuid(),
  owner       uuid not null default auth.uid() references auth.users(id) on delete cascade,
  title       text,
  note        text,
  tags        text[] not null default '{}',
  lat         double precision not null,
  lon         double precision not null,
  acc         real,            -- 誤差 1σ（m）
  elev        real,            -- 地図の標高（m）
  dir         real,            -- 撮った向き（度）
  taken_at    timestamptz,
  created_at  timestamptz not null default now(),
  photo_path  text,            -- ストレージの photos/<owner>/<id>.jpg
  visibility  text not null default 'private' check (visibility in ('private','shared','public')),
  share_code  uuid not null default gen_random_uuid()
);

create table if not exists public.pin_access (
  pin_id   uuid not null references public.pins(id) on delete cascade,
  user_id  uuid not null references auth.users(id) on delete cascade,
  primary key (pin_id, user_id)
);

create table if not exists public.likes (
  pin_id     uuid not null references public.pins(id) on delete cascade,
  user_id    uuid not null default auth.uid() references auth.users(id) on delete cascade,
  created_at timestamptz not null default now(),
  primary key (pin_id, user_id)
);

alter table public.pins       enable row level security;
alter table public.pin_access enable row level security;
alter table public.likes      enable row level security;

-- ピン：見える条件
create policy "pins_select" on public.pins for select to anon, authenticated using (
  visibility = 'public'
  or owner = auth.uid()
  or (visibility = 'shared' and exists (select 1 from public.pin_access a where a.pin_id = id and a.user_id = auth.uid()))
);
create policy "pins_insert" on public.pins for insert to authenticated with check (owner = auth.uid());
create policy "pins_update" on public.pins for update to authenticated using (owner = auth.uid()) with check (owner = auth.uid());
create policy "pins_delete" on public.pins for delete to authenticated using (owner = auth.uid());

-- 共有：合言葉（share_code）を知っている人が、自分を入れる。持ち主は誰が入ったかを見て外せる
create policy "access_select" on public.pin_access for select to authenticated using (
  user_id = auth.uid() or exists (select 1 from public.pins p where p.id = pin_id and p.owner = auth.uid())
);
create policy "access_delete" on public.pin_access for delete to authenticated using (
  user_id = auth.uid() or exists (select 1 from public.pins p where p.id = pin_id and p.owner = auth.uid())
);
create or replace function public.claim_share(code uuid) returns uuid
language plpgsql security definer set search_path = public as $$
declare pid uuid;
begin
  if auth.uid() is null then raise exception 'ログインが要る'; end if;
  select id into pid from public.pins where share_code = code and visibility = 'shared';
  if pid is null then raise exception '合言葉が違うか、共有をやめたピン'; end if;
  insert into public.pin_access(pin_id, user_id) values (pid, auth.uid()) on conflict do nothing;
  return pid;
end $$;
revoke all on function public.claim_share(uuid) from public, anon;
grant execute on function public.claim_share(uuid) to authenticated;

-- いいね：見えるピンにだけ押せる（下の exists はピンの見える条件をそのまま通る）
create policy "likes_select" on public.likes for select to anon, authenticated using (
  exists (select 1 from public.pins p where p.id = pin_id)
);
create policy "likes_insert" on public.likes for insert to authenticated with check (
  user_id = auth.uid() and exists (select 1 from public.pins p where p.id = pin_id)
);
create policy "likes_delete" on public.likes for delete to authenticated using (user_id = auth.uid());

create or replace view public.pin_like_counts with (security_invoker = true) as
  select pin_id, count(*)::int as likes from public.likes group by pin_id;

create index if not exists pins_visibility_idx on public.pins (visibility);
create index if not exists pins_owner_idx on public.pins (owner);

-- 写真の置き場（外からは直接見えない。見えるピンの写真だけ、期限つきの URL で出す）
insert into storage.buckets (id, name, public) values ('photos', 'photos', false) on conflict (id) do nothing;
create policy "photos_insert" on storage.objects for insert to authenticated with check (
  bucket_id = 'photos' and (storage.foldername(name))[1] = auth.uid()::text
);
create policy "photos_select" on storage.objects for select to anon, authenticated using (
  bucket_id = 'photos' and (
    (storage.foldername(name))[1] = auth.uid()::text
    or exists (select 1 from public.pins p where p.photo_path = name)
  )
);
create policy "photos_delete" on storage.objects for delete to authenticated using (
  bucket_id = 'photos' and (storage.foldername(name))[1] = auth.uid()::text
);
