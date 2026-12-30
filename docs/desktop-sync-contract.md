# Desktop sync contract

How the desktop app (`desktop/`, Windows and macOS) syncs with the Supabase cloud. The phones follow the
same rules. Schema: every file in `supabase/migrations/`, run in name order (catalog, orders,
payment advice, bill lines and claims, the advice-image cleanup, financial-year order numbers,
bill parties, bill transport, advice numbers, admins and test isolation).

Only text data syncs. Advice images (cheque photos, transfer screenshots) and the Home to-dos /
reminders stay on the phone that created them and are never uploaded.

## Roles

| | Phones | Cloud | Desktop |
|---|---|---|---|
| Buyers, suppliers | full copy | **permanent** full copy | full copy |
| Orders, bills, order_bills, payment_advices, advice_lines | their own rows, plus anything pulled | open items however old (unpaid bills, unbilled orders and everything linked to them), plus settled ones for `retention_days` | **every row ever**, the system of record |

### Admins

The admins are fixed by sign-in email: **varun@ota.com** and **shubham@ota.com**
(`20261117000000_admins_and_test_isolation.sql`). `ota_is_admin()` checks the signed JWT email, so
`staff.is_admin` is only kept in step for display and can't grant anything.

- Only an admin may archive (`ota_mark_archived`), purge (`ota_purge_archived_orders`) or change
  `app_settings` (storage limit, warning level, GST %); the test login may archive and purge its own `test_`
  tables. The cloud refuses everyone else, whatever the app shows.
- The desktop follows the same rule: cloud clean-up, cloud settings and the **Accounts** section
  appear only when an admin is signed in. Any staff login can still use the rest of the desktop app.

### Test account

`testuser1@ota.com` is the test login. Since `20261120000000_test_tables.sql` its data lives in its own
tables: `test_buyers`, `test_suppliers`, `test_orders`, `test_bills`, `test_order_bills`,
`test_payment_advices`, `test_advice_lines`, `test_ota_deletions`, `test_order_counters`, `test_advice_counters` (and `test_scan_profiles` since `20261126000000_scan_profiles.sql`).

- They have the same columns, triggers and rules as the real tables. There is no `is_test` column: the table a row lives in is what makes it test or real (dropped in `20261121000000_drop_is_test.sql`).
  RLS lets only the test login (`ota_is_test()`) use them, and the real tables refuse it, so totals,
  Insights, Accounts and exports never mix the two.
- Clients route by login: `OtaAccounts.cloudPath` (shared `PostgrestClient`) prefixes `test_` on the
  synced tables and `ota_deletions` for the test login. RPCs keep their names and pick the tables themselves.
- Test orders and advices are numbered `T{FYstartYY}{FYendYY}{serial}` (T26270001, PA-T26270001) from
  the test counters; they only move forward. The production series is unaffected.
- An admin's archive and purge only touch production rows; the test login's only touch the `test_` tables.
- `ota_clear_test_data()` (test login only) truncates the test tables and keeps the counters. It
  returns the deleted counts as JSON. The phone and the desktop show **Clear all my test data** to the
  test login only, and then also wipe their local synced copy.
- The phone (2.0.2+) keeps a separate local data set per kind of login (`DataSet`: database
  `ota_local_test.db`, files under `files/test`, own sync cursors). Signing in with the other kind
  restarts the app on that set, refused while the current set has unsynced changes. On first start in
  test mode, the pre-2.0.2 test copy in the main set is dropped and pulled again.
- The desktop (1.7.0+) keeps both side by side in its local database. Real data is in schema `public`,
  test data in schema `ota_test` with the same tables. kv `data.mode` (in `public`) records the last
  login, and every connection's `search_path` follows it, so every store, report, Insights query and
  Accounts query sees one data set only.
  - Sync cursors, number counters and the last sync time (`cursor.*`, `counter.*`, `sync.last`) are
    per data set. Unsynced changes stay in their own set and upload at that login's next sync.
  - Switching logins never deletes or moves rows. Migration V6 moves a pre-1.7.0 test laptop's data
    from `public` into `ota_test` once.
  - The test account has its own Accounts books (chart, vouchers, commission) in `ota_test`, built
    from test bills only. Real books never see test data.
  - 1.10.0 drops the old `ota_test` synced copy and its cursors once (kv `test_tables_split`) and pulls
    the renumbered rows from the test tables; test books stay.
  - **Clear all my test data** on the desktop empties `ota_test` (synced tables, test vouchers and audit)
    and keeps its chart of accounts. Test PDFs are saved in a separate `Test data` folder.

