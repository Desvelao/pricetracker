# PriceTracker synckit integration spec

<!-- Written by the synckit `spec` stage and confirmed by the user. Later stages (server, android, sharing)
     follow it. Keep it current when decisions change. -->

## App

| | |
| --- | --- |
| App id (`app(id = …)`) | `pricetracker` |
| Payload schema version | 1 (bump with an upcaster when a field is renamed or removed) |
| Server module / Gradle build | `server/` (separate Gradle build), rewritten on `synckit-server`. `shared/protocol` is removed. |
| Android flavors | `offline` (default, no network) and `sync` |
| Existing sync to migrate | None. The Phase 5 server (`server/`, `/v1`, `shared/protocol`) was still under development and never tested in real use, so synckit replaces it outright with no data migration. Its app rules carry over: validation, price attribution, and a product photo going away with its product. |

## Entities

One row per synced type. Type names are permanent. They keep the current table names (`Protocol.TABLES`), so
the Android side needs no renames. Every payload is the backup `B*` DTO as JSON, in camelCase as today,
including `createdAt`, `updatedAt` and `deletedAt`. Every type is `shareable()`. Household spaces share the
whole catalogue, and price feeds are shared spaces.

| Type | Local table | Shareable | Immutable | Merges | Validation | Attachments | Notes |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `product` | `product` | yes | no | per-field LWW | common | `photo` (image/jpeg, ≤300 KB) | Replaces the old `/photos` endpoints |
| `store` | `store` | yes | no | per-field LWW | common | none | `parserId` set via `ParserRepository.assign` |
| `price` | `price_record` | yes | no | per-field LWW | `cents` 1..MAX_CENTS; `recordedOn`, `offerEnd` in ±1e6 days; `currency` 3 letters | none | Append-only by app convention, not enforced by the server (see below). `recordedBy`/`deviceName` stamped on create |
| `barcode` | `barcode` | yes | no | per-field LWW | common | none | |
| `tag` | `product_tag` | yes | no | per-field LWW | common | none | |
| `list` | `shopping_list` | yes | no | per-field LWW | common | none | |
| `item` | `list_item` | yes | no | `ticked`: true wins; `quantity`, `amount`: incoming | common | none | Shared-item snapshot fields, below |
| `purchase` | `purchase` | yes | no | per-field LWW | `totalCents` 0..MAX; `dateEpochDay` in ±1e6 days; `currency` 3 letters | `receipt` (image/jpeg, optional) | Receipt photos are a device-local opt-in, off by default ("Sync receipt photos") |
| `purchase_line` | `purchase_line` | yes | no | per-field LWW | `unitCents`, `lineCents` 0..MAX | none | |
| `alias` | `receipt_alias` | yes | no | per-field LWW | common | none | |
| `parser` | `receipt_parser` | yes | no | per-field LWW | common | none | User regexes stay untrusted (`SafeRegex`) on every device |
| `product_link` | `product_link` (Room v8) | yes (lives in the personal space) | no | per-field LWW | common + ids | none | `localProductId`, `sourceUser`, `remoteProductId` (a feed copy id), `included` |
| `feed_rule` | raw `pt_feed_rule` (sync flavour) | no (personal only) | no | per-field LWW | common + owner/feed checks | none | `feedSpaceId`, `kind` (`all`/`store`/`product`), `targetId` |
| `prefs` | none: `pt_state` keys, applied to DataStore (sync flavour) | no (personal only) | no | per-field LWW | common; `currency` 3 capitals, `staleDays` 1..3650, `defaultAfterTrip` KEEP/SKIP/DELETE | none | One record per account, id `prefs_<userId>`, on the home server: the settings that change what data means |

- **Common validation**, every type, ported from the old `Store.validate`:
  - the payload is at most 64 KB;
  - `updatedAt` is > 0 and no more than 24 h in the future;
  - `deletedAt` is null or > 0.
- **Nothing is immutable.** app-notes marked `price` and `purchase_line` immutable. The user decided against
  it, because the app edits both: `PriceRepository.correct`, `PriceBulkEditor` (offer flag, date, store),
  purchase editing and quantity changes, and soft deletes.
- **Deletes:**
  - A delete stays an ordinary update of the `deletedAt` field, so reviving a tag, barcode or alias (same
    row) keeps working.
  - synckit's `deleted` tombstone is not used.
  - `updatedAt` and `deletedAt` stay in the payload because backup merge needs them.
