-- Run once in the Supabase SQL editor (project: my budget) to back up מצב נהיגה's trip log and car data.
-- One row per user: the whole car data as JSON text.

create table if not exists public.car_log (
  user_id uuid primary key default auth.uid() references auth.users(id) on delete cascade,
  data text not null default '{}',
  updated_at bigint not null default 0
);

alter table public.car_log enable row level security;

drop policy if exists "car own log" on public.car_log;
create policy "car own log" on public.car_log for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

-- needed explicitly for new tables (Supabase stopped auto-granting API access on Oct 30 2026)
grant select, insert, update, delete on public.car_log to authenticated, service_role;