## Tables

Every synced table has `id uuid` (generated on the device), `updated_at timestamptz` (set by the
server on every write) and `client_updated_at bigint` (the editing device's clock in epoch ms).
Deletes are hard deletes (see *Deleting* below). The old `deleted boolean` column is still there
for older app versions but is always `false`.

| Table | Columns (besides the sync columns) |
|---|---|
| `buyers`, `suppliers` | name, address, city, phone, gstin, bank fields (see the catalog migration) |
| `orders` | order_no, order_date (`dd-MM-yyyy` text, as printed), buyer, supplier (text as printed), items (`[[s.no, particulars, qty, rate, unit?], …]`, see *Item units* below), remarks, delivery_ready, transport_to, cash_payment, less_disc, side, created_by, archived_at |
| `bills` | bill_no, bill_date (`date`), amount (`numeric(14,2)`), lr_no (LR / bilty no, `''` if none), cd_percent (`numeric(6,3)`), cd_amount (`numeric(14,2)`), items (`jsonb`, same arrays as order items, null = no lines), buyer, supplier (text, null = take them from the bill's orders), transport (transport company the goods came by, null = none; migration `20261115000000_bill_transport.sql`), gst_percent (`numeric(5,2)`, GST % included in the amount, null = entered before GST was recorded), discounts (`jsonb`, null = none; see *Bills*; migration `20261125000000_bill_discounts.sql`), archived_at |
| `order_bills` | order_id, bill_id, archived_at. Many-to-many. **No foreign keys**, see below. |
| `payment_advices` | advice_no, pay_date (`date`), buyer (paid by), supplier (paid to), mode (`CHEQUE`/`ONLINE`/`CASH`), reference (cheque no / txn id), cheque_details (nullable `jsonb`), balance (`numeric(14,2)`, Dr/Cr balance as entered), balance_side (`DR`/`CR`/null), remarks, created_by, archived_at |
| `advice_lines` | advice_id, bill_id, paid, cd_percent, cd_amount, goods_return, rate_diff, claim (`numeric(14,2)`, claim / defect deduction), claim_note (reason, `''` if none), archived_at. Advice ↔ bill is many-to-many. **No foreign keys.** |
| `staff` | user_id, code (1–9, first digit of legacy order numbers and of legacy advice numbers), name, is_admin |
| `order_counters` | fy (`'2627'`), last_serial. Written only by `ota_allocate_order_no`; clients never read or write it. |
| `advice_counters` | fy (`'2627'`), last_serial. Written only by `ota_allocate_advice_no` (migration `20261116000000_fy_advice_numbers.sql`); separate from the order counter. |
| `ota_deletions` | tombstones: id, tbl, client_updated_at (delete time on the device), updated_at. Read-only for clients; written by `ota_delete_rows`. See *Deleting*. |
| `scan_profiles` | **Not an `id` table.** supplier_id (`uuid`, primary key, references `suppliers` on delete cascade), profile (`jsonb` object, at most 4096 bytes, checked in the database), rev (`bigint`, set by a trigger: 1 on insert, +1 on every update), updated_at, updated_by. One row per supplier: the bill-scan learning (phone 2.0.14, migration `20261126000000_scan_profiles.sql`). Staff only; the test login uses `test_scan_profiles`. Phones insert, or update with `rev=eq.<rev they read>` (compare-and-set); on a clash they re-read, merge field by field (`ScanProfile.merge`: higher `g` wins, else the larger vote count per entry) and retry. "Reset learning" writes an empty profile with `g` + 1, which clears it on every device. No client deletes; retention never purges it. The desktop pulls it into its own `scan_profiles` table (pull only) and never writes it. |
| `app_settings` | single row (`id = true`): storage_limit_mb (500), warn_percent (80), gst_percent (5); retention_days is pinned to 7 by a trigger (`20261124000000_fixed_retention.sql`) and no longer a setting |

`20261230172136_advice_cheque_details.sql` adds the same optional field to live and test
advice tables. `cheque_details` holds reviewed text only: `date` (ISO date), `bank`, `branch`,
`ifsc`, `amount` (decimal text), and `drawer`. Omit unknown keys; store SQL null when there
are no details. The object is limited to 512 bytes as serialized by PostgreSQL. The cheque
number remains in `reference`; the photographed amount is distinct from the advice total.

Bill and link ids are deterministic, so the same bill typed on two devices is one row. A bill is one
supplier's bill number in one financial year, so two suppliers' bill "123" (even with the same date
and buyer) are two rows:

- `bills.id = UUID.nameUUIDFromBytes("ota-bill2:" + supplierKey + "|" + billKey + "|" + fy)` (test
  rows: `"ota-test-bill2:"`), from phone 2.0.10 / desktop 1.16.0. `supplierKey` is
  `PartyMatch.identityKey(supplier, SUPPLIER)`: the `PartyMatch.core` (first line, lower-cased, no
  punctuation, honorifics or company suffixes) with spaces removed, of the catalog supplier the name
  belongs to (from 2.0.11 / 1.16.1), else of the name itself; two catalog suppliers with the same core
  add `"~" + partyKey`; `fy` is the start year of the bill date's financial year (today's when there is no date).
- Bills made earlier keep their old id, `UUID.nameUUIDFromBytes("ota-bill:" + billKey)`; ids are never
  rekeyed. Clients find an existing bill by number, then supplier and financial year (a blank supplier
  or date matches any), not by recomputing the id. Older apps still merge same-number bills.
- `order_bills.id = UUID.nameUUIDFromBytes("ota-link:" + orderId + ":" + billId)`
- `advice_lines.id = UUID.nameUUIDFromBytes("ota-advice-line:" + adviceId + ":" + billId)` (a bill
  appears at most once per advice)

These use Java's MD5-based UUIDs over UTF-8 bytes. `billKey` is the bill number trimmed, with whitespace runs collapsed to one space,
upper-cased.

### Order numbers

New orders are numbered per financial year (1 April to 31 March):
`{FY start YY}{FY end YY}{4-digit serial}`, e.g. `26270001` is the first order of FY 2026-27. The
serial restarts at `0001` every 1 April and one shared counter serves every phone and the desktop.
At most 9999 orders per year.

- Get a number with `POST /rest/v1/rpc/ota_allocate_order_no` and `{"p_date": "yyyy-mm-dd"}`
  (the order date). It returns the number as a JSON string. It is atomic and skips any number
  already used. When the year is full it fails with `P0001` and a message starting
  `ORDER_LIMIT_REACHED`; tell the user, keep the order pending, and don't retry blindly.
- An order saved offline is stored with an **empty** `order_no` and shown as "Pending number".
  It is not uploaded, has no PDF and can't take a bill until the next sync numbers it; then it is
  uploaded with its number. A pending order deleted before it is numbered is simply dropped.
- **A number is never handed out twice**, even after the order is deleted (deleting 26270001–26270005
  makes the next order 26270006). The counters in `order_counters` / `advice_counters` only move
  forward: a trigger keeps the higher `last_serial` on any update and refuses deletes, so a counter is
  never re-seeded from the rows that are left. Clearing test data keeps the test counters.
- If an upload of an FY-numbered order hits `orders_fy_order_no_key` (the number is already in the
  cloud under another id, e.g. from an older build that reused numbers), the app asks
  `ota_allocate_order_no` for a fresh number, renumbers the local order (new PDF) and uploads it
  again. It tells the user; it never overwrites the other order. Advices do the same with
  `ota_allocate_advice_no`.
- An 8-digit number whose second pair of digits is the year after the first is an FY number; a
  partial unique index (`orders_fy_order_no_key`) backs that up in the cloud.
- Older orders keep their numbers and are never renumbered:
  `{staff code}{yyyyMMdd}{daily serial, 3 digits}` (e.g. `120261107001`). A few early test numbers
  have an unpadded serial (e.g. `9202611071`); treat the digits after the date as the serial.
  Even older numbers (`yyyyMMdd` + 2 digits) and manual numbers may repeat.
- Sort by order date, then number. Search matches the digits typed in either format.

### Payment advice numbers

New advices follow the order rules with **their own** FY counter: `advice_no` is stored as the bare
8 digits (e.g. `26270001`, the first advice of FY 2026-27), and is shown, printed and used in file
names as `PA-26270001`.

- Get a number with `POST /rest/v1/rpc/ota_allocate_advice_no` and `{"p_date": "yyyy-mm-dd"}` (the
  payment date). Atomic, seeded from existing FY advice numbers the first time, forward-only like the
  order counter (a deleted advice's number is never reused), skips used ones; when the year's
  9999 are used it fails with `P0001` / `ADVICE_LIMIT_REACHED`. A partial unique index
  (`payment_advices_fy_advice_no_key`) backs it up.
- An advice saved offline has an **empty** `advice_no` ("Pending number"). It and its lines are not
  uploaded, and it has no PDF and can't be shared, until the next sync numbers it (then its PDF is
  written). A pending advice deleted before it is numbered is dropped with its lines.
- Older advices keep `PA{staff code}{yyyyMMdd}{daily serial, 3 digits}` (e.g. `PA120261108001`),
  shown and named as stored, never renumbered. Search matches `26270001` and `PA-26270001`; sort
  by payment date, then number.

### PDFs

- File names: orders `Order_{order no}.pdf` (e.g. `Order_26270001.pdf`, legacy numbers as stored),
  advices `PA-{advice no}.pdf` for FY numbers (legacy: `PA120261108001.pdf`). Never a device name.
  When a file of that name already exists from another install, the phone writes `… (2).pdf`.
- Every rupee amount prints with 2 decimals and Indian grouping (`1,25,000.00`). Rupee column
  headers carry `(₹)`: the order table's `RATES (₹)` and each advice amount column. An order item
  rate that is a plain number (optionally with ₹/Rs, commas or `/-`) prints as `60.00`; any other
  text (`60 + GST`) prints as typed.

A bill's balance is `amount − Σ(paid + cd_amount + goods_return + rate_diff + claim)` over its
lines. Status: no lines → Unpaid, balance ≤ 0 → Paid,
otherwise Partly paid (a bill without an amount is Partly paid once it has a line).

### Bills

A bill records what the supplier actually billed, which can differ from the orders (24 m ordered,
25 m sent; a different variety). `items` holds its own lines; `amount` defaults to their total but
can be overridden. Old bills without lines have `items = null`.

`discounts` lists the discounts taken off the items **before GST**, e.g.
`[{"k":"cd","p":2,"a":200},{"k":"o","a":100,"r":"Short length"}]`: `k` is `cd` (cash discount) or `o`
(other, with `r` = what it was given for), `p` the % of the items total (optional) and `a` the rupees
taken off. The amount defaults to `(items − Σa) + gst_percent` of that, rounded to 2 decimals, and
commission is on `items − Σa`. A bill with discount lines saves `cd_percent`/`cd_amount` as null, so
a payment advice doesn't pre-fill the same discount as C.D. again; older bills keep their
`cd_percent`/`cd_amount` (a C.D. taken at payment). Apps before phone 2.0.8 / desktop 1.15.0 don't
send `discounts`, so their edits leave it untouched.

Both apps also keep a per-bill `local_remark` column in their local database only. It is never
sent, has no cloud column, and pulls only update the synced columns, so it survives every pull.
Changing only the remark doesn't queue the bill for upload.

A bill can be added on its own from the Bills section, with zero or more orders. Its `buyer` and
`supplier` are then stored on the bill and are required when no order is linked. When they are
null, the parties come from the bill's orders (and a bill whose orders disagree is "mixed").
Payment-advice eligibility uses the bill's own parties first. A bill with its own parties stays
when its last order is detached; a bill without them is deleted then (unless it is on an advice).

Party names are matched forgivingly (`data/PartyMatch.kt`, shared by both apps): only the first
line counts, case, spacing, punctuation, `&`/"and", a leading "M/s" and trailing "Pvt / Ltd / Co"
are ignored, Shree/Shri/Sri are the same, and a name that starts with the other's words (e.g.
"Shyam Garments Surat" vs "Shyam Garments") is a close match. From phone 2.0.11 / desktop 1.16.1
the buyer/supplier catalog decides first: a name belongs to the catalog party with the same name,
else the same core, else the longest catalog name it starts with, else the catalog name it is the
start of (several hits: ambiguous). Names owned by different catalog parties, or one owned and one
ambiguous, never match ("Sajan Shree Aparels" vs "Sajan Shree Aparels India Pvt Ltd"); names outside
the catalog keep the forgiving rule. The advice bill picker lists the
pair's unpaid bills (exact and close), and "Search all unpaid bills" can add any other bill: when its
parties differ, the app warns and asks before adding. An advice can hold many bills and a bill can
be paid by many advices; a bill's balance due subtracts every live advice line (paid + CD + goods
return + rate difference + claim).