- **Merges:** synckit's per-field merge, which uses `baseSeq`, replaces "later `updatedAt` wins" for
  sync. Backup merge keeps its `updatedAt` rule. `item.ticked` is the field app-notes calls `checked`. Its
  true-wins merge runs only when both sides changed it since the client's `baseSeq`, so a plain untick
  still syncs.
- **IDs:** existing UUIDv4 ids are kept; synckit's `ID_REGEX` accepts them. New rows get UUIDv7.
- **Price attribution:** a `beforeWrite("price")` hook stamps `recordedBy` (the username) and `deviceName`
  when a price is first created and has none. Every record also carries synckit's `updatedBy`.
- **Shared-item snapshot:**
  - New optional `item` fields: `productName`, `unit`, `lastPriceCents`, `storeName`.
  - `productId` stays as an optional link.
  - Members see the snapshot; the owner's app links it to the full price history.
- **Children moved on share:** `onShare("list")` moves the list's `item` rows (matched by `listId`) into
  the target space.
- **Field renames planned:** none.

## Sharing and feeds

Built in the `sharing` stage.

- **Spaces:** every user has a personal space, which holds all their data. New data stays personal; nothing moves
  by itself.
  - **Households** are shared spaces holding the whole catalogue. Settings > Sync > Shared spaces: create one, join
    with an invite code, members (add by username, remove: owner), invite codes (owner), leave (not the owner; the
    household's data leaves the phone), "Move all my data here" (every personal record moves), and delete (owner: the
    household and its data leave every member's phone).
  - **Sharing a list** (list detail top bar, while signed in) moves the list into a household. List-only spaces and
    item snapshots are not built (decision: households only).
  - **References follow:** the server moves children with their parent (`onShare`: list -> items; product ->
    prices, barcodes, tags, aliases; purchase -> lines) and pulls references of a record in a shared space out of
    **the pusher's own personal space** (`afterWrite`/`onShare`: item -> product; price -> product, store; purchase ->
    store; purchase_line -> product; alias -> product, store). Other people's records are never moved. The phone
    computes the same closure (`Sharing.closure`) so later edits are filed under the new space.
