# Price Tracker sync server

The sync server for the app's `sync` build, built on [synckit](../docs/synckit-app.md): synckit-server provides
accounts, devices, spaces, sharing, feeds, sync, file storage and an admin web UI. This module adds only
PriceTracker's own rules (`src/main/kotlin/.../PriceTrackerApp.kt`). You host it yourself; nothing here is a hosted
service.

> The old server was never in real use: its data and accounts are not carried over. Phones sign in again.

synckit is used from its sibling checkout `../synckit` (or `SYNCKIT_DIR_HOST`) through a Gradle composite build; it
is not published anywhere yet.

## Run it

```bash
export POSTGRES_PASSWORD='choose-a-long-random-password'
export JWT_SECRET="$(openssl rand -base64 48)"       # 32+ characters; keep it, or every device must sign in again
export PUBLIC_URL='https://prices.example.org'       # the address the app uses
make server-up                                       # builds synckit-base and the image, starts PostgreSQL and the server
curl http://127.0.0.1:8080/api/health
```

**If you ran the old server**, its database (the `pgdata` volume) is not empty and synckit refuses to start on it
("non-empty schema without schema history table"). Its data is not carried over, so remove it first:
`docker compose down -v` deletes **every** volume of this project (database and files). The same applies to
`make server-dev`, which uses that database too.

The server listens on `127.0.0.1:8080` only. **Put your own HTTPS reverse proxy in front of it** (Caddy, nginx,
Traefik) and give the app that `https://` address: release builds of the app refuse plain `http://`. Let the proxy
allow large request bodies on `/api/blobs` (photo uploads); other requests stay under 4 MB.

| Variable | Default | Meaning |
|---|---|---|
| `POSTGRES_PASSWORD` | `change-me` | Database password (compose passes it to both containers). Change it. |
| `JWT_SECRET` | none, required | Signs access tokens; at least 32 characters. |
| `PUBLIC_URL` | `http://localhost:8080` | The public base URL. |
| `REGISTRATION` | `invite` | Starting sign-up mode: `invite` (the first account, then only with an invite code) or `open`. Admins change it later in the admin UI. |
| `WEB_UI` | `true` | `false` turns off the web app at `/web/`. |
| `BRAND_NAME`, `BRAND_VERSION` | `PriceTracker`, the build's version | Override the name and version the web pages show. |
| `TRUSTED_PROXY_HEADER` | unset | Header your proxy sets with the real client address, e.g. `X-Forwarded-For`, so rate limits apply per client. Only when the proxy overwrites or appends it itself. |