## Deleting

Every delete is a **hard delete**: the row is removed in the cloud, on every phone and in every
desktop database. Both apps ask for confirmation first. To reach devices that were offline, the
cloud keeps a tiny tombstone per deleted record in `ota_deletions` (about 100 bytes each).

- Delete with `POST /rest/v1/rpc/ota_delete_rows` and
  `{"p_rows": [{"table": "bills", "id": "…", "at": <delete time, epoch ms>}, …]}`. `table` is one
  of `orders`, `bills`, `order_bills`, `payment_advices`, `advice_lines`, `buyers`, `suppliers`.
  It returns `{"deleted": n, "kept": [ids]}`.
- Last write wins: a row whose stored `client_updated_at` is newer than `at` is **kept** (an edit
  made after the delete). The apps then drop the queued delete and re-pull that table, so the
  newer row comes back on the deleting device too.
- Children go with their parent in the same call: an order takes its `order_bills`, a bill its
  `order_bills` and `advice_lines`, an advice its `advice_lines`. Every device cascades the same
  way locally, so only the parent is queued. A link or advice line removed on its own is sent under
  its own table.
- An upload (`POST …?on_conflict=id`) of a row whose tombstone is as new or newer is silently
  dropped by a trigger, so a stale offline device can't bring a deleted row back. An upload with a
  newer `client_updated_at` (a re-created or later-edited row) wins and clears the tombstone.
