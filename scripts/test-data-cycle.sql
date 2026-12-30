-- Run only against the disposable local schema, with psql -X -v ON_ERROR_STOP=1.
-- Covers supabase/migrations/20261230173144_data_cycle_safety.sql. Everything is rolled back.
begin;

create temp table fx (k text primary key, v uuid) on commit drop;
insert into fx values
  ('bill', '20000000-0000-0000-0000-000000000001'), ('advice', '20000000-0000-0000-0000-000000000002'),
  ('line', '20000000-0000-0000-0000-000000000003'), ('phone', '20000000-0000-0000-0000-0000000000aa'),
  ('gone', '20000000-0000-0000-0000-000000000009'), ('tbill', '20000000-0000-0000-0000-000000000011');
grant select on fx to authenticated;

create or replace function pg_temp.as_user(email text) returns void language sql as $$
  select set_config('role', 'authenticated', true),
         set_config('request.jwt.claims', json_build_object('sub', md5(email)::uuid, 'email', email)::text, true);
$$;
create or replace function pg_temp.as_owner() returns void language sql as $$
  select set_config('role', 'postgres', true);
$$;
-- Moves the settled group's last change and its archive back in time, skipping the write triggers.
create or replace function pg_temp.age_group(edited interval, archived interval) returns void language plpgsql as $$
begin
  set local session_replication_role = replica;
  update public.bills set updated_at = now() - edited, archived_at = now() - archived;
  update public.payment_advices set updated_at = now() - edited, archived_at = now() - archived;
  update public.advice_lines set updated_at = now() - edited, archived_at = now() - archived;
  set local session_replication_role = origin;
end;
$$;
create or replace function pg_temp.archive_all() returns jsonb language plpgsql as $$
declare
  t text;
  rows jsonb;
  out jsonb := '[]';
begin
  foreach t in array array['bills', 'payment_advices', 'advice_lines'] loop
    execute format('select coalesce(jsonb_agg(jsonb_build_object(''id'', id, ''updated_at'', updated_at)), ''[]'') from public.%I', t) into rows;
    out := out || public.ota_mark_archived_ids(t, rows);
  end loop;
  return out;
end;
$$;
grant execute on function pg_temp.archive_all() to authenticated;

-- A ₹100 bill paid in full by one advice: a settled group.
select pg_temp.as_user('shubham@ota.com');
do $$
declare
  r jsonb;
begin
  r := public.ota_apply_record_edit(jsonb_build_array(
    jsonb_build_object('table','bills','id',(select v from fx where k='bill'),'base_rev',0,'op','upsert','values','{"bill_no":"DC1","amount":100}'::jsonb),
    jsonb_build_object('table','payment_advices','id',(select v from fx where k='advice'),'base_rev',0,'op','upsert','values','{"advice_no":"DC1"}'::jsonb),
    jsonb_build_object('table','advice_lines','id',(select v from fx where k='line'),'base_rev',0,'op','upsert',
      'values',jsonb_build_object('advice_id',(select v from fx where k='advice'),'bill_id',(select v from fx where k='bill'),'paid',100))));
  assert jsonb_array_length(r->'applied') = 3, 'fixture written';

  r := pg_temp.archive_all();
  assert jsonb_array_length(r) = 3, 'exact ids are acknowledged';
  r := public.ota_mark_archived_ids('bills', '[{"id":"20000000-0000-0000-0000-000000000001","updated_at":"2001-01-01T00:00:00Z"}]');
  assert r = '[]'::jsonb, 'a stale version is not acknowledged';
  assert public.ota_mark_archived('bills', '[]') = 0, 'the old count RPC still answers';
end;
$$;

-- Grace starts at the first archive of this exact version, not at the last edit.
select pg_temp.as_owner();
select pg_temp.age_group('30 days', '1 day');
select pg_temp.as_user('shubham@ota.com');
do $$
declare
  r jsonb;
  first_at timestamptz;
begin
  r := public.ota_purge_archived_orders();
  assert (r->>'bills')::int = 0 and (select count(*) from public.bills) = 1, 'archived yesterday: kept despite a 30-day-old edit';
  select archived_at into first_at from public.bills;
  perform pg_temp.archive_all();
  assert (select archived_at from public.bills) = first_at, 're-archiving the same version keeps its first archive time';
end;
$$;

-- An edit after archiving gets a new archive time when archived again.
do $$
begin
  perform public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object('table','bills','id',(select v from fx where k='bill'),
    'base_rev',(select rev from public.bills),'op','upsert','values','{"lr_no":"LR9"}'::jsonb)));
  assert (select archived_at < updated_at from public.bills), 'the edit leaves the old archive time behind';
  perform pg_temp.archive_all();
  assert (select archived_at >= updated_at from public.bills), 'the new version is stamped afresh';
end;
$$;

-- A phone that has not pulled past the group's last change holds it; a caught-up one releases it.
select pg_temp.as_owner();
select pg_temp.age_group('20 days', '10 days');
select pg_temp.as_user('ram@example.test');
do $$
declare
  r jsonb;
