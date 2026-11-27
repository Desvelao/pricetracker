# AGENTS.md

Guidance for AI coding agents working in this repository. `README.md` is for humans; `PLAN.md` is the original plan.
Phases 0 to 5 are implemented (5 = the sync server and the `sync` app flavour); phase 6 is not.
A web UI for the sync server is planned but not built: see `SERVER_UI_PLAN.md`.

## What this is

A native, offline-first Android price tracker (Kotlin, Compose, Material 3): products and stores, append-only dated
price records, a headline (lowest current) price per product, history chart, shopping lists with best-split and
single-store totals, a two-store plan, shopping mode, favourites, tags, barcodes (ML Kit scanner), product photos,
stale-price review, unit prices, CSV export, receipt scanning (photo or PDF, on-device text recognition) with a
mandatory review screen, a spending history by month and store, ZIP backup (data and photos) with replace and merge import, a duplicate-product
merge tool, search, filters and bulk actions on lists and products, and optional sync with a self-hosted server (`server/`, Ktor + PostgreSQL) in the `sync` flavour.

## Hard constraints (do not break)

1. **The `offline` flavour (default) has no `INTERNET` permission, no network code, and no analytics, ads or remote
   config.** The app has two flavours with one applicationId: `offline` and `sync`. Only `sync` (source set
   `android/app/src/sync`) declares `INTERNET`, and it talks only to the server address the user types in Settings;
   nothing is sent before sync is set up. The only other permission the user sees is `CAMERA`, asked on first use. ML Kit's
   bundled barcode library declares `INTERNET` through the manifest merge; `android/app/src/offline/AndroidManifest.xml`
   removes it with `tools:node="remove"`. Check **both** merged manifests
   (`android/app/build/intermediates/merged_manifests/{offlineDebug,syncDebug}/.../AndroidManifest.xml`) after any dependency
   change: offline must have no `INTERNET`. The sync flavour also gets WorkManager's wake-lock, boot and foreground-service
   permissions. No network code may go in `src/main`, `core/` or the `offline` source set (`core/data` only holds the
   outbox, triggers and merge rules, no HTTP). Release builds are HTTPS only; plain HTTP to `10.0.2.2`/`localhost` exists only
   in `src/syncDebug`.
2. **Docker-only toolchain.** Never ask the user to install Java, Gradle or the SDK. Everything runs through
   `docker compose run --rm dev ...` (or `make`).
3. **Native only.** No cross-platform framework, no WebView.
4. **Never commit secrets:** `*.jks` and `keystore.properties` are git-ignored. Commit or push only
   when asked.
5. **Changelog.** Every user-visible change adds a line under `[Unreleased]` in `CHANGELOG.md`. When a release is
   tagged, its entries move to a `## [x.y.z] - date` heading and `[Unreleased]` starts empty. The release workflow
   builds on GitHub's runner, not in Docker; the Docker-only rule is about the user's host.
6. **Data safety.** Any schema change needs a version bump and a real `Migration`. Never use destructive migration.
   The exported schema in `android/core/data/schemas/` is committed. (History was squashed to v1 on 2026-11-14.)

## Commands

```bash
make image                       # once, and after Dockerfile changes
make check                       # the standard check: unit tests (both flavours) and lint
docker compose run --rm dev ./gradlew assembleDebug   # also part of "done" (make build)
make dev                         # both dev APKs into dist/ (dev-offline / dev-sync for one): id <APP_ID>.dev, name "<APP_NAME> Dev",
                                 # versionName <version>-YYYYMMDDHHmm, versionCode yyMMddHH; debug only
make install-dev                 # needs a device (adb connect) or emulator; install-dev-sync / install too
make release                     # signed APKs and AABs; needs android/keystore.properties
make check-manifests             # after dependency changes
docker compose run --rm server-dev ./gradlew test        # sync server tests (make server-test; make stack-test uses PostgreSQL)
```

