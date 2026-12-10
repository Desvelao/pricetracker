# AGENTS.md

Guidance for AI coding agents working in this repository. `README.md` is for humans.
Phases 0 to 5 are implemented (5 = the sync server and the `sync` app flavour); phase 6 is not.
Sync runs on synckit (`docs/synckit-app.md`): the server (synckit-server, with synckit's admin web UI, which supersedes
`SERVER_UI_PLAN.md`), the `sync` flavour (synckit-android) and sharing (household spaces, price feeds) are done.

## What this is

A native, offline-first Android price tracker (Kotlin, Compose, Material 3): products and stores, append-only dated
price records, a headline (lowest current) price per product, history chart, shopping lists with best-split and
single-store totals, a two-store plan, shopping mode, favourites, tags, barcodes (ML Kit scanner), product photos,
stale-price review, unit prices, CSV export, receipt scanning (photo or PDF, on-device text recognition) with a
mandatory review screen, a spending history by month and store, ZIP backup (data and photos) with replace and merge import, a duplicate-product
merge tool, search, filters and bulk actions on lists and products, and optional sync with a self-hosted server (`server/`, on synckit-server + PostgreSQL) in the `sync` flavour.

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
   trigger queue and the payload codec, no HTTP); only `src/sync` may use synckit-android (`check-manifests.sh` checks). Release builds are HTTPS only; plain HTTP to `10.0.2.2`/`localhost` exists only
   in `src/syncDebug`.
2. **Docker-only toolchain.** Never ask the user to install Java, Gradle or the SDK. Everything runs through
   `docker compose run --rm dev ...` (or `make`).
3. **Native only.** No cross-platform framework, no WebView.
4. **Never commit secrets:** `*.jks` and `keystore.properties` are git-ignored. Commit or push only
   when asked.
5. **Changelog.** Every user-visible change adds a line under `[Unreleased]` in `CHANGELOG.md`. When a release is
   tagged, its entries move to a `## [x.y.z] - date` heading and `[Unreleased]` starts empty. Inside each of Added /
   Changed / Fixed, group entries under `#### Both builds`, `#### Sync build` and `#### Sync server` (no "Sync build:"
   prefixes); one build per entry, so split a change that touches several. A change or fix to a feature that is itself
   still under `[Unreleased]` is folded into that feature's entry, not listed again. The release workflow
   builds on GitHub's runner, not in Docker; the Docker-only rule is about the user's host.
6. **Data safety.** Any schema change needs a version bump and a real `Migration`. Never use destructive migration.
   The exported schema in `android/core/data/schemas/` is committed. (History was squashed to v1 on 2026-11-14.)
   **Until the next release:** v0.1.0 shipped schema v7, and the release must upgrade it with one migration. Any further
   Room change goes into `MIGRATION_7_8` (keep `version = 8`, rebuild so KSP rewrites `8.json`, extend
   `ParserDataTest.migration7To8...`); never add v9 before the release. The sync flavour's raw `pt_*` tables did not exist
   in v0.1.0, so change their `CREATE TABLE` in `SyncMeta` directly. Remove this note when the release is tagged.

## Sync (synckit)
This app syncs through synckit, used from the sibling checkout `../synckit` (composite build, mounted at
/synckit in containers). Its integration spec is `docs/synckit-app.md`; the synckit commit it is
integrated with is in `synckit.integration`. Use the `synckit` skill (`/synckit <stage>`) for sync work.
Before changing sync code, run `/synckit update`. Never copy synckit code into this repo or edit
../synckit unless asked: report what synckit is missing instead.

## Commands

