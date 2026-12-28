-- Run after 20261126000000_scan_profiles.sql. Safe to replay.
-- Adds compare-and-write for orders, bills, advices and their dependent rows. Existing REST
-- upserts and ota_delete_rows still use client_updated_at; no old client must send a revision.
-- No snapshots are persisted in the cloud. Live rows and existing tombstones carry a revision
-- and the editor's auth UID. Revision 1 (unknown editor) covers data predating this migration.

begin;

create sequence if not exists public.ota_edit_revision as bigint start with 2;
revoke all on sequence public.ota_edit_revision from public, anon, authenticated;

create or replace function public.ota_stamp_edit_revision()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if tg_op = 'UPDATE' then
    -- Run after the existing BEFORE triggers have rejected stale writes or archived a row.
    if (to_jsonb(new) - array['rev','updated_by','updated_at','archived_at'])
       = (to_jsonb(old) - array['rev','updated_by','updated_at','archived_at']) then
      new.rev := old.rev;
      new.updated_by := old.updated_by;
      new.updated_at := old.updated_at;
      return new;
    end if;
  end if;
  -- Never reuse a revision after a restore, retention purge, or test reset.
  new.rev := nextval('public.ota_edit_revision'::regclass);
  new.updated_by := auth.uid();
  return new;
end;
$$;
revoke all on function public.ota_stamp_edit_revision() from public, anon, authenticated;

do $$
declare
  prefix text;
  tbl text;