`RUN` defaults to the Docker wrapper; the release workflow calls `make check RUN=`, `make check-manifests RUN=` and
`make release RUN=`. Keep the Makefile and `.github/workflows/release.yml` in sync.

A change is done when tests pass, `lint` reports **0 errors** and the debug builds still build. `testDebugUnitTest` alone skips the app module (it has flavours), so name
`testOfflineDebugUnitTest testSyncDebugUnitTest` too. The docker-compose volume `gradle-cache` is shared
with the brain-training and habit-tracker projects (external volume `brain-training-androind_gradle-cache`).

## Layout

The repo has two parts: `android/` (the app, its own Gradle build and Docker toolchain; every `./gradlew` command runs
there through the `dev` service, `app.properties` and `keystore.properties` live there) and `server/` (sync server,
Phase 5). Paths below are relative to `android/`.

```
core/domain/  pure Kotlin/JVM: models, PriceResolver (current/headline/stale/unit price), ListCalculator (totals and
              `bestWithMaxStores`), CsvExporter, Money, SpendingCalculator, and `receipt/` (LineRebuilder, ReceiptParser,
              AliasMatcher, ReceiptDraft). JUnit; receipt fixtures are text files in `src/test/resources/receipts/`.
core/data/    Room (entities, DAOs, AppDatabase v7, MIGRATION_1_2 / 2_3 / 3_4 / 4_5 / 5_6 / 6_7), repositories, PhotoStore, ReceiptImageStore, DataStore
              settings, backup, `sync/` (SyncRepository: outbox, cursor, apply pulled rows; no network), ProductMerger.
app/          Hilt, navigation, PriceBook (Snapshot of all derived prices), screens + ViewModels, theme.
              `src/offline` (stubs, INTERNET removed), `src/sync` (HTTP client, SyncEngine, WorkManager, Settings > Sync UI),
              `src/syncDebug` (cleartext only for the emulator host), `src/testSync` (SyncApiTest).
server/       Ktor + PostgreSQL sync server (Flyway migrations, `Store.kt` = all SQL, tests on H2 or PostgreSQL). Own Gradle build.
shared/protocol/  the sync wire types (kotlinx.serialization), a Gradle module included by both builds via `../shared/protocol`.
```

## Rules that are easy to get wrong

- **Sync (Phase 5).** Local DB stays the source of truth. SQLite triggers (`AppDatabase.createSyncTriggers`) copy every
  INSERT/UPDATE of a synced table into `sync_outbox` while `sync_state.enabled = 1` and `applying = 0`, so repositories never
  know about sync. Soft delete is an UPDATE, so deletes sync. `SyncRepository.apply` sets `applying = 1` while writing
  pulled rows so they are not pushed back. **Any code that edits a synced row must set a new `updatedAt`**, or the server
  (and `apply`) ignore it. Rules everywhere (server `Store.push`, `SyncRepository.apply`, backup merge): later `updatedAt`
  wins, equal timestamps: delete wins. `clearAllTables` wipes `sync_state`, so `importReplace` saves and restores it, and the
  UI hides Replace-import while syncing. A phone syncs its one dataset with one space at a time (switching space re-queues
  everything); there is no per-row space tag. Sync rows are the backup `B*` DTOs as JSON, so new columns need defaults.
  Price attribution (`recordedBy`, `deviceName`) is stamped at first push. Photos sync through separate endpoints; receipt
  photos never sync. Triggers are not in Room's schema JSON: a new synced table needs a trigger entry in `SYNC_TABLES`, a
  `queueX` DAO query, a `SyncRows` mapper, a case in `SyncRepository.apply`, and the table name in `Protocol.TABLES`.
- **Server** never trusts the client: `Store.validate` checks table, id, size, time, price; spaces are 404 to non-members; invite
  codes and tokens are stored hashed. Do not log request bodies. Run its tests on PostgreSQL too (`make stack-test`) when changing SQL.
