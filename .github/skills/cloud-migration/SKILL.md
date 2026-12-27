---
name: cloud-migration
description: Prepare and locally verify an OTA Supabase SQL migration without accessing production.
---

1. Run `ls supabase/migrations` and `date -u +%Y%m%d%H%M%S`. Add `supabase/migrations/<UTC timestamp>_<snake_case>.sql` with a timestamp greater than the last migration. State its predecessor and purpose. Use a transaction and replay-safe DDL/DML (`IF NOT EXISTS`, `CREATE OR REPLACE`, drop/recreate policies and triggers, guarded backfills).
2. Update prod and `test_` twins together, including foreign keys, indexes, triggers, deletion RPC/retention and test-data reset where applicable. In `supabase/migrations/20261126000000_scan_profiles.sql`, copy the access pattern: enable RLS, revoke `anon`, grant only necessary operations to `authenticated`; production `USING` and `WITH CHECK` use `(select public.ota_is_staff()) and not (select public.ota_is_test())`; test uses `(select public.ota_is_test())`. Preserve more restrictive existing policies. Keep rows compact; never store images or raw OCR.
3. Use a disposable Supabase CLI/Docker project so Postgres has the `auth` and `storage` schemas needed by the historical SQL. From the repo root, run the following with `migration` set to the new file's absolute path. Confirm `supabase status` shows the local DB on `127.0.0.1:54322` before resetting or using `psql`. If the port is occupied or different, stop and do not point at an existing or remote DB.

   ```bash
   scratch=$(mktemp -d)
   mkdir -p "$scratch/supabase/migrations"
   cp supabase/migrations/*.sql "$scratch/supabase/migrations/"
   cd "$scratch"
   supabase init
   supabase start
   supabase status
   supabase db reset --local
   psql -X -w -v ON_ERROR_STOP=1 'postgresql://postgres:postgres@127.0.0.1:54322/postgres' -f "$migration"
   ```

4. In that same local DB, exercise allowed prod and test operations as `authenticated` with staff and `testuser1@ota.com` claims, and verify both cross-environment access and anonymous access are denied. Check replay, existing data and deletes as applicable. Run `supabase stop --no-backup` from the scratch project.
5. **STOP after committing.** Report the migration path and `git rev-parse HEAD` to the coordinator. Never run `supabase db push`, use a remote connection, or apply SQL in the live dashboard. The user applies the migration.