- **Feeds:**
  - **Contents** (open question 1, decided): rules per store, per product, or "all my prices", as synced
    `feed_rule` records in the personal space (server checks: the feed space is a shared space the pusher owns).
  - **Publishing:** the server copies matching prices with their product (name, brand, pack, unit, category), store
    (name) and barcodes into the feed space, under deterministic ids `fc_<8 hex of sha256(feed)>_<original id>`,
    with `sourceId`. Edits and deletes of the originals update the copies; a rule change rebuilds the feed (copies no
    longer wanted are deleted). Visibility: off, members (people added by username, as viewers) or public.
    Turning it off unpublishes the space: synckit's `onSpaceUpdate` hook drops the copies whoever unpublished it (the
    app, another client, the admin UI), and publishing again rebuilds them; the rules are kept. "Delete feed"
    deletes the space (`SyncSettingsController.deleteSpace`); `onSpaceDelete` switches its rules off.
  - **Several feeds:** an account can own any number of feeds (each a shared space with its own name, visibility,
    rules and copies; synckit needs nothing for it). A rule belongs to one feed for life (the server rejects a change of
    `feedSpaceId`). Settings > Sync > Price feeds lists them and opens one: rename, visibility, members, "all my prices",
    stores, and the products in it (product rules, added and removed one by one or in bulk). The phone keeps the ids of
    feeds it created in `pt_state` (`own_feed_spaces`) so a new empty feed is not taken for a household, and works out
    which products are in which feed from the rules (`FeedMembership`): Products shows a feed mark, a Feed filter and a
    bulk "Feeds" action; product detail > "Feeds…" ticks the feeds a product is in. A product shared through an `all`
    or store rule cannot be removed one by one.
  - **Following:** Settings > Sync > Price feeds lists available feeds; follow or unfollow. Followed records are
    kept in `pt_feed_record` (never in the app's tables) and shown read-only. Unfollowing or unpublishing removes them
    (synckit's `deleteSpace`).
- **Discovering:** Products > "Mine | Feeds" lists every followed product (price, store, author). "Add" copies it into
  the user's products (name, brand, pack, unit, category, barcodes no own product has) with an included link; "Link…"
  links an existing product; "Follow feeds" opens the feeds screen. Pull to refresh (Products, Lists) and a sync when
  the app comes to the foreground keep feed prices fresh.
- **Matching remote products:** a shared barcode matches automatically (counted by default); a `product_link`
  (Room table `product_link`, synced, in backups) links any remote product and holds the "include" switch. Product
  detail > "Feed prices…" shows matches, links, unlinks and includes/excludes.
- **When the source disappears:** the link stays and shows "source unavailable"; its prices disappear, and come back
  if the source does.
- **Where included remote prices count:** product history and headline, **and list totals, best split and the
  two-store plan** (decision), at namespaced store ids `r:<copy store id>` named "Store (author)". They never appear in
  the user's own records, stores, stale review, store pickers, CSV, receipts or Spending, and cannot be edited.

## Server extras

- **App tables** (Flyway, `db/pricetracker`): `price_index`. It holds the latest active price per (space,
  product, store), which feeds the cheapest-store stats, followed feeds included. `afterWrite("price")`
  keeps it current.
- **Hooks:**
  - `beforeWrite("price")`: attribution;
  - `afterWrite("price")`: the price index;
  - `onShare("list")`: moves the list's items.
- **Admin UI:** titled "PriceTracker admin". A table page "Price index" with a "Reindex all" page action.
- **App routes:**
  - authenticated `GET /stats/cheapest-store`;
  - authenticated `GET /feeds/prices` (followed feeds' prices for the caller).
- **Web app** (`WebUi.kt`, resources `pricetracker-web/`): static pages at `/web/` (`WEB_UI=false` turns them off),
  same strict CSP as synckit's pages. Users manage products, stores, prices, households and feeds through synckit's
  own API (`/sync/pull`, `/sync/push`, spaces, members, invites, feeds), as a client: edits send only changed fields
  with a new `updatedAt`, deletes are soft, moves are pushes with the new space (the server's sharing hooks bring
  children and references along). It tells feeds from households as the phone does (`Spaces.refresh`). No new
  server API; synckit has no endpoint to list a space's open invite codes, so a new code is shown once.
- **Branding:** `branding { name = "PriceTracker"; version = BuildInfo.VERSION; logo/favicon = pricetracker-branding/logo.svg;
  showPoweredBy = false }`. `BuildInfo.VERSION` is `APP_VERSION_NAME` at build time (`buildInfo` task), else `dev`.
- **Attachments:** `image/jpeg` and `image/png`, `maxSizeMb = 5`.
- **Configuration:**
  - `REGISTRATION=invite`;
  - `PUBLIC_FEEDS_ANONYMOUS=false`;
  - `PUBLIC_URL` is required in production, which is HTTPS only (AGENTS.md hard constraint 1).

## Android extras

(`sharing` stage additions: the space cache `pt_space` (refreshed from `settings.spaces()`; a followed space, or this
account's own feed, is a feed), `pt_feed_record`, `pt_feed_rule` with its `FeedRuleAdapter`, `SyncRemoteCatalog`
(feeds -> `RemoteState` for `PriceBook`), `Sharing` (closure and moves), the Spaces and Price feeds screens and the
share-list action. `createSyncTriggers` now skips tables a migration has not created yet.)

Decided and built in the `android` stage (code in `android/app/src/sync`, `android/core/data/.../sync`).

- **Write path:** the SQLite triggers stay a "dirty queue" (`sync_outbox`, type + id), so repositories, bulk editors,
  backup merge and `ProductMerger` stay sync-agnostic and `core/data` never depends on synckit-android.
  `OutboxDrain` (sync flavour) turns queued rows into `Outbox.record` calls, on each queue change (2 s debounce), at
  start and before "Sync now":
  - only the fields that differ from `pt_sync_meta.shadow` (the payload the server last confirmed or sent), so the
    server's per-field merge and `item.ticked` true-wins see real changes only;
  - in the row's own space, else its parent's (price, barcode, tag, alias -> product; item -> list;
    purchase_line -> purchase), else the personal space;
  - a new price gets the phone's `deviceName`; the server stamps `recordedBy`.
- **Metadata:** **deviation from integration.md §5.2**: `server_seq`, `space_id` and the shadow are kept in a raw table
  `pt_sync_meta`, not as Room columns, because backup merge and other code paths build entities from scratch and
  `@Upsert` them, which would reset those columns. No Room schema change. `pt_photo_pending` and `pt_state` sit next to it.
  The sync flavour creates them (with `SynckitSchema`) at start; the offline flavour never has them.
- **Adapters:** one generic `TableAdapter` per type over `SyncCodec` (core/data: payload <-> entity, validation,
  `ContentValues`). Pulled rows are written with plain SQL and `sync_state.applying = 1`. `applyDelete` (server delete
  or refused change) and `deleteSpace` (left space) hard-delete local rows. A change refused with `QUOTA_EXCEEDED` is
  not: synckit keeps it in its outbox, with the local row, and pushes it again on later syncs. `unsynced()` is empty: `OutboxDrain.backfill`
  queues every row without meta, after sign-in and at start.
- **Photos:** the product `photo` attachment. Uploaded when `photoUpdatedAt` differs from the last uploaded stamp,
  `[]` when the photo is removed or the product deleted; downloads are noted by the adapter and fetched after each
  sync (`SyncController.afterSync`, which also repoints rows of merged-away products and sweeps orphan photo files).
  Receipt photos (open question 2, decided 2026-12-05): the purchase `receipt` attachment, only while the phone's
  receipt photos switch is on (off by default; turning it on queues every purchase with a photo). The payload keeps no photo stamp, so the drain reads `purchase.photoUpdatedAt`; it sends `[]` only for a photo
  it had in step with the server (`photo_stamp` set) and never uploads over a newer one waiting in `pt_receipt_pending`;
  it remembers the uploaded hash, so the server's echo is not downloaded. `afterSync` writes downloads
  (`ReceiptImageStore.writeDownloaded`, untrusted limits) and sets the row's stamp and `photo_stamp` with triggers off. A
  removal on the server clears the stamp (the file is swept); `updatedAt` never changes for photo bookkeeping.
- **What this phone syncs** (decided 2026-12-05): device-local switches per kind of data (`SyncScope`, `SyncScopeStore`,
  `pt_state` `sync_scope`): Products (with barcodes, tags, product links), Stores (with parsers), Shopping lists,
  Purchases (with lines), Product photos, Receipt photos. Dependent data follows its parents: price and alias need
  Products and Stores, item needs Lists and Products, photos their product or purchase. Feeds, feed rules and `prefs` are
  not affected. Off pauses, it never deletes: the drain skips the type (queue rows cleared, `pt_sync_meta` untouched, so
  the shadow stays the server's), pulled records and deletes are parked in `pt_paused_record` (newest version per record;
  `Paused`), leaving a space still deletes and drops its parked records, and moves ("Move all my data", "Share list")
  skip paused types. On: in one transaction, the parked records are replayed through the adapters, fields edited here
  during the pause (local payload vs shadow) are written back over them with triggers off, and every row of the resumed
  tables is queued; the drain then sends only what differs from the shadow, then a sync runs. Changes already handed to
  synckit before a switch went off still go up (their shadow already counts them as sent).
- **Shared settings** (decided 2026-12-05): currency, stale days and default after-trip sync as the `prefs` record
  (`sync/Prefs.kt`, `PrefsAdapter`); theme, sorts, grouping, row style, keep-receipt-photos, the open trip and the last
  backup time stay on the phone. Pulled values wait in `pt_state` (`prefs_remote`; DataStore cannot be written in
  synckit's transaction) and are applied after the sync; `prefs_shadow` keeps pushes to real changes and stops echoes.
  Nothing is pushed before the home server's first sync (`prefs_ready`), so an account's settings win over a new phone's;
  a new home or signing out of it forgets them all.
- **Settings screen:** Settings > Sync on `SyncSettingsController`: set up (server, username, password, optional invite
  code; sign in or create account), status (last sync, error, "update the app", "storage full: n changes wait" from
  `SyncStatus.quotaExceeded`), Sync now, "Storage on the server" (`settings.usage()`: used of quota, data and photos;
  loaded on open and after each sync, tap to refresh), "Photos only on Wi-Fi", sign out.
- **Storage quota:** synckit's per-user quota (default `DEFAULT_USER_QUOTA_MB` = 1024; the app sets nothing) counts
  the records and photos of every space the user owns, so a household counts against the member who created it.
  Changes over it wait on the phone and go up once there is room. Deleting does not make room here: soft deletes sync
  as `deletedAt` edits, so the record stays live on the server (a little bigger) and waits like any other change. Only an
  admin raising the quota unblocks a full account, and the warning says so. Decided on 2026-12-04 after testing on the
  emulator; the alternatives were a synckit `softDelete("deletedAt")` rule (soft-deleted records count as nothing) or
  syncing deletes as tombstones. Spaces, members, invites, feeds and devices come with the `sharing` stage.
- **Server address:** the app keeps its own check (`ServerAddress`): https only in release builds, http allowed in
  debug builds (emulator host, `src/syncDebug` cleartext config).
- **Sign-out:** `settings.logout()`, then the phone forgets the server state (meta, photo downloads, pending synckit
  entries, the queue). Local data stays; the next sign-in sends everything again. Signing in with another account then
  removes rows the new account cannot write (synckit refuses them and the adapter deletes them locally).
- **First sync:** any install (offline, or the old sync flavour) sends all its rows to the personal space. The old
  client's DataStore and scheduled work are removed once at start (`pt_state` flag); no Room migration was needed.
- **Offline flavour:** depends on nothing from synckit; at start it turns the queue off and empties it.
- **Tests:** `SyncAdapterTest` (adapters and drain on an in-memory database); `SyncEndToEndTest` (two simulated phones
  against a real server, skipped unless `SYNC_E2E_URL` is set); core/data tests move rows with a test relay.

## Several servers

Decided on 2026-12-05. The phone can be connected to several synckit servers at once (synckit-android connections):
- **Accounts**: households and feeds on each. **One at most is home** (`pt_server.sync_mine`, Settings > Sync > "Sync my
  data here"): this account's own data (rows in no household) syncs there only. With no home it stays on the phone.
  Installs from before multi-server keep the default connection as home.
- **Public feeds only** (no account): follow a server's public feeds anonymously (the server needs
  `PUBLIC_FEEDS_ANONYMOUS=true`); their records are feed copies, read-only like followed feeds.
- **Each record syncs with one server**: its own (`pt_sync_meta.server_id`), else its parent's, else home
  (`OutboxDrain.record`). Record and space ids are UUIDs, so the `pt_*` tables keep their `(type, id)` / `id` keys and
  carry a `server_id` column (rows from before multi-server are the default connection's). `TableAdapter` overrides
  synckit's server-aware methods: a server never sees, deletes or space-deletes another server's rows; anything a
  public connection pulls goes to `pt_feed_record`.
- **Moving the home** forgets the old home's personal-space bookkeeping (the old server keeps its copy, as after a
  sign-out) and backfills to the new one. **Sharing to a household on another server** deletes the records on the old
  server and sends them whole to the new one (`Sharing.move` with two servers).
- "Mine" in the remote catalogue is per server (`SyncRemoteCatalog.read(db, meByServer)`): a feed owned by this phone's
  account on that same server is its own.
- Publishing this account's feed and its feed rules need a home account. Photo downloads use the product's server.
- Not done: `product_link.sourceUser` stays a bare username, so two servers with the same username are not told apart
  in links (no Room change was needed for the rest).

## Migration from existing sync

None. The Phase 5 server was never in real use:
- no data import;
- no legacy (PBKDF2) password hashes;
- no `/v1` compatibility.

The old server code, `shared/protocol` and the old sync-flavor code (`SyncApi`, `SyncEngine`, `SyncWork`) are
removed.

## Open questions

- [x] 1. Feed contents: per store, per product, or all (decided in the `sharing` stage).
- [x] 2. Receipt photo sync: yes, a separate device-local opt-in, off by default (decided 2026-12-05).

## Stage log

| Stage | Date | synckit commit | Notes |
| --- | --- | --- | --- |
| spec | 2026-12-04 | 705273b | Spec written. Deviations from app-notes: nothing immutable, every type shareable, no migration from the Phase 5 server (never in real use). |
| server | 2026-12-04 | 705273b | `server/` rebuilt on synckit-server: 12 types, validation, item merge, price attribution, `price_index` + `/stats/cheapest-store` + `/feeds/prices`, admin page. 8 server tests and synckit conformance (type `list`) pass; image healthy. CI server job off until synckit is published. |
| android | 2026-12-04 | 705273b | `sync` flavour on synckit-android: trigger queue drained into synckit (changed fields only, parent spaces), generic `TableAdapter` over `SyncCodec`, metadata in raw `pt_sync_meta` (not Room columns), photos as attachments, new Settings > Sync. `shared/protocol` removed. Unit tests (both flavours), lint, debug builds, manifest check and an end-to-end test against the real server pass. CI and release can't build until synckit is on GitHub. |
| sharing | 2026-12-04 | 705273b | Households (create, join by code, members, invites, leave, move everything, share a list; references follow on the server and the phone) and price feeds (rules per store/product/all, server-side copies, follow, read-only remote prices in product history, list totals and plans, barcode matching and `product_link`, source unavailable). Room v8. Server 13 tests, Android unit tests, lint, manifests, conformance and two end-to-end tests (household of two users; feed to a follower) pass. |
| update | 2026-12-04 | 846c400 | synckit gaps 2 and 3 fixed in synckit (committed as 846c400) (`onSpaceUpdate`/`onSpaceDelete` server hooks; `SyncSettingsController.deleteSpace`) and adopted: unpublishing drops feed copies server-side and keeps the rules; delete my feed, delete household. synckit tests and conformance, app server and Android tests, lint, manifests and the end-to-end tests pass. |
| update | 2026-12-04 | 17f1de1 | synckit quota change (records + files, charged to the space owner; `QUOTA_EXCEEDED` changes stay queued): Settings > Sync shows "storage full" and storage used. Checked on the emulator against a fresh dev server: usage row, warning at quota 0, recovery after raising it; soft deletes do not free space (documented, kept). No server change (default quota). App server tests, Android tests (both flavours), lint, debug builds and manifests pass. |
| update | 2026-12-05 | 17f1de1 (+uncommitted multi-server) | Several servers: synckit-android connections (accounts and public-feed-only), home server for own data, per-server `pt_*` rows, server-aware `TableAdapter`, routing in `OutboxDrain`, cross-server sharing, Settings > Sync server list, servers on the Spaces and Feeds screens. synckit `make check` (7 new two-server tests), app `make check` (6 new tests), debug builds and manifests pass. Checked on the emulator with a second server: upgrade keeps the sign-in, public feed followed without an account, second account with 0 B of own data, household on B, "Move all my data" from A to B (tombstone on A, data on B), sign-out of B leaves A syncing, removing the public server drops its copies. |
| update | 2026-12-05 | 17f1de1 (+uncommitted invites, feed sizes, branding) | Added in synckit at the user's request: invite list/revoke (`GET`/`DELETE /spaces/{id}/invites`), `Member.joinedAt`, feed `followers`/`typeCounts`/`updatedAt`, `Space.followers`, V5 migration, and `branding { }` + `GET /api/branding` for the admin, account and app pages. Adopted: PriceTracker brands every page (name, launcher-icon logo and favicon, `APP_VERSION_NAME` build version, no synckit version line); the web app lists and revokes invites, shows join dates, followers and feed sizes. synckit `make check` and conformance, app server tests (19), app `make check`, and a headless browser check on the dev server pass. Member "last sync" skipped for now. |
| update | 2026-12-05 | 17f1de1 (+uncommitted) | No synckit change to apply (only `[added]` opportunities: invites list/revoke, `synckit-android-ui`). Everything on the phone now syncs except device-local settings and temporary files: receipt photos as the purchase `receipt` attachment behind the device-local opt-in "Sync receipt photos" (`pt_receipt_pending`, open question 2 closed), and the shared settings (currency, stale days, default after-trip) as the new `prefs` type (server entity + validation, `PrefsAdapter`). `make check`, sync-variant lint, debug builds, manifests and `make server-test` pass (4 new Android tests, 1 new server test). Not yet checked on the emulator with two phones. |
| update | 2026-12-05 | 17f1de1 (+uncommitted) | "What this phone syncs": device-local switches per kind of data (`SyncScope`); paused types are skipped by the drain and parked on pull (`pt_paused_record`), replayed with local edits winning when turned back on. synckit gap (worked around by parking, not blocking): no public way to pull again from an earlier cursor (`SyncState` is internal); suggested API `SyncSettingsController.repull()` (cursor to 0, known spaces kept). 6 new Android tests; `make check`, sync-variant lint, debug builds and manifests pass. No server change. Not yet checked on the emulator. |
| feeds | 2026-12-06 | 17f1de1 (+uncommitted) | Several feeds per account: feed list and feed screens, product feed mark, filter and bulk action, "Feeds…" on product detail, `FeedMembership`, server rejects moving a rule between feeds. The web app lists, creates and manages several feeds too. No synckit change needed. |