- An older client that still sends `deleted = true` is turned into the same hard delete on the
  server.
- Each sync round: pull `ota_deletions` (delta, same cursor rule as below, cursor name
  `ota_deletions`) and delete those rows locally unless the local copy was edited after the
  delete; then send the device's queued deletes; then the normal pull/push. A local delete waits in
  a small queue until the cloud confirms it. A row that was never uploaded (no number yet) is just
  removed, nothing is queued.
- Tombstones older than 400 days are pruned. A device that has been offline longer than that
  should re-pull everything.
- **A retention purge is not a delete.** It writes no tombstones, and phones and laptops keep the
  purged rows.

Desktop: the queue is `pending_deletions`, created by local migration `V5__hard_deletes.sql`, which
also removes any rows that were soft-deleted before. Phone: SQLite v8 does the same. Accounts
vouchers are local only and are deleted completely; the audit log keeps one line (who deleted which
voucher number, and when).

## Pulling (delta sync)

For each table, keep a cursor and page in `(updated_at, id)` order. The first page starts one
minute before the cursor (`&updated_at=gt.<cursor − 60 s>`, covering transactions that commit out
of order); each later page continues after the previous page's last row:

```
GET /rest/v1/<table>?select=<cols>&order=updated_at.asc,id.asc&limit=1000
    &or=(updated_at.gt."<last updated_at>",and(updated_at.eq."<last updated_at>",id.gt.<last id>))
```

