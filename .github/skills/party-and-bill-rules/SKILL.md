---
name: party-and-bill-rules
description: Change OTA party matching, statement grouping, or bill identity without merging distinct records.
---

1. Read shared `app/src/main/java/com/example/otaapplication/data/{PartyMatch,PartyBook,SearchText,SyncModels}.kt`. Start from the catalog: buyer and supplier are separate roles, and distinct entries in a catalog never merge. Prefer the exact entry over a relaxed match; don't guess when ambiguous.
2. Trace statement grouping in `PartyBook.kt` and its consumers `app/src/main/java/com/example/otaapplication/PartyDetailScreen.kt` and `desktop/src/main/kotlin/com/ota/desktop/ui/PartyDetail.kt`. Keep linked bills/advices and totals attached to the right catalog party, even when printable names look similar.
3. For bill creation and lookup, use `BillIdentity` and `SyncIds` in `data/SyncModels.kt`, `SearchText.billKey`, and the existing `data/OrderRepository.kt` (phone) / `desktop/src/main/kotlin/com/ota/desktop/data/OrderStore.kt` (desktop) paths. Identity is supplier + normalized bill number + April–March FY. Keep existing legacy IDs and their links; don't consolidate by bill number alone.
4. Run `./gradlew :app:testDebugUnitTest --tests '*PartyMatchTest' --tests '*PartyBookTest' --tests '*SyncMergeTest' --tests '*BillPartiesTest'` and `desktop/gradlew -p desktop test --tests '*StoresTest'`. Cover lookalike catalog names, one bill number from different suppliers, and the March 31/April 1 boundary in the relevant tests.