synckit's full list (quotas, token lifetime, tombstone retention, log format...) is in its documentation
(`../synckit`, the `synckit` skill's `server-dsl.md`).

## Admin

* **Web UI** at `/admin/`. **The first account to register becomes admin.** Dashboard (records per type), users
  (quota, disable, reset password, export, devices), invites and sign-up mode, a read-only records browser, and
  PriceTracker's own page **Price index** (with "Reindex all").
* **CLI**, for when nobody can log in: `docker compose exec server synckit-entrypoint admin users` (also
  `create-invite`, `reset-password <user> <pw>`, `set-admin <user>`, `registration open|invite`, `export <user>`).

## Branding

The admin UI (`/admin/`), the account page (`/account/`) and the web app (`/web/`) show PriceTracker's name, icon
(`src/main/resources/pricetracker-branding/logo.svg`, drawn from the app's launcher icon) and version, and hide
synckit's version line (synckit's `branding { }` in `PriceTrackerApp.kt`). The version is `APP_VERSION_NAME` when the
server is built (`./gradlew -PAPP_VERSION_NAME=1.2.0 ...`, the environment variable, or
`APP_VERSION_NAME=1.2.0 docker compose build server`), else `dev`.

## Web app

Every user can sign in at **`/web/`** with the account they sync with and manage their data from a browser:

* **Products**: search, filters (space, category, tag), sort, deleted products (restore), bulk tags, category, move
  to a household and delete, a new product, CSV export. A product page edits the details, tags and barcodes, shows
  the photo and current prices, and adds, corrects and deletes prices.
* **Stores**: add, edit, delete and restore.
* **Households**: create, join with a code, members and their roles, invite codes, "Move all my personal data
  here", rename, delete, leave.
* **Price feeds**: create your feed, who can see it (off, members, public), its rules and viewers; followed feeds
  with their products (add to your products, link, exclude); discover and follow feeds.
* **Account**: storage used, devices (sign out others), personal API tokens (create, revoke), password, and
  "Download all my data" (synckit's export), with the same sign-in (synckit's `/account/` keeps its own).

It is static files only (`src/main/resources/pricetracker-web/`, no build step). It reads and writes through
synckit's normal API like a phone does, so validation, roles and quotas apply as usual and phones get its edits on
their next sync. Photos and receipt editing stay in the app. The page keeps its session in the browser tab only;
signing in adds a device "Web (browser)" to the account.

What it does not do yet, and where it differs from the mockups: [`docs/web-app.md`](../docs/web-app.md).

## What PriceTracker adds to synckit

* **Types**: `product`, `store`, `price`, `barcode`, `tag`, `list`, `item`, `purchase`, `purchase_line`, `alias`,
  `parser`, `product_link`. All can live in shared spaces (a household shares the whole catalogue) and none is
  immutable. Payloads are the app's backup rows as JSON; a delete is the app's soft delete (`deletedAt`).
* **Validation** (`Validation.kt`; the client is never trusted): price cents, dates and currency; purchase totals;
  purchase line amounts; at most 64 KB per record; a plausible `updatedAt`.
* **Merge**: a shopping list item ticked on one phone stays ticked when another phone edits it at the same time.
* **Attribution**: the server stamps `recordedBy` (the account) on every new price.
* **Households:** a record moved into (or created in) a shared space brings along what it needs from the pusher's own
  personal space: a list its items, their products, those products' prices, barcodes, tags and aliases, and the
  prices' stores (`Sharing.kt`). Other people's records are never moved.
* **Price feeds** (`Feeds.kt`): a user's `feed_rule` records (personal space: `all`, or one `store` or `product`) make
  the server keep copies of the matching prices, with their product, store and barcodes, in the rule's feed space (a user can own several feeds; a rule never moves to another feed)
  (ids `fc_<hash>_<original id>`, `sourceId`). Followers read only that space; edits and deletes reach the copies,
  and a rule change rebuilds the feed.
* **Attachments**: product photos and (opt-in) receipt photos, JPEG or PNG, up to 5 MB.
* **Price index** (`price_index` table, kept current by a hook) and two routes, authenticated with the app's token:
  * `GET /stats/cheapest-store[?spaceId=]`: the cheapest current price per product in your spaces and followed feeds
    (an expired offer is skipped, deleted products and stores too);
  * `GET /feeds/prices`: current prices in the feeds you follow, with barcodes so the app can match its products.

## Backup and restore

`pg_dump` plus the `blobs` volume (files):
`docker compose exec db pg_dump -U pricetracker pricetracker > backup.sql`, and restore into an empty database with
`docker compose exec -T db psql -U pricetracker pricetracker < backup.sql`. Phones also keep their full data, and the
app's own backup file can rebuild it. Users can export their data from the admin UI.

## Develop

```bash
make server-test      # tests on a throwaway PostgreSQL (the test-db service)
make server-dev       # build and run from source on :8080 (PORT=...), open sign-up, Ctrl-C to stop
make conformance      # synckit's conformance suite against the server-dev server (needs `make -C ../synckit image` once)
make image-server     # synckit-base (from ../synckit), then the server image
```

synckit changes: run `/synckit update` (the `synckit` skill) and read `../synckit/CHANGELOG.md` since the commit in
`../synckit.integration`.