`limit` must not exceed the project's API "max rows" (1000): a short page means the end. The cursor
is saved after every applied page (an interrupted pull resumes there). Once a pull reaches the end
it is moved up to the cloud's clock (the HTTP `Date` of the answer before the pull started) minus a
minute, so rows from a bulk change aren't downloaded again by every round. Responses are requested
with `Accept-Encoding: gzip`; request bodies are sent uncompressed (PostgREST rejects
`Content-Encoding: gzip`). After the deletes, the tables' pages are read ahead in parallel (at most
four requests at once) and applied in the order below.

Pull `ota_deletions` first (see *Deleting*), then `orders`, then `bills`, then `order_bills`, then `payment_advices`, then `advice_lines`. Store `updated_at` **exactly as returned**
(microseconds), because archiving needs it. Apply with last-write-wins on `client_updated_at`; a
newer local edit that hasn't been uploaded yet is kept. Accept links whose order or bill you
haven't seen yet: keep them, or retry them after the next pull.

## Pushing

`POST /rest/v1/<table>?on_conflict=id` with `Prefer: resolution=merge-duplicates,return=minimal`
and a JSON array of rows (at most 200). Send `client_updated_at` as the local edit time. The server
keeps the stored row when an incoming update has an older `client_updated_at`. Never send
`updated_at`, `archived_at` or `created_by`; the server sets them. A `23505` error on `orders`
or `payment_advices` means that order / advice number is already taken.

## Revision-aware record edits (cloud contract)

