---
name: sync-change
description: Change an OTA synced table across Android, desktop, and Supabase without mixing test data or breaking old clients.
---

1. Trace both directions in phone `app/src/main/java/com/example/otaapplication/cloud/{OrderSync,CatalogSync,DeletionSync}.kt`, shared `cloud/{OrderCloudApi,CatalogCloudApi,SupabaseHttp}.kt` and `data/SyncModels.kt`, and desktop `desktop/src/main/kotlin/com/ota/desktop/sync/SyncEngine.kt`. Check push JSON, pull selection/decoding, cursor paging, conflict ordering, retry behavior, and local-only columns.
2. Migrate existing local data on both platforms. Phone: bump `VERSION` and extend `onUpgrade` and the fresh schema as needed in `app/src/main/java/com/example/otaapplication/data/OtaDatabase.kt` (SQLCipher SQLite, not Room). Desktop: add the next `V<n>__<name>.sql` to `desktop/src/main/resources/db/` and register it in `desktop/src/main/kotlin/com/ota/desktop/db/Migrations.kt` (custom runner, not Flyway).
3. Follow the [cloud migration skill](../cloud-migration/SKILL.md) for both prod and `test_` tables. Test table routing, FKs, initial/incremental pulls, T-number isolation, account switching and clearing test data. Never sync images, raw OCR, or local-only data.
4. Require confirmation for user deletes and verify hard deletes on both devices, including queued offline deletes, dependent rows and tombstones. Follow phone `data/LocalDeletions.kt` / `cloud/DeletionSync.kt`, desktop `data/Deletions.kt` and the `ota_delete_rows` RPC. Test that a stale client cannot resurrect deleted rows.
5. Keep old apps working: use additive nullable/defaulted fields or version a breaking payload, tolerate missing fields, and preserve old RPC arguments until old apps no longer need them. Check old writes against the new schema and new clients against older row shapes.
6. Run `./gradlew :app:testDebugUnitTest --tests '*SyncMergeTest'`, `desktop/gradlew -p desktop test --tests '*SyncEngineTest'`, and `./gradlew :app:connectedDebugAndroidTest` for affected device sync tests. Extend the nearest fake-cloud tests instead of using production.