- **Receipt parsers** (`ParserConfig`, `ParserTemplate`, `ParserMatcher` in `core/domain/.../receipt/ParserConfig.kt`; table
  `receipt_parser`, sync table `parser`, backup v4 `parsers`, `Store.parserId`). `ReceiptParser.parse(lines, today, config)`:
  the default config is the generic parser, so every existing fixture still defines generic behaviour. A config adds item
  window markers, quantity/price layout, decimal mark, date order, extra ignore/total/discount words and optional regexes
  (item needs named groups `name` and `total`; `qty`, `unit` optional). Friendly and Advanced are one config (`mode` only picks
  the editor tab); a regex replaces its built-in step only when valid. **User regexes are untrusted** (backup, sync): they go
  through `SafeRegex` (length cap, 40 ms budget per regex per parse, then skipped; `ParsedReceipt.timedOut`). The editor
  tests against `ReceiptSample` (recognised lines kept in memory), so a receipt is read once and every edit re-parses
  those lines. Scan flow: store recognised (alias match, or a parser's `storeMatch` text) -> that store's parser (else
  generic); no store and parsers exist -> `ParserMatcher.evaluateAll` and the choose-a-parser screen
  (`ReceiptSession.evaluations`); "use for this store" is applied when the receipt is saved. Deleting a parser clears
  `parserId` on its stores with new `updatedAt`. `CatalogRepository.saveStore` keeps the stored `parserId`; set it with
  `ParserRepository.assign`.
- **Duplicate products** (`ProductMerger`, `DuplicateFinder`): merging moves rows to the kept product with new `updatedAt`
  and soft-deletes the duplicate; it works offline too. Detection is by shared barcode only.

- **Products priced per unit of measure** (`Product.pricedPerUnit`, `product.pricedPerUnit`; size 1 and any free-text `packUnit`:
  kg, L, m, dozen...; a price record is the price of ONE such unit, no unit conversion). A list item of such a product has
  `ListItem.amount` (estimated amount in that unit, `list_item.amount`, starts at 1.0 when added); `ListItem.costOf(cents)` =
  price x amount, and `ListResult.estimated` makes the UI show "≈" on totals. Shopping mode asks for the amount and the till
  total (`ShoppingViewModel.confirmWeighed`): the price per unit is total / amount, the purchase line's quantity is the real
  amount, and a price record is saved if the price changed. Receipt weighed lines are always kg or l and are not converted to
  another unit. `ui/Amounts.kt` has `unitLabel`, `parseAmount`, `formatAmount`, `AmountDialog`. Backup v5 and sync carry both
  fields (defaults keep old files valid). Migration 4->5 flags existing kg/l size-1 products and gives their list items an amount.
- **Price records are append-only.** A new price is a new row; `PriceRepository.correct` edits one record and
  `delete` soft-deletes one. Current price = latest active record per (product, store); an expired offer is skipped
  so the previous regular price applies. All of it is in `PriceResolver`; screens read it through `Snapshot`.
- **Every row has a UUID id, `createdAt`, `updatedAt`, `deletedAt` (UTC epoch millis).** Deletes are soft. There are
  deliberately **no foreign keys**: soft delete and out-of-order merge must never cascade. Price queries join to live
  products and stores, so deleting a product or store hides its records.
- **Use `@Upsert`, never `REPLACE`** (REPLACE deletes the row first).
- **Money is whole cents plus a currency code**; one currency per installation. Format and parse through `Money` with
  the Compose configuration locale (`currentLocale()`), never `Locale.getDefault()` (lint flags it).
- **Shopping list totals** (never affected by list search or filters) are `ListCalculator.calculate`, a pure function. A store is "complete" when it prices every
  item that is priced somewhere; unpriced items are listed and excluded from all totals; partial stores are never
  ranked as the cheapest single store.
- **Backup classes ARE the file format** (`BackupFile`). The file (version 6, `exportZip`) is a ZIP: `backup.json`
  (`photos` empty), `photos/<productId>.jpg` and, if chosen at export, `receipts/<purchaseId>.jpg`. `open` also reads the
  older plain-JSON files (Base64 photos); `export()` still writes that form for tests. `backup.json` or a JSON file is
  capped at 32 MB, each image entry has its own cap, and entry names are only looked up by the ids of kept rows, never
  used as paths. New fields need defaults. Imports are untrusted:
  `BackupRepository.parse` drops dangling and invalid rows. Merge matches by UUID, later `updatedAt` wins, so a delete
  beats an older edit.
- **List grouping, search and filters**: `Settings.listGroupMode` (a `GroupMode`: NONE / CATEGORY / TAG / STORE, DataStore key
  `list_group_mode`; the old `group_by_category` boolean is only read when the new key is unset, see
  `resolveListGroupMode`). `ui/Grouping.kt` has `groupedByCategory`, `groupedByTag` and `groupedBy(mode, ...)`; a product
  with several tags is listed under **each** tag, so lazy-list keys must include the group (`"$group/$id"`). The list
  screen's search and filters (`ListFilters`: query, category, tag, status) are display only and applied after entries are
  paired with their `ListLine`s (`visiblePairs`, because `result.lines` covers only active entries); totals, the two-store
  plan and Start shopping always use the whole list. Shopping mode follows the grouping mode (STORE counts as none there) but has no filters; in tag mode it lists a product once, under its first tag (`groupedBy(..., eachTag = false)`), so its rows match the "n of m" counter.
- **After a trip** (`AfterTrip` KEEP "Recurrent" / SKIP / DELETE; `shopping_list.afterTripOverride`, null by default). The
  mode of a trip is the `FinishTripDialog` choice (that trip only), else the list's own (`ListInfo.afterTripOverride`),
  else `Settings.defaultAfterTrip`; read it through `ListInfo.afterTrip(default)`. The old column `afterTrip` is never
  read, only written (override or SKIP) for older app versions. Only Finish in shopping mode or "End shopping" on the
  banner completes a trip. Both apply that mode at once, with no dialog; only the ⋮ menu beside them (`FinishMenu`, shown
  when something is ticked) opens `FinishTripDialog` to use another mode for that trip. `ListRepository.completeTrip`
  changes only ticked, not skipped items, and **first detaches their purchase
  lines** (`sourceRef = null`): lines are found by list item id, so a reused item would otherwise move or remove an earlier
  trip's spending. Adding a product whose item is skipped includes it again, quantity unchanged.
- **Search, filters and sorting.** Every search box matches through `TextSearch` (`core/domain`: ignores case and
  accents, every word must match; products by name, brand or barcode) and every alphabetical order is `nameOrder(locale)`
  (screens use `rememberNameOrder()`; ViewModels get the locale through `setLocale`). Pure filtering and sorting is in
  `SearchFilters.kt` (lists, products, stores, store detail, purchases). The chosen sort of each screen is saved
  (`Settings.sorts`, `SortKey`; new products default to name); queries and filters are not saved. Filter menus offer
  only values present in the data, tick the current option (`FilterMenu(current = ...)`), and screens with filters show
  `ClearFiltersChip`, which keeps the sort. A bulk action reaches only visible rows (`selected` is intersected with
  them). Product pickers are in `ProductPickers.kt`.
- **Bulk actions** use long-press selection (`combinedClickable`, `SelectionBar` in `ui/Filters.kt`, selection state in the
  ViewModels, back press leaves selection). Lists: `ListRepository.setDisabled(ids, ...)` and `removeItems(ids)` (one
  `UPDATE ... IN (:ids)`, chunked by `BULK_CHUNK` = 500; skipping also unticks, and the ViewModel removes the shopping line
  of each ticked entry; delete removes only the list item). Products: `ProductBulkEditor` (like `ProductMerger`, takes the
  `AppDatabase`, one transaction) with `editTags(ids, add, remove)` (same revive / soft-delete diff as `saveProduct`),
  `setCategory`, `delete` (soft, no cascade) and `affectedRecords`. Every changed row gets a new `updatedAt` so sync sees it.
  `TagEditor` (tags input with suggestions) is shared by the product form and the bulk tag dialog.
  Price records: `PriceBulkEditor` (delete, offer flag, date, store, "still correct"; a store move writes a copy under a
  new id and soft-deletes the old row). Purchases: `PurchaseRepository.deleteAll(ids, deletePrices)` (the caller deletes
  receipt photos; a price a remaining line uses is kept) and `setStore` / `setDate`, which run `update` per purchase.
  The newer screens (product detail, Spending, purchase edit, stale review) keep selection in `SelectionState`
  (`ui/Filters.kt`); purchase edit selects by line index, so any draft change ends the selection.
- **Tags and barcodes follow the same pattern**: own tables with soft delete and no foreign keys.
  `CatalogRepository.saveProduct` takes the *full* desired tag and barcode sets and diffs them (removed rows are
  soft-deleted, a returning value revives its old row). Tags are trimmed and lower-case. A barcode belongs to one
  product: saving or `addBarcode` moves it from any other product. `saveProduct` does not touch the photo.
- **Photos** are `filesDir/photos/<productId>.jpg`, scaled to 480 px, JPEG q70, by `PhotoStore`; the product row only
  stores `photoUpdatedAt` (the UI cache key). Product ids from backups become file names, so `PhotoStore` accepts only
  `[A-Za-z0-9_-]{1,64}` and caps restored photos at 300 KB. No image library (UI decodes to `ImageBitmap`).
- **Backup version 2** adds favourite, photo timestamp, tags and photos (Base64). v1 files must still parse
  (`Phase3DataTest.version1BackupStillParsesAndImports`). Merge restores a photo only when the file's product row
  won; a row claiming a photo that did not arrive is set back to "no photo".
- **Stale review** lists current prices older than the threshold (`PriceResolver.staleEntries`). "Still correct"
  appends a new record with source `review`; it never edits the old one.
- **Unit price** uses the record's own pack size when set (`CurrentPrice.packSize`), else the product's. The headline
  stays the lowest *pack* price; the detail screen only offers a unit-price sort.
- **Two-store plan** (`ListCalculator.bestWithMaxStores`): every subset of at most two stores must price all priced
  items; ties prefer fewer stores.
- **Grouping** (`ui/Grouping.kt`, `groupedBy` -> `ItemGroup`; `GroupMenu` and `GroupHeader` in `ui/Filters.kt`):
  list detail uses `Settings.listGroupMode`; Products (none / category / tag / store of the shown price), Store detail
  (none / category / tag) and Stale review (none / store) save their own (`Settings.groups`, `GroupKey`). The sort
  applies inside a group; "No price", then a list's "Skipped", come last. A tag filter shows only that tag's group.
  A list grouped by store shows each store's best-split subtotal from the whole list (`storeSubtotal`), not from the
  filtered rows.
- **CSV** (`CsvExporter`): `.` decimals and ISO dates whatever the locale; text cells starting with `= + - @` get a
  leading `'` so a product name cannot run as a spreadsheet formula.
- **Camera**: `ScannerScreen` (CameraX + ML Kit, bundled model, works offline). Photos use `TakePicture` through the
  `FileProvider` in `res/xml/file_paths.xml`; because CAMERA is declared, it must be granted before launching it.
- **Receipt pipeline** (all pure Kotlin in `core/domain/.../receipt/`, ML Kit only in `app/.../receipt/ReceiptRecognizer`):
  image or PDF page -> ML Kit words with boxes -> `LineRebuilder` (de-skews, joins name and price) -> `ReceiptParser`
  (items, store, date, total) -> `ReceiptDraft` (alias matches, suggestions, decisions) -> review screen ->
  `ReceiptDraft.toSavePlan` -> `PurchaseRepository.saveReceipt` (one transaction). Review is mandatory: nothing is saved
  unreviewed, and `canSave` needs a store and every line matched, new or skipped. The recognised lines
  stay in `ReceiptSession.lines` (memory only); `ScannedTextButton` shows them on the scan, choose-a-parser and review
  screens and in the parser editor's test panel.
- **Aliases** (`receipt_alias`): (store, `AliasMatcher.normalise(receipt text)`) -> product. Learned on every save. Only an
  exact alias key matches automatically; similar names are only suggestions. "n of m lines matched" is the hit rate.
  Aliases are edited on the product screen, the store's "Receipt names" screen (both through `app/.../ReceiptNames.kt`
  and `AliasRepository.save` / `delete`, which keep one live row per (store, key)) and, before saving, per line on the
  review screen (`DraftLine.aliasTexts`; the purchase line label stays the printed text). Editing a saved purchase still
  learns only the line label.