`20261228184334_edit_conflict_revisions.sql` adds server-owned `rev` and `updated_by`
to orders, bills, advices, their dependent rows and their tombstones in both environments.
`updated_at` remains the pull cursor. Existing records start at revision `1` with an unknown
editor. Legacy endpoints keep their timestamp rules; accepted legacy edits also get a revision.
On upgrade, clients must establish bases for existing local rows before using the guarded RPC.
For unsynced edits, match the saved server `updated_at` to establish that base; never assume a
freshly read revision is the base of an older pending edit.

`POST /rest/v1/rpc/ota_apply_record_edit` takes `p_rows`: one record's pending changes and
revision checks. Each entry supplies `table` (unprefixed), `id`, `base_rev` (`0` for an ID absent
from both the live table and tombstones), and `op` (`upsert`, `delete`, or `check`). Upserts supply
`values`. Include the remembered revisions for unchanged rows with `check`; use `check_children`
on the parent to detect newly attached dependents. Parent deletes always check for unlisted
dependents and hard-delete them only when their revisions match.

The RPC returns `{"applied":[...],"conflicts":[...]}`; each result has `table`, `id`, `current`
and `deletion`. A conflict rejects the entire edit, not other record edits. To restore explicitly,
submit the tombstone revision as `base_rev`. Apps using this contract must persist their own drafts
and conflict state; no extra document copies are stored in the cloud. The RPC chooses production
or test tables from the authenticated login.

## Archive, then purge

1. **Pull** everything (as above) and commit it to the desktop database.
2. **Mark the stored versions as archived**, per table, in batches:
   ```
   POST /rest/v1/rpc/ota_mark_archived_ids
   {"p_table": "orders", "p_rows": [{"id": "…", "updated_at": "<as pulled>"}, …]}
   ```
   `p_table` is one of `orders`, `bills`, `order_bills`, `payment_advices`, `advice_lines`.
   This returns the ids it marked (`20261230173144_data_cycle_safety.sql`); keep an archive
   receipt only for those. A row edited after your pull is skipped; it comes back in the next pull
   and is archived then. The first archive time of a version is kept when it is archived again, so
   the 7-day grace runs from when the laptop first held that exact version. Archiving doesn't
   change `updated_at`, so phones don't download anything again. The older
   `ota_mark_archived` (same arguments, returns a count) remains for older desktops; trust its
   count only when it covers the whole batch.
3. **Purge**: `POST /rest/v1/rpc/ota_purge_archived_orders` with `{}`. It keeps **open items**
   however old they are, and deletes only settled ones:
   - A bill is open while it has no amount, or `amount - Σ(paid + cd_amount + goods_return +
     rate_diff + claim)` over its advice lines is at least 0.005.
   - An order is open while it has no bill link (never billed).
   - Everything linked to an open item stays: an order with all its bills, a bill with all its
     orders and advices, an advice with all its bills (and the links and lines between them).
   - A row first archived within the fixed 7 days (IST date of that archive), never archived or
     changed after archiving also stays, and so does everything linked to it.
   - A group with a change newer than the oldest pull watermark of a device seen in the last 60
     days stays until that device has pulled it (see *Pull watermarks*); the answer then includes
     `"held_by_devices": true`.
   - The purge takes the same table locks as `ota_apply_record_edit`, so an edit made while it runs
     either lands first (and keeps its group) or waits for it.
   - The rest (settled orders, bills, links, advices and lines) are deleted, as are archived
     unchanged lines and links whose other side is already gone.

   It returns `{"orders": n, "order_bills": n, "payment_advices": n, "advice_lines": n, "bills": n,
   "cutoff": "yyyy-mm-dd", "retention_days": 7, "rule": "open_items"}`.
   **A row that isn't archived is never deleted.** Buyers and suppliers are never purged.
   Run by an admin it purges the production tables; run by the test login, the `test_` tables.
4. **Complete groups** (every maintenance, desktop with this release). When a purge answers
   `"rule": "open_items"`, the desktop lists the cloud's ids
   (`GET /rest/v1/<table>?select=id&order=id.asc&limit=1000&id=gt.<last>`) and uploads, as they
   are (same `client_updated_at`), every row it holds that the cloud lacks and that is either an
   open item or connected to a row that is in the cloud. So a late payment on a settled bill brings
   back the bill's orders and earlier advices, and every device shows the right balance. A
   tombstone still wins. Phones receive them through the normal delta pull.

### Pull watermarks

