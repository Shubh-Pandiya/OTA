-- OTA Business: bill-scan learning shared between devices.
--
-- Run after 20261125000000_bill_discounts.sql. Safe to run more than once.
--
-- When a scanned bill is saved, the phone learns how that supplier prints its bills (where the
-- bill number, date and total sit, the date order, usual GST %, OCR misreads, item names and
-- units, item columns, GSTIN / header words). That compact profile is shared here so every phone
-- reads the supplier's next bill better. Photos and OCR text never come here: only the profile.
--
-- - One row per catalog supplier; the row goes with the supplier (hard delete cascades).
-- - profile is a small versioned JSON object ({"v":1,...}), at most 4096 bytes (checked here).
-- - Phones merge field by field on the device and write with a revision check (rev), so two
--   phones learning at once never erase each other: a write with a stale rev updates nothing and
--   the phone re-reads, merges and tries again. rev and updated_at are set by the server.
-- - "Reset learning" writes an emptied profile with a higher generation ("g"), which every phone
--   takes over its own copy; rows are never deleted by clients and never purged by retention.
-- - Staff only. The test login uses test_scan_profiles (with test_suppliers) and nothing else.
-- - Older apps never read or write these tables.

begin;

-- ---------------------------------------------------------------- tables
create table if not exists public.scan_profiles (
  supplier_id uuid primary key references public.suppliers (id) on delete cascade,
  profile     jsonb not null,
  rev         bigint not null default 1,
  updated_at  timestamptz not null default clock_timestamp(),
  updated_by  uuid default auth.uid(),
  constraint scan_profiles_profile_check
    check (jsonb_typeof(profile) = 'object' and octet_length(profile::text) <= 4096)
);
create index if not exists scan_profiles_updated_at_idx on public.scan_profiles (updated_at, supplier_id);

create table if not exists public.test_scan_profiles (like public.scan_profiles including all);
do $$
begin
  if not exists (select 1 from pg_constraint where conname = 'test_scan_profiles_supplier_id_fkey'
                   and conrelid = 'public.test_scan_profiles'::regclass) then
    alter table public.test_scan_profiles add constraint test_scan_profiles_supplier_id_fkey
      foreign key (supplier_id) references public.test_suppliers (id) on delete cascade;
  end if;
end;
$$;

-- ---------------------------------------------------------------- server-set rev and stamps
create or replace function public.ota_scan_profile_before_write()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if tg_op = 'UPDATE' then
    new.supplier_id := old.supplier_id;
    new.rev := old.rev + 1;
  else
    new.rev := 1;
  end if;
  new.updated_at := clock_timestamp();
  new.updated_by := auth.uid();
  return new;
end;
$$;
revoke all on function public.ota_scan_profile_before_write() from public, anon, authenticated;

drop trigger if exists scan_profiles_before_write on public.scan_profiles;
create trigger scan_profiles_before_write
  before insert or update on public.scan_profiles
  for each row execute function public.ota_scan_profile_before_write();

drop trigger if exists test_scan_profiles_before_write on public.test_scan_profiles;
create trigger test_scan_profiles_before_write
  before insert or update on public.test_scan_profiles
  for each row execute function public.ota_scan_profile_before_write();

-- ---------------------------------------------------------------- access: staff only, test apart
alter table public.scan_profiles enable row level security;
alter table public.test_scan_profiles enable row level security;
revoke all on public.scan_profiles from anon;
revoke all on public.test_scan_profiles from anon;
revoke delete, truncate on public.scan_profiles from authenticated;
revoke delete, truncate on public.test_scan_profiles from authenticated;
grant select, insert, update on public.scan_profiles to authenticated;
grant select, insert, update on public.test_scan_profiles to authenticated;

drop policy if exists "staff can use scan profiles" on public.scan_profiles;
create policy "staff can use scan profiles" on public.scan_profiles for all to authenticated
  using ((select public.ota_is_staff()) and not (select public.ota_is_test()))
  with check ((select public.ota_is_staff()) and not (select public.ota_is_test()));

drop policy if exists "only the test account" on public.test_scan_profiles;
create policy "only the test account" on public.test_scan_profiles for all to authenticated
  using ((select public.ota_is_test())) with check ((select public.ota_is_test()));

-- ---------------------------------------------------------------- clear test data
-- As before, plus the test scan profiles (they reference test_suppliers, which is emptied too).
create or replace function public.ota_clear_test_data()
returns jsonb
language plpgsql
volatile
security definer
set search_path = ''
as $$
declare
  n jsonb;
begin
  if not public.ota_is_test() then
    raise exception 'Only the test account can clear test data' using errcode = '42501';
  end if;
  n := jsonb_build_object(
    'advice_lines',    (select count(*) from public.test_advice_lines),
    'payment_advices', (select count(*) from public.test_payment_advices),
    'order_bills',     (select count(*) from public.test_order_bills),
    'bills',           (select count(*) from public.test_bills),
    'orders',          (select count(*) from public.test_orders),
    'buyers',          (select count(*) from public.test_buyers),
    'suppliers',       (select count(*) from public.test_suppliers),
    'scan_profiles',   (select count(*) from public.test_scan_profiles)
  );
  truncate public.test_advice_lines, public.test_payment_advices, public.test_order_bills, public.test_bills,
           public.test_orders, public.test_buyers, public.test_scan_profiles, public.test_suppliers,
           public.test_ota_deletions;
  return n;
end;
$$;

revoke all on function public.ota_clear_test_data() from public, anon;
grant execute on function public.ota_clear_test_data() to authenticated;

commit;

notify pgrst, 'reload schema';
