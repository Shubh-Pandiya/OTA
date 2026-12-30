-- After 20261228193126_tune_sync_autovacuum.sql. Cheque numbers still use reference.
-- Only reviewed fields sync; the source image and OCR transcript stay on the phone.
begin;

alter table public.payment_advices add column if not exists cheque_details jsonb;
alter table public.test_payment_advices add column if not exists cheque_details jsonb;

do $$
declare
  tbl text;
begin
  foreach tbl in array array['payment_advices', 'test_payment_advices'] loop
    execute format('alter table public.%I drop constraint if exists advice_cheque_details_compact', tbl);
    execute format($check$
      alter table public.%I add constraint advice_cheque_details_compact check (
        cheque_details is null or case when jsonb_typeof(cheque_details) = 'object' then
          octet_length(cheque_details::text) <= 512
          and cheque_details - array['date', 'bank', 'branch', 'ifsc', 'amount', 'drawer'] = '{}'
          and not jsonb_path_exists(cheque_details, '$.* ? (@.type() != "string")')
        else false end
      )
    $check$, tbl);
  end loop;
end;
$$;

-- Retain the guarded edit protocol and allow the new field on advice writes only.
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
