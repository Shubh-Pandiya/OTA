-- v1.17.0: the phones' bill-scan learning per supplier (cloud table scan_profiles). The laptop has no
-- scanner: it only keeps a copy, pulled like any other table and never sent back, so the learning is
-- in its backups. The profile is kept as the cloud sent it (JSON text).
create table if not exists scan_profiles (
  supplier_id text primary key,
  profile text not null,
  rev bigint not null,
  updated_at text not null
);