After a round that pulled every order table and the tombstones, each device reports how far it
has read, at most once every 6 hours:
```
POST /rest/v1/rpc/ota_report_pull
{"p_device": "<random uuid per installation and data set>", "p_through": "<oldest cursor − 60 s>"}
```
It answers `{"expired": true}` when that device had not reported for over 60 days: groups settled
meanwhile may have left the cloud before it saw them, so it should say so and offer the history
import below. Device rows (`ota_sync_devices`, `test_ota_sync_devices`) are reachable only through
this RPC and are dropped after 400 days of silence. A device silent for 60 days no longer holds
purges.

### History transfer (no cloud)

The desktop's *Send history to a phone* writes every order, bill, link, advice and line of the
data set in use to an encrypted file (`.otah`: gzip JSON, kind `ota-history`, v1, encrypted with a
20-character code shown once). The phone's *Import history from laptop* inserts only records it
lacks (never over a local edit or a queued delete) and refuses a file from the other data set.
Nothing goes through Supabase.

Run steps 1–3 every time the desktop connects, and on a timer while it runs.

### Freeing space

The 7-day wait is fixed (an older app that still sends `retention_days` is accepted, but the value
stays 7). To free space, run steps 1–3 straight away. Postgres reuses the freed space automatically;
the reported database size may only drop after autovacuum.

### Late edits and late bills

- A phone may edit or delete a record that has already been purged from the cloud. An edit is
  sent again with base revision 0, which re-creates it (no conflict: there is no tombstone); the
  admin's laptop then uploads the rest of its group (step 4). A delete of a purged record goes
  through `ota_delete_rows`, which writes a tombstone, so every device that still has it deletes it.
- A link or advice line whose order, bill or advice hasn't reached a phone yet is kept by id and
  read again by id on later rounds (for up to 30 days).
- Bills often arrive weeks after the order. Phones upload the link and the bill (a bill is
  re-uploaded every time it is attached), even when the order has already left the cloud. That
  is why `order_bills` has no foreign keys. The desktop joins them by id because it holds every order.
- Payments arrive later still. A phone re-uploads a paid bill with every advice line that
  points at it, so the desktop can always resolve `advice_lines.bill_id`, even after the bill
  and its orders have left the cloud.
- A purge never deletes anything on a phone. Purged rows just stop appearing in pulls, and no
  tombstones are created for them. Phones keep every row they ever pulled. A new, reset or
  long-offline phone sees only what is still in the cloud (open items and recent settled groups);
  older history comes from the laptop's history file.
- Orders that are never billed (for example cancelled ones) stay in the cloud until deleted.

## Storage monitoring

`POST /rest/v1/rpc/ota_cloud_status` with `{}` returns
`{"used_bytes", "limit_mb", "warn_percent", "retention_days" (always 7), "gst_percent", "percent"}`, where `used_bytes` comes
from `pg_database_size`. Phones call it on every sync. When `percent >= warn_percent` they show a
notification and a banner saying to open the desktop app and archive orders. The desktop should
do the same and offer to run clean-up.

Supabase Free plan limits:

- **500 MB database size quota.** This is the `storage_limit_mb` default. Going over it can get the
  project restricted, with requests failing with HTTP 402.
- **2 GB disk.** It turns **read-only at 95 %**; writes then fail with Postgres error `25006`.
- The 1 GB in the plan is file storage, which this app doesn't use.

When a write fails with 402, `25006` or `53100`, keep the change locally as pending and retry
later. Never drop it.

## Size guide

An order takes about 1 KB including one bill and its link (row data plus indexes). Items are
stored as compact JSON, and no PDFs are stored. A payment advice with two lines is under 1 KB. With about 450 MB usable, the cloud could hold
roughly 400 000 orders. Keeping open items plus 30 days of settled ones, it typically holds 10–30 MB.

## Item units

Order and bill item arrays may carry a fifth element: the quantity's unit as a one-letter code.

| Code | Unit |
|------|------|
| `M` | Mtr |
| `T` | Than |
| `P` | Pcs |
| `S` | Set |
| `B` | Bale |

- Items saved before units existed have only four elements: show their quantity text exactly as typed (it may already contain a unit, e.g. `"20m"` or `"5 kg"`).
- The phone splits such a trailing unit (`"100 mtr"` → `"100"` + `M`) only when the order is opened for editing, so old rows are rewritten only if they are edited and saved.
- Quantities are text; with a unit they are plain numbers (decimals allowed).
- Print as `"{qty} {unit label}"`. Any quantity total is per unit (e.g. `250 Mtr + 10 Than`); units are never added together.
- No SQL change: `items` is already `jsonb`.

