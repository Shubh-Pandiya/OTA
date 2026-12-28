-- Edit conflicts (cloud: supabase/migrations/20261228184334_edit_conflict_revisions.sql). cloud_rev is the
-- cloud revision a row was last seen at: 0 for rows made here, -1 for rows from before this version
-- (unknown until pulled again; they sync by edit time meanwhile). Queued deletes remember theirs and
-- the record they belonged to. sync_conflicts holds records set aside until someone picks a version.
do $$
declare
  t text;
begin
  foreach t in array array['orders', 'bills', 'order_bills', 'payment_advices', 'advice_lines'] loop
    execute format('alter table %I add column if not exists cloud_rev bigint not null default 0', t);
    execute format('update %I set cloud_rev = -1', t);
  end loop;
end;
$$;

alter table pending_deletions
  add column if not exists base_rev bigint not null default -1,
  add column if not exists root_tbl text,
  add column if not exists root_id uuid;

create table if not exists sync_conflicts (
  id uuid primary key,
  tbl text not null,
  data text not null,
  detected_at bigint not null
);
