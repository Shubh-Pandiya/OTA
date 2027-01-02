-- After 20261230173144_data_cycle_safety.sql. "Others" adjustment on payment advice lines: an
-- amount and a short remark (e.g. "Older bill settlement") that count towards the bill's settled
-- total like the claim. cheque_details and the data-cycle safety functions are kept as they are;
-- the two functions below are copied unchanged except for the new columns.
begin;

alter table public.advice_lines add column if not exists other numeric(14, 2);
alter table public.advice_lines add column if not exists other_note text not null default '';
alter table public.test_advice_lines add column if not exists other numeric(14, 2);
alter table public.test_advice_lines add column if not exists other_note text not null default '';

do $$
declare
  tbl text;
begin
  foreach tbl in array array['advice_lines', 'test_advice_lines'] loop
    execute format('alter table public.%I drop constraint if exists advice_line_other_note_compact', tbl);
    execute format('alter table public.%I add constraint advice_line_other_note_compact
                    check (char_length(other_note) <= 200)', tbl);
  end loop;
end;
$$;

-- Guarded edits: allow the new fields on advice lines (otherwise as in 20261230172136).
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
          'balance','balance_side','remarks','cheque_details']
        when 'order_bills' then array['order_id','bill_id']
        when 'advice_lines' then array['advice_id','bill_id','paid','cd_percent','cd_amount',
          'goods_return','rate_diff','claim','claim_note','other','other_note']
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

-- Purge keeps a bill while Others is part of what settles it (otherwise as in 20261230173144).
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
                                            + coalesce(l.rate_diff, 0) + coalesce(l.claim, 0) + coalesce(l.other, 0))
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
