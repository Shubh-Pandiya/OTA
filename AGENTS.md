# OTA development guide

## Start here

1. Start a fresh session from the latest `origin/main`. Give it one bounded task and the relevant skill below; don't load every skill or start persistent workers. Delegate only independent work, and avoid parallel edits to the same paths.
2. Read the relevant files and nearest tests. Run the smallest affected test first; run both modules when shared Kotlin or a cloud contract changes.
3. Commit and push directly to `main`, no PRs or remote feature branches. Use the personal GitHub account `Shubh-Pandiya` and commit email `108149855+Shubh-Pandiya@users.noreply.github.com`, not a work account. Pull with `git pull --rebase origin main` before pushing; never force-push.

## Repo map

- `app/`: Android Compose; root Gradle wrapper. Phone paths below are relative to `app/src/main/java/com/example/otaapplication/`.
- `desktop/`: standalone Compose Desktop build and Gradle wrapper. Desktop paths below are relative to `desktop/src/main/kotlin/com/ota/desktop/`.
- Shared Kotlin is copied from the phone by `copyShared` in `desktop/build.gradle.kts` (the exact allowlist). It includes numbers, rates, units, order data, What's New parsing, search, party matching/books, payment habits, scan profile models, sync models and cloud APIs, weather and festive UI. Keep shared logic JVM-compatible; don't edit generated copies.
- `supabase/migrations/`: numbered cloud SQL; only the owner applies it to production. Desktop local SQL is separate: `desktop/src/main/resources/db/V*__*.sql`.

| Area | Phone | Desktop |
| --- | --- | --- |
| Sync | `cloud/CloudSync.kt`, `cloud/OrderSync.kt`, `cloud/CatalogSync.kt`, `cloud/DeletionSync.kt` | `sync/SyncEngine.kt`, `data/LocalSyncTable.kt`, `data/Deletions.kt` |
| Edit conflicts | shared `cloud/EditConflicts.kt` (rules, `EditGuard`), `ui/ConflictCards.kt`; `data/LocalRecords.kt`, `ConflictsScreen.kt` | `data/LocalRecords.kt`, `ui/ConflictsUi.kt` |
| Bills | `BillUi.kt`, `data/OrderRepository.kt`, `data/BillSql.kt` | `ui/BillsScreen.kt`, `data/OrderStore.kt` |
| Advices | `PaymentAdviceScreen.kt`, `data/PaymentRepository.kt` | `ui/AdvicesScreen.kt`, `data/PaymentStore.kt` |
| Parties | shared `data/PartyMatch.kt`, `data/PartyBook.kt`; `PartyDetailScreen.kt` | shared rules; `ui/PartyDetail.kt` |
| PDFs | `PdfShare.kt`, `PdfMarks.kt`, `AdvicePdf.kt`, `PdfAppend.kt` | `pdf/OrderPdf.kt`, `pdf/AdvicePdf.kt`, `pdf/PdfKit.kt` |
| Accounts | shared access rule `OtaAccounts` in `data/SyncModels.kt` | `accounts/AccountsStore.kt`, `accounts/AccountReports.kt`, `ui/AccountsScreen.kt` |
| Festive UI | shared `ui/Festivals.kt`, `ui/FestiveDecor.kt`, `ui/FestiveProps.kt`, `ui/RoamingCat.kt` | shared festive UI |
| Home widget | `widget/HomeWidget.kt` | none |
| Bill scan and learning | `BillScanUi.kt`, `BillScanner.kt`, `data/BillScanParser.kt`, `data/ScanLearning.kt`, `data/ScanProfileStore.kt`, `cloud/ScanProfileSync.kt` | `data/ScanProfileCopy.kt`, `sync/SyncEngine.kt` |
| What's New | `app/src/main/assets/whats_new.txt`, `app/release-notes/<version>.md` | `desktop/src/main/resources/whats_new.txt`, `desktop/release-notes/<version>.md` |
| Update checker | `update/AppUpdater.kt`, `update/PhoneReleases.kt` | `update/UpdateManager.kt`, `update/ReleaseFeed.kt` |

## Commands

Use JDK 21 and, for Android, the SDK configured in `app/build.gradle.kts`. From the repo root:

| Module | Targeted first | Broader check / build |
| --- | --- | --- |
| Phone | `./gradlew :app:testDebugUnitTest --tests '*PartyMatchTest'` (replace filter) | `scripts/test-fast.sh app`; `./gradlew :app:assembleDebug`; emulator: `./gradlew :app:connectedDebugAndroidTest` |
| Desktop | `desktop/gradlew -p desktop test --tests '*WhatsNewTest'` (replace filter) | `scripts/test-fast.sh desktop` (smoke); full: `desktop/gradlew -p desktop test`; local app: `desktop/gradlew -p desktop run`; installer: `desktop/gradlew -p desktop packageDistributionForCurrentOS` |
| Supabase | Replay the new SQL on disposable local Postgres with `psql -X -v ON_ERROR_STOP=1` | Follow [cloud migration](.github/skills/cloud-migration/SKILL.md) to reset and replay the local schema; never use live credentials |

## Invariants

- Light theme only; Android `minSdk = 36` (Android 16).
- User deletes are hard deletes, require confirmation, and propagate to other devices through sync. Tombstones are sync metadata, not soft-deleted rows.
- Only text syncs, including compact structured records. Images, raw OCR, PDFs, Accounts books and other local-only data never go to the cloud. Keep cloud rows tiny for Supabase's free tier.
- Test login: `testuser1@ota.com`. Never record passwords. Its `test_` tables and T-numbers keep test data separate; don't use production rows for testing.
- Distinct catalog parties never merge. Bill identity is supplier + bill number + financial year (April–March), not number alone.
- Render PDF amounts with two decimal places and `₹` in column headers. The home widget shows no money amounts.
- Never commit the Supabase `service_role` key or database password. Every release ships both bundled What's New notes and GitHub release notes.

## Skills

Read only the skill relevant to the task: [release](.github/skills/release/SKILL.md), [cloud migration](.github/skills/cloud-migration/SKILL.md), [sync change](.github/skills/sync-change/SKILL.md), [screenshots](.github/skills/screenshots/SKILL.md), [party and bill rules](.github/skills/party-and-bill-rules/SKILL.md).
