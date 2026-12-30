-- OTA Business: settled records leave the cloud only after every active device has them.
--
-- Run after 20261230172136_advice_cheque_details.sql (or 20261228193126_tune_sync_autovacuum.sql when
-- that is not applied yet; this file does not touch ota_apply_record_edit). Safe to run more than once.
--
-- 1. Pull watermarks. Each phone and laptop (one row per installation and data set) reports, after a
--    completed sync round, the server time up to which it has read every order, bill, link, advice,
--    line and tombstone (ota_report_pull). A purge keeps any group with a change newer than the oldest
--    watermark of a device seen in the last 60 days, so a phone that was offline for a week still
--    downloads a payment before its group leaves the cloud. A device silent for more than 60 days no
--    longer holds anything; its next report answers expired = true so it can tell the user to import
--    history from the laptop. Device rows are tiny (about 100 bytes) and are dropped after 400 days.
-- 2. The 7-day grace starts when the desktop first archives the exact version, not at the row's last
--    edit: a laptop that was away for a month no longer archives and purges a group in the same run.
--    Archiving the same version again keeps its first archive time.
-- 3. The purge takes the same table locks as ota_apply_record_edit, so a payment saved while it runs
--    either lands before (and keeps its group) or waits until the purge is done.
-- 4. ota_mark_archived_ids returns the ids it marked, so the desktop keeps an archive receipt only
--    for rows the cloud really marked. ota_mark_archived (count) stays for older desktops.
-- Buyers, suppliers, scan profiles and counters are unchanged. A purge still writes no tombstones.

begin;

-- ---------------------------------------------------------------- device watermarks
create table if not exists public.ota_sync_devices (
  device_id      uuid primary key,
  user_id        uuid,
  pulled_through timestamptz not null,
  seen_at        timestamptz not null default clock_timestamp()
);
create table if not exists public.test_ota_sync_devices (like public.ota_sync_devices including all);

do $$
declare
  t text;
begin
  foreach t in array array['ota_sync_devices', 'test_ota_sync_devices'] loop
    execute format('alter table public.%I enable row level security', t);
    -- Written and read only by the functions below.
    execute format('revoke all on public.%I from public, anon, authenticated', t);
  end loop;
end;
$$;

create or replace function public.ota_report_pull(p_device uuid, p_through timestamptz)
returns jsonb
language plpgsql
volatile
security definer
set search_path = ''
as $$
declare
  v_test  boolean := public.ota_is_test();
  tbl     text := case when v_test then 'test_ota_sync_devices' else 'ota_sync_devices' end;
  now_at  timestamptz := clock_timestamp();
  prev    timestamptz;
begin
  if not public.ota_is_staff() then
    raise exception 'Only signed-in staff can sync' using errcode = '42501';
  end if;
  if p_device is null or p_through is null then
    raise exception 'Device and watermark are required' using errcode = '22023';
  end if;
  execute format('select seen_at from public.%I where device_id = $1', tbl) into prev using p_device;
  execute format(
    'insert into public.%I as d (device_id, user_id, pulled_through, seen_at) values ($1, $2, $3, $4)
     on conflict (device_id) do update set user_id = excluded.user_id, pulled_through = excluded.pulled_through,
       seen_at = excluded.seen_at', tbl)
    using p_device, auth.uid(), least(p_through, now_at), now_at;
  execute format('delete from public.%I where seen_at < $1 - interval ''400 days''', tbl) using now_at;
  return jsonb_build_object('expired', prev is not null and prev < now_at - interval '60 days');
end;
$$;
revoke all on function public.ota_report_pull(uuid, timestamptz) from public, anon;
grant execute on function public.ota_report_pull(uuid, timestamptz) to authenticated;

-- ---------------------------------------------------------------- archive: first time per version
-- A version is archived once: archived_at >= updated_at means this exact version already has its
-- first archive time, which is kept. An edit after archiving leaves archived_at older than
-- updated_at (ota_sync_before_write), so the next archive stamps the new version afresh.
create or replace function public.ota_mark_archived_ids(p_table text, p_rows jsonb)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_test boolean := public.ota_is_test();
  marked jsonb;
begin
  if not (v_test or public.ota_is_admin()) then
    raise exception 'Only an admin can archive orders' using errcode = '42501';
  end if;
  if p_table not in ('orders', 'bills', 'order_bills', 'payment_advices', 'advice_lines') then
    raise exception 'Unknown table %', p_table using errcode = '22023';
  end if;
  perform set_config('ota.archiving', 'on', true);
  execute format(
    'with done as (
       update public.%I t
          set archived_at = case when t.archived_at is not null and t.archived_at >= t.updated_at
                                 then t.archived_at else clock_timestamp() end
         from jsonb_to_recordset($1) r(id uuid, updated_at timestamptz)
        where t.id = r.id and t.updated_at = r.updated_at
        returning t.id)
     select coalesce(jsonb_agg(id), ''[]''::jsonb) from done',
    case when v_test then 'test_' || p_table else p_table end
  ) into marked using coalesce(p_rows, '[]'::jsonb);
  perform set_config('ota.archiving', 'off', true);
  return marked;
