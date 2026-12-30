-- Run only against the disposable local schema, with psql -X -v ON_ERROR_STOP=1.
begin;

set local role authenticated;
set local request.jwt.claims = '{"sub":"00000000-0000-0000-0000-000000000001","email":"staff@example.test"}';

do $$
declare
  ord constant uuid := '10000000-0000-0000-0000-000000000001';
  bill constant uuid := '10000000-0000-0000-0000-000000000002';
  advice constant uuid := '10000000-0000-0000-0000-000000000003';
  line constant uuid := '10000000-0000-0000-0000-000000000004';
  link constant uuid := '10000000-0000-0000-0000-000000000005';
  result jsonb;
  batch jsonb;
  order_base bigint;
  line_base bigint;
  advice_base bigint;
  delete_rev bigint;
  legacy_rev bigint;
  cheque constant jsonb := '{"date":"2026-12-30","bank":"Fixture Bank","branch":"Fixture Branch","ifsc":"TEST0000123","amount":"75.00","drawer":"Example Drawer"}';
begin
  result := public.ota_apply_record_edit(jsonb_build_array(
    jsonb_build_object('table','orders','id',ord,'base_rev',0,'op','upsert','values','{"order_no":"fixture","buyer":"Base"}'::jsonb),
    jsonb_build_object('table','bills','id',bill,'base_rev',0,'op','upsert','values','{"bill_no":"fixture"}'::jsonb),
    jsonb_build_object('table','payment_advices','id',advice,'base_rev',0,'op','upsert','values','{"advice_no":"fixture"}'::jsonb),
    jsonb_build_object('table','advice_lines','id',line,'base_rev',0,'op','upsert',
      'values',jsonb_build_object('advice_id',advice,'bill_id',bill,'paid',10)),
    jsonb_build_object('table','order_bills','id',link,'base_rev',0,'op','upsert',
      'values',jsonb_build_object('order_id',ord,'bill_id',bill))));
  assert jsonb_array_length(result->'applied') = 5, 'Record and dependents should all be written';
  select rev into strict order_base from public.orders where id = ord;
  select rev into strict advice_base from public.payment_advices where id = advice;
  select rev into strict line_base from public.advice_lines where id = line;

  batch := jsonb_build_array(jsonb_build_object(
    'table','orders','id',ord,'base_rev',order_base,'op','upsert','values','{"buyer":"First","client_updated_at":1}'::jsonb));
  result := public.ota_apply_record_edit(batch);
  assert result#>>'{applied,0,current,buyer}' = 'First', 'Matching revision should win even with a slow clock';
  assert (result#>>'{applied,0,current,rev}')::bigint > order_base;

  perform set_config('request.jwt.claims',
    '{"sub":"00000000-0000-0000-0000-000000000002","email":"other@example.test"}', true);
  result := public.ota_apply_record_edit(jsonb_set(batch, '{0,values,buyer}', '"Second"'));
  assert result#>>'{conflicts,0,current,buyer}' = 'First', 'Second offline writer must see the cloud version';
  assert result#>>'{conflicts,0,current,updated_by}' = '00000000-0000-0000-0000-000000000001';
  assert (select buyer from public.orders where id = ord) = 'First';
  result := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object(
    'table','bills','id',bill,'base_rev',(select rev from public.bills where id = bill),
    'op','upsert','values','{"amount":75}'::jsonb)));
  assert (result#>>'{applied,0,current,amount}')::numeric = 75, 'The conflict must not block a different record';

  result := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object(
    'table','advice_lines','id',line,'base_rev',line_base,'op','upsert','values','{"paid":20}'::jsonb)));
  assert (result#>>'{applied,0,current,paid}')::numeric = 20;
  batch := jsonb_build_array(
    jsonb_build_object('table','payment_advices','id',advice,'base_rev',advice_base,'op','delete'),
    jsonb_build_object('table','advice_lines','id',line,'base_rev',line_base,'op','check'));
  result := public.ota_apply_record_edit(batch);
  assert jsonb_array_length(result->'applied') = 0 and result#>>'{conflicts,0,id}' = line::text,
    'A changed line must block the whole hard delete';
  result := public.ota_apply_record_edit(jsonb_build_array(batch->0));
  assert result#>>'{conflicts,0,id}' = line::text, 'Unseen child must block a parent delete';
  select rev into strict line_base from public.advice_lines where id = line;
  result := public.ota_apply_record_edit(jsonb_set(batch, '{1,base_rev}', to_jsonb(line_base)));
  assert result#>>'{applied,0,deletion,id}' = advice::text;
  assert not exists (select from public.payment_advices where id = advice);
  assert not exists (select from public.advice_lines where id = line);

  batch := jsonb_build_array(jsonb_build_object(
    'table','payment_advices','id',advice,'base_rev',advice_base,'op','upsert','values','{"advice_no":"restored"}'::jsonb));
  result := public.ota_apply_record_edit(batch);
  delete_rev := (result#>>'{conflicts,0,deletion,rev}')::bigint;
  assert delete_rev > advice_base, 'Offline edit cannot silently restore a hard-deleted row';
  result := public.ota_apply_record_edit(jsonb_set(batch, '{0,base_rev}', to_jsonb(delete_rev)));
  assert (result#>>'{applied,0,current,rev}')::bigint > delete_rev;
  assert not exists (select from public.ota_deletions where id = advice);

  result := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object(
    'table','payment_advices','id',advice,'base_rev',(result#>>'{applied,0,current,rev}')::bigint,'op','upsert',
    'values',jsonb_build_object('mode','CHEQUE','reference','000123','cheque_details',cheque))));
  assert result#>'{applied,0,current,cheque_details}' = cheque;
  assert result#>>'{applied,0,current,reference}' = '000123';
  update public.payment_advices set remarks = 'Legacy edit', client_updated_at = 9000000000000 where id = advice;
  assert (select cheque_details = cheque and remarks = 'Legacy edit' from public.payment_advices where id = advice);
  begin
    update public.payment_advices set cheque_details = jsonb_build_object('bank', repeat('x', 513)),
      client_updated_at = 9000000000001 where id = advice;
    raise exception 'Oversized cheque details were accepted';
  exception when check_violation then null;
  end;
  begin
    update public.payment_advices set cheque_details = '{"bank":{"raw":"OCR"}}', client_updated_at = 9000000000001 where id = advice;
    raise exception 'Nested cheque details were accepted';
  exception when check_violation then null;
  end;

  -- The old REST upsert neither reads nor supplies rev; its timestamp ordering is unchanged.
  insert into public.orders (id, order_no, buyer, client_updated_at)
    values (ord, 'fixture', 'Legacy winner', 9000000000000)
    on conflict (id) do update set buyer = excluded.buyer, client_updated_at = excluded.client_updated_at
    returning rev into legacy_rev;
  assert legacy_rev > order_base;
  update public.orders set buyer = 'Stale legacy edit', client_updated_at = 1 where id = ord;
  assert (select buyer = 'Legacy winner' and rev = legacy_rev from public.orders where id = ord);
  result := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object(
    'table','orders','id',ord,'base_rev',order_base,'op','upsert','values','{"buyer":"Outdated"}'::jsonb)));
  assert result#>>'{conflicts,0,current,buyer}' = 'Legacy winner';
  result := public.ota_delete_rows(jsonb_build_array(jsonb_build_object('table','orders','id',ord,'at',1)));
  assert result->'kept' = jsonb_build_array(ord), 'A legacy delete must still respect a newer edit';

  assert not exists (select from public.test_orders);
  begin
    insert into public.test_orders (id, order_no) values (ord, 'T26270001');
    raise exception 'Production login wrote to test';
  exception when insufficient_privilege then null;
  end;
  perform set_config('request.jwt.claims',
    '{"sub":"00000000-0000-0000-0000-000000000003","email":"testuser1@ota.com"}', true);
  assert not exists (select from public.orders where id = ord);
  begin
    insert into public.orders (id, order_no) values (gen_random_uuid(), 'fixture');
    raise exception 'Test login wrote to production';
  exception when insufficient_privilege then null;
  end;
  result := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object(
    'table','orders','id',ord,'base_rev',0,'op','upsert','values','{"order_no":"T26270001","buyer":"Test only"}'::jsonb)));
  assert result#>>'{applied,0,current,buyer}' = 'Test only';
  assert (select order_no from public.test_orders where id = ord) = 'T26270001';
  assert not exists (select from public.payment_advices where id = advice);
  result := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object(
    'table','payment_advices','id',advice,'base_rev',0,'op','upsert',
    'values',jsonb_build_object('advice_no','T26270001','mode','CHEQUE','cheque_details',cheque))));
  assert (select cheque_details = cheque from public.test_payment_advices where id = advice);
  result := public.ota_apply_record_edit(jsonb_build_array(jsonb_build_object(
    'table','payment_advices','id',advice,'base_rev',(result#>>'{applied,0,current,rev}')::bigint,'op','delete')));
  assert not exists (select from public.test_payment_advices where id = advice);
  assert result#>>'{applied,0,deletion,id}' = advice::text;
  perform set_config('request.jwt.claims',
    '{"sub":"00000000-0000-0000-0000-000000000001","email":"staff@example.test"}', true);
  assert (select buyer from public.orders where id = ord) = 'Legacy winner';
  assert (select cheque_details = cheque from public.payment_advices where id = advice);
  assert not exists (select from public.test_payment_advices);
end;
$$;

set local role anon;
do $$
begin
  begin
    perform public.ota_apply_record_edit('[{"table":"orders"}]');
    raise exception 'Anonymous caller can execute guarded writes';
  exception when insufficient_privilege then null;
  end;
  begin
    perform cheque_details from public.payment_advices;
    raise exception 'Anonymous caller can read production';
  exception when insufficient_privilege then null;
  end;
  begin
    perform cheque_details from public.test_payment_advices;
    raise exception 'Anonymous caller can read test data';
  exception when insufficient_privilege then null;
  end;
end;
$$;

rollback;