begin
  foreach prefix in array array['', 'test_'] loop
    foreach tbl in array array['orders','bills','payment_advices','order_bills','advice_lines','ota_deletions'] loop
      execute format('alter table public.%I add column if not exists rev bigint not null default 1,
                      add column if not exists updated_by uuid', prefix || tbl);
      execute format('drop trigger if exists zz_ota_edit_revision on public.%I', prefix || tbl);
      execute format('create trigger zz_ota_edit_revision before insert or update on public.%I
                      for each row execute function public.ota_stamp_edit_revision()', prefix || tbl);
    end loop;
  end loop;
end;
$$;

-- A legacy delete must participate in the write lock before reading its timestamp.
-- Otherwise it could read first, wait for a guarded edit, and then delete that new edit.
create or replace function public.ota_record_deletion(p_tbl text, p_id uuid, p_at bigint, p_test boolean)
returns boolean
language plpgsql
volatile
security definer
set search_path = ''
as $$
declare
  prefix text := case when p_test then 'test_' else '' end;
  cur bigint;
  ref record;
  child record;
begin
  if p_tbl is null or p_tbl not in ('buyers','suppliers','orders','bills','order_bills','payment_advices','advice_lines') then
    raise exception 'Unknown table %', p_tbl using errcode = '22023';
  end if;
  execute format('lock table public.%I in row exclusive mode', prefix || p_tbl);
  execute format('select client_updated_at from public.%I where id = $1 for update', prefix || p_tbl) into cur using p_id;
  if cur is not null and cur > p_at then
    return false;
  end if;

  for ref in select * from (values
       ('orders', 'order_bills', 'order_id'),
       ('bills', 'order_bills', 'bill_id'),
       ('bills', 'advice_lines', 'bill_id'),
       ('payment_advices', 'advice_lines', 'advice_id')
     ) as refs(parent, tbl, fk) where parent = p_tbl
  loop
    execute format('lock table public.%I in row exclusive mode', prefix || ref.tbl);
    for child in execute format('select id, client_updated_at from public.%I where %I = $1 for update',
                                prefix || ref.tbl, ref.fk) using p_id
    loop
      perform public.ota_record_deletion(ref.tbl, child.id, greatest(p_at, child.client_updated_at), p_test);
    end loop;
  end loop;

  execute format('delete from public.%I where id = $1', prefix || p_tbl) using p_id;
  execute format('insert into public.%I as d (id, tbl, client_updated_at, updated_at)
                  values ($1, $2, $3, clock_timestamp())
                  on conflict (id) do update set tbl = excluded.tbl, client_updated_at = excluded.client_updated_at,
                    updated_at = excluded.updated_at where d.client_updated_at < excluded.client_updated_at',
                 prefix || 'ota_deletions') using p_id, p_tbl, p_at;
  return true;
end;
$$;
revoke all on function public.ota_record_deletion(text, uuid, bigint, boolean) from public, anon, authenticated;

-- p_rows is one atomic record edit. Each element is
-- {table, id, base_rev, op: "upsert"|"delete"|"check", values?: {...}, check_children?: bool}.
-- base_rev identifies the live row or tombstone last seen by the client; 0 means neither exists.
-- Matching a tombstone explicitly permits restoring that ID. A missing row with a nonzero base
-- also conflicts (e.g. retention removed it), so the client never recreates it implicitly.
-- Send "check" for unchanged roots/dependents in the record. check_children on a parent catches
-- newly attached rows not listed in the request; this is mandatory for hard deletion of a parent.
-- Conflicts return current live rows/tombstones, without applying any part of the edit.
create or replace function public.ota_apply_record_edit(p_rows jsonb)
returns jsonb
language plpgsql
volatile
security definer
set search_path = ''
as $$
declare
  v_test boolean := public.ota_is_test();
  prefix text := case when v_test then 'test_' else '' end;
  r record;
  child record;
  live jsonb;
  tomb jsonb;
  data jsonb;
  stamp bigint;
  allowed text[];
  columns text;
  assigned text;
  conflicts jsonb := '[]';
  applied jsonb := '[]';
begin
  if not public.ota_is_staff() then
    raise exception 'Only signed-in staff can edit records' using errcode = '42501';
  end if;
  if jsonb_typeof(p_rows) is distinct from 'array' or p_rows = '[]' then
    raise exception 'Expected a non-empty record edit array' using errcode = '22023';
  end if;
  if exists (
    select from jsonb_to_recordset(p_rows) as x("table" text, id uuid, base_rev bigint, op text, "values" jsonb)
    where x.id is null or x.base_rev is null or x.base_rev < 0
       or x."table" is null or x."table" not in ('orders','bills','payment_advices','order_bills','advice_lines')
       or x.op is null or x.op not in ('upsert','delete','check')
       or (x.op = 'upsert' and jsonb_typeof(x."values") is distinct from 'object')
  ) or exists (
    select from jsonb_to_recordset(p_rows) as x("table" text, id uuid)
    group by x."table", x.id having count(*) > 1
  ) then
    raise exception 'Invalid or duplicate record edit row' using errcode = '22023';
  end if;

  -- Serialize the short compare-and-write transaction with legacy REST writes and hard
  -- deletes as well as other revision-aware writers. This also protects absent rows/children.
  execute format('lock table public.%I, public.%I, public.%I, public.%I, public.%I, public.%I
                  in share row exclusive mode',
                 prefix || 'orders', prefix || 'bills', prefix || 'payment_advices',
                 prefix || 'order_bills', prefix || 'advice_lines', prefix || 'ota_deletions');

  for r in select * from jsonb_to_recordset(p_rows)
       as x("table" text, id uuid, base_rev bigint, op text, check_children boolean)
  loop
    execute format('select to_jsonb(t) from public.%I t where id = $1', prefix || r."table") into live using r.id;
    execute format('select to_jsonb(t) from public.%I t where id = $1 and tbl = $2', prefix || 'ota_deletions')
      into tomb using r.id, r."table";
    if coalesce((live->>'rev')::bigint, (tomb->>'rev')::bigint, 0) <> r.base_rev then
      conflicts := conflicts || jsonb_build_array(jsonb_build_object(
        'table', r."table", 'id', r.id, 'current', live, 'deletion', tomb));
    end if;

    if r.op = 'delete' or r.check_children then
      for child in select * from (values
           ('orders', 'order_bills', 'order_id'),
           ('bills', 'order_bills', 'bill_id'),
           ('bills', 'advice_lines', 'bill_id'),
           ('payment_advices', 'advice_lines', 'advice_id')
         ) as refs(parent, tbl, fk) where parent = r."table"
      loop
        execute format('select $3 || coalesce(jsonb_agg(jsonb_build_object(
                          ''table'', $2, ''id'', t.id, ''current'', to_jsonb(t), ''deletion'', null)), ''[]''::jsonb)
                        from public.%I t where %I = $1
                        and not $4 @> jsonb_build_array(jsonb_build_object(''table'', $2, ''id'', t.id))
                        and not $3 @> jsonb_build_array(jsonb_build_object(''table'', $2, ''id'', t.id))',
                       prefix || child.tbl, child.fk)
          into conflicts using r.id, child.tbl, conflicts, p_rows;
      end loop;
    end if;
  end loop;

  if conflicts <> '[]' then
    return jsonb_build_object('conflicts', conflicts, 'applied', applied);
  end if;

  for r in select * from jsonb_to_recordset(p_rows) as x("table" text, id uuid, op text, "values" jsonb)
    where op <> 'check'
    order by case when op = 'delete' then 2 when "table" in ('order_bills','advice_lines') then 1 else 0 end,
             case when "table" in ('order_bills','advice_lines') then 0 else 1 end
  loop
    execute format('select to_jsonb(t) from public.%I t where id = $1', prefix || r."table") into live using r.id;
    execute format('select to_jsonb(t) from public.%I t where id = $1 and tbl = $2', prefix || 'ota_deletions')
      into tomb using r.id, r."table";
    -- Old clients still compare edit times. Once a revision matches, make the accepted edit
    -- newer than that row/tombstone even when the editor's device clock is behind.
    stamp := greatest((r."values"->>'client_updated_at')::bigint,
                     (live->>'client_updated_at')::bigint + 1,
                     (tomb->>'client_updated_at')::bigint + 1,
                     (extract(epoch from clock_timestamp()) * 1000)::bigint);
    if r.op = 'delete' then
      if live is not null or tomb is null then
        if not public.ota_record_deletion(r."table", r.id, stamp, v_test) then
          raise exception 'Guarded delete was refused' using errcode = '40001';
        end if;
        execute format('select to_jsonb(t) from public.%I t where id = $1 and tbl = $2', prefix || 'ota_deletions')
          into tomb using r.id, r."table";
        live := null;
      end if;
    else
      -- Only sync fields may be written; callers cannot set provenance or archive metadata.
      allowed := case r."table"
        when 'orders' then array['order_no','order_date','buyer','supplier','items','remarks',
          'delivery_ready','transport_to','cash_payment','less_disc','side']
        when 'bills' then array['bill_no','bill_date','amount','lr_no','cd_percent','cd_amount','items',
          'buyer','supplier','transport','gst_percent','discounts']
        when 'payment_advices' then array['advice_no','pay_date','buyer','supplier','mode','reference',
          'balance','balance_side','remarks']
        when 'order_bills' then array['order_id','bill_id']
        when 'advice_lines' then array['advice_id','bill_id','paid','cd_percent','cd_amount',
          'goods_return','rate_diff','claim','claim_note']
      end;
      if (r."values" - (allowed || array['id','deleted','client_updated_at'])) <> '{}' then
        raise exception 'Unsupported record edit fields' using errcode = '22023';
      end if;
      data := r."values" || jsonb_build_object('id', r.id, 'deleted', false, 'client_updated_at', stamp);
      select string_agg(format('%I', k), ', ' order by k), string_agg(format('v.%I', k), ', ' order by k)
        into columns, assigned from jsonb_object_keys(data) as k where k <> 'id';
      if live is null then
        execute format('insert into public.%1$I as t (id, %2$s)
                         select v.id, %3$s from jsonb_populate_record(null::public.%1$I, $1) v
                         returning to_jsonb(t)', prefix || r."table", columns, assigned) into live using data;
      else
        execute format('update public.%1$I t set (%2$s) = (%3$s)
                         from jsonb_populate_record(null::public.%1$I, $1) v
                         where t.id = v.id returning to_jsonb(t)', prefix || r."table", columns, assigned)
          into live using data;
      end if;
      if live is null then
        raise exception 'Guarded upsert was refused' using errcode = '40001';
      end if;
      tomb := null;
    end if;
    applied := applied || jsonb_build_array(jsonb_build_object(
      'table', r."table", 'id', r.id, 'current', live, 'deletion', tomb));
  end loop;

  if p_rows @> '[{"op":"delete"}]' then
    execute format('delete from public.%I where updated_at < now() - interval ''400 days''', prefix || 'ota_deletions');
  end if;
  return jsonb_build_object('conflicts', conflicts, 'applied', applied);
end;
$$;
revoke all on function public.ota_apply_record_edit(jsonb) from public, anon;
grant execute on function public.ota_apply_record_edit(jsonb) to authenticated;

commit;