end;
$$;
revoke all on function public.ota_mark_archived_ids(text, jsonb) from public, anon;
grant execute on function public.ota_mark_archived_ids(text, jsonb) to authenticated;

create or replace function public.ota_mark_archived(p_table text, p_rows jsonb)
returns integer
language plpgsql
security definer
set search_path = ''
as $$
begin
  return jsonb_array_length(public.ota_mark_archived_ids(p_table, p_rows));
end;
$$;
revoke all on function public.ota_mark_archived(text, jsonb) from public, anon;
grant execute on function public.ota_mark_archived(text, jsonb) to authenticated;

-- ---------------------------------------------------------------- purge
create or replace function public.ota_purge_archived_orders()
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_test    boolean := public.ota_is_test();
  p         text := case when v_test then 'test_' else '' end;
  keep_days integer;
  cutoff    date;
  hold      timestamptz;
  stale     text;
  n         bigint;
  added     bigint;
  gone      jsonb := '{}'::jsonb;
begin
  if not (v_test or public.ota_is_admin()) then
    raise exception 'Only an admin can purge orders' using errcode = '42501';
  end if;
  -- Same tables and mode as ota_apply_record_edit: no write lands between deciding and deleting.
  execute format('lock table public.%1$sorders, public.%1$sbills, public.%1$spayment_advices,
                  public.%1$sorder_bills, public.%1$sadvice_lines, public.%1$sota_deletions
                  in share row exclusive mode', p);

  select retention_days into keep_days from public.app_settings where id;
  keep_days := coalesce(keep_days, 7);
  cutoff := (now() at time zone 'Asia/Kolkata')::date - keep_days;
  execute format('select min(pulled_through) from public.%I
                   where seen_at >= now() - interval ''60 days''', p || 'ota_sync_devices') into hold;
  hold := coalesce(hold, 'infinity'::timestamptz);

  -- A row may go only when this exact version was first archived before the cutoff and every
  -- active device has pulled past its last change.
  stale := '(%1$s.archived_at is not null and %1$s.updated_at <= %1$s.archived_at
              and (%1$s.archived_at at time zone ''Asia/Kolkata'')::date < $1
              and %1$s.updated_at < $2)';

  create temp table ota_keep_orders (id uuid primary key) on commit drop;
  create temp table ota_keep_bills (id uuid primary key) on commit drop;
  create temp table ota_keep_advices (id uuid primary key) on commit drop;

  execute format(
    'insert into pg_temp.ota_keep_bills
     select b.id from public.%1$sbills b
      where not ' || format(stale, 'b') || '
         or b.amount is null
         or b.amount - coalesce((select sum(l.paid + coalesce(l.cd_amount, 0) + coalesce(l.goods_return, 0)
                                            + coalesce(l.rate_diff, 0) + coalesce(l.claim, 0))
                                   from public.%1$sadvice_lines l join public.%1$spayment_advices a on a.id = l.advice_id
                                  where l.bill_id = b.id), 0) >= 0.005
         or exists (select 1 from public.%1$sorder_bills x where x.bill_id = b.id and not ' || format(stale, 'x') || ')
         or exists (select 1 from public.%1$sadvice_lines x where x.bill_id = b.id and not ' || format(stale, 'x') || ')',
    p) using cutoff, hold;
  execute format(
    'insert into pg_temp.ota_keep_orders
     select o.id from public.%1$sorders o
      where not ' || format(stale, 'o') || '
         or not exists (select 1 from public.%1$sorder_bills x where x.order_id = o.id)
         or exists (select 1 from public.%1$sorder_bills x where x.order_id = o.id and not ' || format(stale, 'x') || ')',
    p) using cutoff, hold;
  execute format(
    'insert into pg_temp.ota_keep_advices
     select a.id from public.%1$spayment_advices a
      where not ' || format(stale, 'a') || '
         or exists (select 1 from public.%1$sadvice_lines x where x.advice_id = a.id and not ' || format(stale, 'x') || ')',
    p) using cutoff, hold;

  loop
    added := 0;
    execute format('insert into pg_temp.ota_keep_orders select distinct x.order_id from public.%1$sorder_bills x
                     join pg_temp.ota_keep_bills k on k.id = x.bill_id on conflict do nothing', p);
    get diagnostics n = row_count; added := added + n;
    execute format('insert into pg_temp.ota_keep_advices select distinct x.advice_id from public.%1$sadvice_lines x
                     join pg_temp.ota_keep_bills k on k.id = x.bill_id on conflict do nothing', p);
    get diagnostics n = row_count; added := added + n;
    execute format('insert into pg_temp.ota_keep_bills select distinct x.bill_id from public.%1$sorder_bills x
                     join pg_temp.ota_keep_orders k on k.id = x.order_id on conflict do nothing', p);
    get diagnostics n = row_count; added := added + n;
    execute format('insert into pg_temp.ota_keep_bills select distinct x.bill_id from public.%1$sadvice_lines x
                     join pg_temp.ota_keep_advices k on k.id = x.advice_id on conflict do nothing', p);
    get diagnostics n = row_count; added := added + n;
    exit when added = 0;
  end loop;

  execute format('delete from public.%1$sorders t where not exists (select 1 from pg_temp.ota_keep_orders k where k.id = t.id)
                   and ' || format(stale, 't'), p) using cutoff, hold;
  get diagnostics n = row_count; gone := gone || jsonb_build_object('orders', n);
  execute format('delete from public.%1$sorder_bills t
                   where not exists (select 1 from pg_temp.ota_keep_orders k where k.id = t.order_id)
                     and not exists (select 1 from pg_temp.ota_keep_bills k where k.id = t.bill_id)
                     and ' || format(stale, 't'), p) using cutoff, hold;
  get diagnostics n = row_count; gone := gone || jsonb_build_object('order_bills', n);
  execute format('delete from public.%1$spayment_advices t where not exists (select 1 from pg_temp.ota_keep_advices k where k.id = t.id)
                   and ' || format(stale, 't'), p) using cutoff, hold;
  get diagnostics n = row_count; gone := gone || jsonb_build_object('payment_advices', n);
  execute format('delete from public.%1$sadvice_lines t
                   where not exists (select 1 from pg_temp.ota_keep_advices k where k.id = t.advice_id)
                     and not exists (select 1 from pg_temp.ota_keep_bills k where k.id = t.bill_id)
                     and ' || format(stale, 't'), p) using cutoff, hold;
  get diagnostics n = row_count; gone := gone || jsonb_build_object('advice_lines', n);
  execute format('delete from public.%1$sbills t where not exists (select 1 from pg_temp.ota_keep_bills k where k.id = t.id)
                   and ' || format(stale, 't'), p) using cutoff, hold;
  get diagnostics n = row_count; gone := gone || jsonb_build_object('bills', n);

  drop table if exists pg_temp.ota_keep_orders, pg_temp.ota_keep_bills, pg_temp.ota_keep_advices;
  return gone || jsonb_build_object('cutoff', cutoff, 'retention_days', keep_days, 'rule', 'open_items',
                                    'held_by_devices', hold <> 'infinity'::timestamptz);
end;
$$;
revoke all on function public.ota_purge_archived_orders() from public, anon;
grant execute on function public.ota_purge_archived_orders() to authenticated;

commit;

notify pgrst, 'reload schema';