```bash
make image                       # once, and after Dockerfile changes
make check                       # the standard check: unit tests (both flavours) and lint
docker compose run --rm dev ./gradlew assembleDebug   # also part of "done" (make build)
make dev                         # both dev APKs into dist/ (dev-offline / dev-sync for one): id <APP_ID>.dev.<flavour>, name "<APP_NAME> Dev <Flavour>" (both install together),
                                 # versionName <version>-YYYYMMDDHHmm, versionCode yyMMddHH; debug only
make install-dev                 # needs a device (adb connect) or emulator; install-dev-sync / install too
make release                     # signed APKs and AABs; needs android/keystore.properties
make check-manifests             # after dependency changes
make server-test                 # sync server tests on a throwaway PostgreSQL (test-db service); needs ../synckit
make server-dev                  # run the server from source on :8080, open sign-up; make conformance runs synckit's suite on it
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
core/data/    Room (entities, DAOs, AppDatabase v8, MIGRATION_1_2 / 2_3 / 3_4 / 4_5 / 5_6 / 6_7 / 7_8), repositories, PhotoStore, ReceiptImageStore, DataStore
              settings, backup, `sync/` (SyncRepository: the trigger queue; SyncCodec: rows <-> payloads; no network),
              ProductMerger.
app/          Hilt, navigation, PriceBook (Snapshot of all derived prices), screens + ViewModels, theme.
              `src/offline` (stubs, INTERNET removed, queue off), `src/sync` (synckit-android: `SyncModule`,
              `sync/` = SyncController, OutboxDrain, TableAdapter, SyncMeta; Settings > Sync UI), `src/syncDebug` (cleartext
              only for the emulator host), `src/testSync` (SyncAdapterTest; SyncEndToEndTest, skipped unless SYNC_E2E_URL).
server/       sync server on synckit-server (composite build of ../synckit): `PriceTrackerApp.kt` (types, merges, hooks, admin
              page, routes), `Validation.kt`, `PriceIndex.kt` (`price_index` app table, Flyway `db/pricetracker`), `Routes.kt`,
              `WebUi.kt` + `src/main/resources/pricetracker-web/` (the users' web app at /web/: plain JS modules, no build,
              only synckit's API; strict CSP, so no inline styles or scripts; DOM built with `h()`, never innerHTML).
              Branding (`branding { }`: name, `pricetracker-branding/logo.svg`, `BuildInfo.VERSION` = APP_VERSION_NAME at
              build time) applies to /admin/, /account/ and /web/.
              Own Gradle build; tests need PostgreSQL (`make server-test`).
```

## Rules that are easy to get wrong

- **Several servers (sync flavour; `docs/synckit-app.md` "Several servers").** synckit-android connections: accounts
  and public-feed-only ones. Each record syncs with one server: its `pt_sync_meta.server_id`, else its parent's, else the
  *home* connection (`pt_server.sync_mine`, at most one; none: own data stays local). Every `pt_*` row has `server_id`;
  `TableAdapter` implements synckit's server-aware methods and must never touch another server's rows. Pass `server` to
  `Outbox.record`; read per-connection state through `SyncController` (`servers`, `statusOf`, `usage(id)`).
