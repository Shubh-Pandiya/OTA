-- After 20261228184334_edit_conflict_revisions.sql: reduce dead-row buildup on
-- high-churn sync tables. Keep the primary keys, delta indexes, and partial
-- unique indexes: legacy and FY/T numbers have different uniqueness predicates.
-- Reclaim existing index bloat separately with supabase/maintenance/reindex.sql.

begin;

alter table public.ota_deletions set (autovacuum_vacuum_threshold = 5, autovacuum_vacuum_scale_factor = 0.05);
alter table public.orders set (autovacuum_vacuum_threshold = 5, autovacuum_vacuum_scale_factor = 0.05);
alter table public.bills set (autovacuum_vacuum_threshold = 5, autovacuum_vacuum_scale_factor = 0.05);
alter table public.order_bills set (autovacuum_vacuum_threshold = 5, autovacuum_vacuum_scale_factor = 0.05);

alter table public.test_ota_deletions set (autovacuum_vacuum_threshold = 5, autovacuum_vacuum_scale_factor = 0.05);
alter table public.test_orders set (autovacuum_vacuum_threshold = 5, autovacuum_vacuum_scale_factor = 0.05);
alter table public.test_bills set (autovacuum_vacuum_threshold = 5, autovacuum_vacuum_scale_factor = 0.05);
alter table public.test_order_bills set (autovacuum_vacuum_threshold = 5, autovacuum_vacuum_scale_factor = 0.05);

commit;