- **A discount never becomes the regular price.** The price record uses the line's gross unit price (unless the user marks
  the line as an offer on the review screen: then it records the net price per unit, `DraftLine.recordCents`); the purchase line
  stores the net amount paid. A weighed line only gets a price record when the product is sold by weight or volume
  (unit kg or l); a new product from a weighed line is created that way. Receipts are marked `source = "receipt"`.
- **Purchases** (`purchase`, `purchase_line`) are spending. A receipt purchase's total is the printed total (or the sum of
  lines when none was read). A ticked shopping list makes one `shopping` purchase per list, store and day, one line per
  list item (idempotent: ticking again updates the line, unticking removes it). To avoid counting a trip twice, the review
  screen offers to replace that day's shopping purchase at the same store, and an identical receipt (store, day, total)
  triggers a duplicate warning. Deleting a purchase keeps the price records made from it. Items ticked before Phase 4 have
  no purchase (no backfill).
- **Receipt photos** are optional (setting "Keep receipt photos", off by default): `filesDir/receipts/<purchaseId>.jpg`,
  1600 px, only for images (never PDFs). They never sync. A backup includes them unless the user unticks
  that at export. Import adds one only where the phone has none (a merge also needs the local purchase's `updatedAt` to
  equal the file's, so a removed photo stays removed) and sets only `photoUpdatedAt` (`setPhotoStamp`), because a new
  `updatedAt` could beat a newer synced edit. Replace erases the phone's receipt photos first. Backup v3 adds purchases, lines and
  aliases; v1 and v2 files still parse.
- **Editing a purchase** (`PurchaseDraft` / `LineAmounts` in `core/domain/PurchaseEdit.kt`, `PurchaseRepository.update`,
  `PurchaseEditScreen`; receipts and shopping trips). `update` takes the loaded draft and the edited one and writes only
  what differs, so synced-in rows survive. The discount is not stored: it is derived (differences within rounding are
  ignored) and kept across quantity and unit edits. Line changes move the total by the same amount. Price history follows:
  removed line -> delete its record; added line or new product -> new record if the quantity is whole or the product is
  priced per unit; new store -> delete and re-add; new unit price or date -> `correct`. Shopping lines have no
  `priceRecordId`, so their record is found by product, store, day, price and source; a record another line stands on is
  never changed or deleted. Added lines have `sourceRef = "manual"` (no alias is learned from them). A hand-edited total
  of a shopping trip is kept by later ticks as an offset from the sum of its lines.
- **Editing quantities.** Saved purchases: `LineQuantity` (`ui/Amounts.kt`) on the edit screen (saved with Save) and on
  the detail view (saved at once, one at a time under a mutex) through `PurchaseDraft.withQuantity`, which refuses a
  quantity too small for the line's discount. Shopping mode: counted items have −/+ and a tappable number; a ticked
  weighed item's amount is tappable. There the unit price stays and no price record changes
  (`updateShoppingQuantity`).
- **Parser rules that are easy to break**: dates and times are blanked before prices are searched ("14.11.26 12.35" is not
  a price); money needs two decimals (weights like 0,742 are not money); a leader of dashes is not a minus sign; "TOTAL
  DESCUENTOS" and "TOTAL IVA" are skipped, never an item or the total; nothing after the total is an item; a future date
  is ignored when `today` is known. Add every misparsed real receipt as a fixture first, then fix the parser.
- **Time comes from the injected `TimeSource`** in repositories; `Snapshot.today` is captured when the data flow emits.
- Shopping mode saves a new record (source "shopping") when the entered price differs from the expected one or the
  expected one is not from today. A one-tap tick keeps the expected price's offer flag and end date; the price panels can
  change them. Today's price with only the offer changed is corrected, not added again (`PriceResolver.onConfirm`).
- **Offers** can be marked on Add price, receipt review (per line) and shopping mode; only the price record carries the
  flag. Purchase editing keeps it (`PurchaseRepository.syncPrice`).
- AGP 9 has built-in Kotlin: do not apply `org.jetbrains.kotlin.android`. `compileSdk`/`targetSdk` are 37, `minSdk` 26,
  so APIs above 26 (for example `InputStream.readNBytes`) fail lint.
- Keep `surfaceVariant` different from the surface containers in `ui/Theme.kt`.

## Testing notes

- Robolectric 4.17 cannot run SDK 37 on Java 17: tests are pinned with `sdk=35` in each module's
  `src/test/resources/robolectric.properties`. The root `build.gradle.kts` points test JVMs at `$HOME` (`/gradle`).
- After bumping the database version, build once so KSP writes the new schema JSON, then run tests. Each migration has a test in `ParserDataTest` (`migration1To2`, `2To3`, `3To4`, `4To5`, `5To6`, `6To7`, and
  `fullMigrationChainFromV1...`, which also checks the outbox triggers survive); `MigrationTestHelper` reads `android/core/data/schemas/`
  (committed: 1.json to 7.json). Add a test with every new migration.
- An in-memory test database has no sync_state row or outbox triggers unless the builder adds `.addCallback(AppDatabase.CALLBACK)`
  (see `BulkEditTest`); add it when a test checks what is queued for sync.
- `Phase3DataTest` uses `@GraphicsMode(NATIVE)` so `BitmapFactory` really decodes or rejects bytes; Robolectric's
  default fake accepts anything.
- Testing recognition on the emulator: render a receipt image on the host (PIL is installed), `adb push` it to
  `/sdcard/Pictures` and broadcast `MEDIA_SCANNER_SCAN_FILE`, then use "Choose an image". A PDF goes in `/sdcard/Download`
  and is picked with "Import a PDF". The emulator camera has no receipt to photograph, and accuracy on real paper
  receipts is only known from real receipts.
- Emulator checks: moving the clock needs `adb root`, `settings put global auto_time 0`, then
  `date MMDDhhmmYYYY.ss`. Restore `auto_time 1` afterwards, and delete any record you made while the clock was
  moved (it keeps its future date). `adb exec-out screencap` output can start with the `date` text; strip it.

## App parameters

`APP_NAME`, `APP_ID`, `APP_URL` (shown in Settings > About; blank hides it), `APP_VERSION_NAME`, `APP_VERSION_CODE`
come from, in order: a `-P` Gradle property, an environment variable, the tracked `android/app.properties` (holds
`APP_NAME`, `APP_ID`, `APP_URL` only; the versions are set by the release workflow, and by the Makefile's debug dev and
install targets), then the default in `android/app/build.gradle.kts`. Signing uses `SIGNING_KEYSTORE`,
`SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD` or `keystore.properties`. Release version codes
are `major*10000 + minor*100 + patch`; builds made before 2026-11-28 used `20261114`, so they cannot be updated in place.