- **Sync (synckit; details in `docs/synckit-app.md`).** Local DB stays the source of truth. SQLite triggers
  (`AppDatabase.createSyncTriggers`) copy every INSERT/UPDATE of a synced table into `sync_outbox` (type, id) while
  `sync_state.enabled = 1` and `applying = 0`, so repositories never know about sync; soft delete is an UPDATE, so deletes
  sync. Only the sync flavour enables it. Its `OutboxDrain` turns queued rows into synckit outbox entries: the payload is the
  backup `B*` row as JSON (`SyncCodec`; new columns need defaults), only fields that differ from `pt_sync_meta.shadow` (what
  the server last had) are sent, in the row's space, else its parent's (price/barcode/tag/alias -> product, item -> list,
  purchase_line -> purchase), else the personal space. Nothing drains while signed out; `backfill` queues every row without
  `pt_sync_meta` (first upload). `TableAdapter` writes pulled rows with plain SQL and `applying = 1` so they are not sent back;
  a server delete or a refused change hard-deletes the local row (except `QUOTA_EXCEEDED`: synckit keeps that change
  queued with its local copy and retries it), and leaving a space deletes its rows. The storage quota counts records and
  photos of every space the user owns (a household counts against its creator); Settings > Sync shows "storage full"
  (`SyncStatus.quotaExceeded`) and usage (`SyncController.usage`). **Deleting does not free server space in this app:** a
  soft delete syncs as a `deletedAt` edit, so the record stays live on the server and grows; while full, deletes wait too.
  Only an admin raising the quota (or the default) unblocks a full account. This was decided; don't "fix" it silently. Sync metadata lives in
  the raw tables `pt_sync_meta` / `pt_photo_pending` / `pt_receipt_pending` / `pt_paused_record` / `pt_state` / `pt_space` / `pt_feed_record` / `pt_feed_rule` (sync
  flavour only, not in Room's schema), never in Room
  columns, because code that upserts whole entities would reset it. The server merges per field (later push wins,
  `item.ticked`: true wins); `updatedAt` still matters for backup merge (later wins, equal: delete wins), so **any code that
  edits a synced row must set a new `updatedAt`**. `clearAllTables` wipes `sync_state`, so `importReplace` saves and restores
  it, and the UI hides Replace-import while signed in. The server stamps `recordedBy` on new prices; the drain adds
  `deviceName`. Product photos are the `photo` attachment (uploaded when `photoUpdatedAt` changes, downloaded after a sync);
  receipt photos are the purchase's `receipt` attachment, only while the receipt photos switch is on (off by default):
  `photoUpdatedAt` is not in the payload, so the drain reads it from the
  row, sends a removal only for a photo it had in step (`photo_stamp` set), never uploads over one waiting in
  `pt_receipt_pending`, and `afterSync` writes downloads with the stamp and meta together (nothing is queued back).
  **What this phone syncs** (`sync/SyncScope.kt`, device-local, `pt_state` `sync_scope`, Settings > Sync): groups
  PRODUCTS (product, barcode, tag, product_link), STORES (store, parser), LISTS, PURCHASES (with lines), PRODUCT_PHOTOS,
  RECEIPT_PHOTOS; price and alias need PRODUCTS and STORES, item needs LISTS and PRODUCTS, photos their parent group.
  Off pauses: the drain skips the type (its queue rows are cleared, meta untouched), `TableAdapter` parks pulled records
  and deletes in `pt_paused_record` (`Paused`; synckit has no public re-pull), leaving a space still deletes, moves skip
  paused types. On (`SyncScopeStore.set`): replay the parked records (fields edited here meanwhile, local vs shadow, are
  written back over them), then queue the whole table so the drain sends what changed. Feeds, `feed_rule` and `prefs`
  always sync. Settings that sync: currency, stale days and default after-trip, as one `prefs` record per account (`sync/Prefs.kt`,
  id `prefs_<userId>`, home server's personal space, no Room table; kept in `pt_state`, applied to DataStore after a sync,
  pushed only after the home's first sync, so an account's settings win over a new phone's). Every other setting stays
  on the phone. Sign-out keeps local data but forgets the server state (meta, pending entries). A new synced
  table needs a trigger entry in `SYNC_TABLES` (and its migration calls `createSyncTriggers`), a `SyncCodec` table, and
  an `entity(...)` on the server.
- **Sharing and feeds (sync flavour; `docs/synckit-app.md`).** Households are shared spaces holding the whole catalogue;
  new data stays personal until moved ("Move all my data here", "Share list"). The server moves children with their
  parent and pulls a shared record's references out of the pusher's own personal space (`server/.../Sharing.kt`); the
  phone mirrors that closure (`sync/Sharing.kt`). Feeds: `feed_rule` records (personal space) make the server copy
  matching prices, products, stores and barcodes into the feed space (`server/.../Feeds.kt`, ids `fc_<hash>_<id>`) while
  it is published; synckit's `onSpaceUpdate` hook drops or rebuilds the copies when its visibility changes (rules are
  kept), and `onSpaceDelete` switches its rules off. **An account can own several feeds** (synckit allows any number of
  shared spaces; each feed has its own rules and copies). The phone remembers the feeds it made in `pt_state`
  `own_feed_spaces` (`Feeds.ownIds`: that list, rule feed ids and the old single `my_feed_space`), because a new feed has
  no rule and is unpublished, and would otherwise look like a household. `SyncController`: `myFeeds`, `createFeed`,
  `renameFeed`, `publish(feedId, ...)`, `setRule(feedId, ...)` / `setRules` (bulk product rules). The server rejects a rule whose
  `feedSpaceId` changes. `FeedMembership` (`core/domain`, pure) works out on the phone which products are in which feed
  (an `all` rule, a store rule for a store that prices it, or a product rule; marks and the filter count published feeds only, a feed's own screen lists its rule products even while off); it reaches the main code through
  `SyncGate.feedSetup` (empty offline) for the feed mark, the Feed filter and the bulk "Feeds" action on Products and the
  "Feeds…" entry on product detail. Screens: `FeedsScreens.kt` (list, one feed with its products).
  Records of feed spaces (followed, or this account's own feed) never enter the app's tables: `TableAdapter` routes them
  to `pt_feed_record` by the `pt_space` cache (synckit does not say a space's kind; follow marks the space first).
  `SyncRemoteCatalog` turns them into `RemoteState`; `PriceBook` merges the included ones (`RemoteMatcher`: shared
  barcode, or `product_link`) into `recordsByProduct` / `currentByProduct` at store ids `r:<id>`, so list totals and
  plans count them, while `records`, `stores` and `staleEntries` stay the user's own. Remote records (`r:` ids) are
  read-only everywhere; show store names with `Snapshot.storeName(id)`, never `storeById[id]?.name`, where a price's
  store may be remote. Products has a "Mine | Feeds" switch while signed in (`FeedProducts.kt`: browse feed products,
  `FeedImport.addFromFeed` = a copy without barcodes the user already has, plus an included link; or link). `SyncGate`
  also has `syncing` / `requestSync()` (pull to refresh on Products and Lists; the sync flavour also syncs when the app
  comes to the foreground).
- **Server** never trusts the client: `Validation.kt` checks size, time, price, purchase and line values; synckit handles
  auth, tokens, invites, roles and space access. Do not log request bodies. Server code never copies synckit code and never
  edits `../synckit`: report what synckit lacks. `price_index` is only an index (rebuildable); data stays in synckit's `records`.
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
  plan and Start shopping always use the whole list. Shopping mode follows the grouping mode (STORE counts as none there) but has only a search box (`filterShoppingEntries`, display only: the counter, totals and Finish use the whole list), no filters; in tag mode it lists a product once, under its first tag (`groupedBy(..., eachTag = false)`), so its rows match the "n of m" counter. Its rows are two-line or one-line (`Settings.shoppingRowStyle`, a
  button in shopping mode and Settings); a ticked row is one dimmed line either way.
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
  `SearchFilters.kt` (lists, products, stores, store detail, purchases, a purchase's lines: `filterPurchaseLines`, whose
  `PurchaseLineRow.index` is the line's place in the purchase, which quantity edits use). The chosen sort of each screen is saved
  (`Settings.sorts`, `SortKey`; new products default to name); queries and filters are not saved. Filter menus offer
  only values present in the data, tick the current option (`FilterMenu(current = ...)`), and screens with filters show
  `ClearFiltersChip`, which keeps the sort. A bulk action reaches only visible rows (`selected` is intersected with
  them). Product pickers are in `ProductPickers.kt`. A search box inside a scrolling list (list detail, store detail, purchase detail)
  passes `listState` to `ListSearchField` and sits in `item(key = SEARCH_ITEM_KEY)`, so it scrolls to the top on focus; the
  `LazyColumn` uses `consumeWindowInsets(pad).imePadding()` to end above the keyboard.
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
  1600 px, only for images (never PDFs). They sync only in the sync flavour with the receipt photos switch on (see Sync). A backup includes them unless the user unticks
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
  `7To8`, `fullMigrationChainFromV1...`, which also checks the outbox triggers survive); `MigrationTestHelper` reads `android/core/data/schemas/`
  (committed: 1.json to 8.json). Add a test with every new migration.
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