begin
  r := public.ota_report_pull((select v from fx where k='phone'), now() - interval '25 days');
  assert r->>'expired' = 'false', 'a new device is not expired';
  begin
    perform public.ota_purge_archived_orders();
    assert false, 'staff who are not admins cannot purge';
  exception when insufficient_privilege then null;
  end;
  begin
    perform count(*) from public.ota_sync_devices;
    assert false, 'device rows are not readable directly';
  exception when insufficient_privilege then null;
  end;
end;
$$;
select pg_temp.as_user('shubham@ota.com');
do $$
declare
  r jsonb;
begin
  r := public.ota_purge_archived_orders();
  assert (r->>'bills')::int = 0 and (r->>'held_by_devices')::boolean, 'held for the phone that has not caught up';
  -- Lock shared with ota_apply_record_edit is held until the purge's transaction ends.
  assert exists (select 1 from pg_locks where pid = pg_backend_pid() and relation = 'public.advice_lines'::regclass
                   and mode = 'ShareRowExclusiveLock'), 'purge serializes with record edits';
end;
$$;

-- The phone was away for more than 60 days: it no longer holds anything and is told so.
select pg_temp.as_owner();
update public.ota_sync_devices set seen_at = now() - interval '61 days';
select pg_temp.as_user('shubham@ota.com');
do $$
declare
  r jsonb;
begin
  r := public.ota_purge_archived_orders();
  assert (r->>'bills')::int = 1 and (r->>'payment_advices')::int = 1 and (r->>'advice_lines')::int = 1,
    'an expired device does not hold the group';
  assert not exists (select 1 from public.ota_deletions), 'a purge writes no tombstones';
end;
$$;
select pg_temp.as_user('ram@example.test');
do $$
begin
  assert (public.ota_report_pull((select v from fx where k='phone'), now())->>'expired')::boolean, 'expired is reported once back';
  assert (public.ota_report_pull((select v from fx where k='phone'), now())->>'expired') = 'false', 'and then cleared';
  assert (public.ota_report_pull((select v from fx where k='phone'), now() + interval '1 day')) is not null;
end;
$$;
select pg_temp.as_owner();
do $$
begin
  assert (select pulled_through <= clock_timestamp() and pulled_through > now() - interval '1 minute' from public.ota_sync_devices),
    'a watermark never runs ahead of the server';
end;
$$;

-- Deleting a record that retention already removed leaves a tombstone through the old delete path.
select pg_temp.as_user('ram@example.test');
do $$
declare
  r jsonb;
begin
  r := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object('table','bills','id',(select v from fx where k='gone'),'base_rev',7,'op','delete')));
  assert r#>'{conflicts,0,current}' = 'null'::jsonb and r#>'{conflicts,0,deletion}' = 'null'::jsonb, 'purged: neither row nor tombstone';
  r := public.ota_delete_rows(jsonb_build_array(jsonb_build_object('table','bills','id',(select v from fx where k='gone'),'at',(extract(epoch from now()) * 1000)::bigint)));
  assert (r->>'deleted')::int = 1 and exists (select 1 from public.ota_deletions where id = (select v from fx where k='gone')), 'tombstone written';
  -- An edit of a purged row goes again on revision 0 and re-creates it.
  r := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object('table','bills','id',(select v from fx where k='bill'),'base_rev',0,'op','upsert','values','{"bill_no":"DC1","amount":100}'::jsonb)));
  assert jsonb_array_length(r->'applied') = 1, 'restored on revision 0';
end;
$$;

-- The test login reports to and is held by its own table only.
select pg_temp.as_user('testuser1@ota.com');
do $$
begin
  perform public.ota_report_pull((select v from fx where k='phone'), now() - interval '90 days');
  perform public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object('table','bills','id',(select v from fx where k='tbill'),'base_rev',0,'op','upsert','values','{"bill_no":"T1","amount":1}'::jsonb)));
  assert (public.ota_purge_archived_orders()->>'held_by_devices')::boolean, 'test purge sees the test device';
  assert jsonb_array_length(public.ota_mark_archived_ids('bills', (select jsonb_agg(jsonb_build_object('id', id, 'updated_at', updated_at)) from public.test_bills))) = 1,
    'the test login archives its own tables';
end;
$$;
select pg_temp.as_owner();
do $$
begin
  assert (select count(*) from public.test_ota_sync_devices) = 1 and (select count(*) from public.ota_sync_devices) = 1, 'device rows kept apart';
  assert (select pulled_through > now() - interval '1 hour' from public.ota_sync_devices), 'test report did not touch production';
end;
$$;

set local role anon;
do $$
begin
  begin
    perform public.ota_report_pull(gen_random_uuid(), now());
    assert false, 'anonymous cannot report';
  exception when insufficient_privilege then null;
  end;
end;
$$;

rollback;
\echo 'data cycle checks passed'