## Desktop database

The desktop keeps every row in its own PostgreSQL (Flyway migrations in
`desktop/src/main/resources/db`). `V2__bill_lines_claims_parties.sql` adds the bill items and
parties and the claim columns, and resets the bill and advice-line pull cursors so the next sync
pulls those columns for rows it already had.

### Sync health check

Each phone and desktop compares its own orders, bills, payment advices, their links and lines,
and catalog with the signed-in cloud data set about once a month. Sync status also runs the
check on demand and shows the last local report. The check pages through identities and revision
stamps (client edit timestamps for the catalog); only missing rows need a full download.

The check never deletes a row or overwrites a version difference. Missing local copies are
inserted only if still absent, with no pending deletion. A missing open order, bill, advice or
related row can be restored to the cloud using the existing compare-and-write RPC with base
revision zero, which rejects a concurrent insert or tombstone. Catalog entries missing in the
cloud are reported because they do not have that guard. Only a laptop that archives (an admin's,
or the test login's) restores order records missing from the cloud; phones and other laptops
report them as "not in cloud" and upload nothing, because a copy that missed a later payment must
not bring a settled bill back as unpaid. Settled rows with an archive receipt are expected to
leave the cloud. The check changes no sync cursor or cloud schema.

### Updating the desktop app

From 1.3.0 the app updates itself from GitHub Releases. See the README for the details. The parts
that matter for data safety are:

- Before the installer runs, the app syncs, so pending rows are pushed when it is online. Offline,
  `sync_pending` rows stay in the local database untouched and upload after the restart.
  - Orders and advices still waiting for a FY number keep an empty number.
  - The cloud RPC numbers each one exactly once, on the first sync that reaches it.
  - The update never allocates numbers itself.
- The app then stops PostgreSQL and backs up `pgdata` as a zip to `%LOCALAPPDATA%\OTA Business Data\backups`
  (`~/Library/Application Support/OTA Business Data/backups` on a Mac).
- Windows runs the MSI. A Mac (1.5.0+) mounts the DMG read-only after the app exits, copies the new
  `OTA Business.app` beside the installed one, swaps the two with renames (putting the old one back if
  that fails), and reopens the app. The data folder is outside the bundle on both systems.
- On the first start of a new version, local migrations run in a single transaction. A failure rolls
  everything back and blocks startup, and the message names the backup.
- Migrations that force a re-pull (V2 nulls `server_updated_at` and clears the `cursor.*` keys)
  re-apply cloud rows by `insert … on conflict (id)`. Rows are matched by id, so a re-pull never
  adds rows.
- `app-version.properties` in the data folder records the last version and schema that opened
  the data. An older app refuses to open it.

## Local-only accounts (desktop 1.4.0)

The Accounts section's tables are on the laptop only (real books in `public`, the test account's in `ota_test`). They have no cloud tables, columns or migrations, and neither app pushes or pulls them.

- `V4__accounts.sql` adds `acc_accounts`, `acc_vouchers`, `acc_voucher_lines` and `acc_audit` to the local database.
- Archive/purge never touches them. They are inside `pgdata`, so every update backup includes them.
- Commission vouchers come from bills. Each one has its bill's id in `source_bill_id`, which a unique index limits to one voucher per bill, ever.
  - Reconciling after every sync and bill edit is idempotent. It rewrites a voucher only when the bill's amount, date, supplier or the supplier's % changed, and it deletes the voucher when the bill is deleted.
  - A pulled bill (phone or desktop) is posted the same way as one entered here.
- A party ledger is matched to bills by its normalised name (case and spacing ignored).

## Local-only Home features

Weather, the roaming cat, and to-dos/reminders never sync, and they have no cloud tables or columns.

- Weather comes from Open-Meteo (`api.open-meteo.com` forecast and `geocoding-api.open-meteo.com` city search), needs no key, and refreshes at most every 30 minutes.
- The phone uses its coarse location, or falls back to a fixed city. Its settings and cache are kept in SharedPreferences.
- The desktop uses a fixed city, or an approximate IP location from `get.geojs.io`, then `ipwho.is` (cached for 12 hours). Its settings and cache are kept in the local `kv` table.
