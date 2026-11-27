# Price Tracker

A native, offline Android app that records what products cost at each store, shows the lowest current price, keeps
the price history, and works out the cheapest way to buy a shopping list. Local storage first: no account and no network unless you choose the optional sync build.
See `docs/USER_MANUAL.md` for the user manual (sync-only features are marked 🌐), `PLAN.md` for the design and roadmap; `AGENTS.md` for developer notes.

## Build and run

Only Docker is needed on the host.

```bash
docker volume create brain-training-androind_gradle-cache   # once per machine: the Gradle cache, shared with sibling projects
make image                       # build the toolchain image once
make test                        # unit tests and lint
make build                       # debug APKs in android/app/build/outputs/apk/{offline,sync}/debug/
make dev                         # dev APK in dist/ ("<name> Dev", id <APP_ID>.dev: installs next to the real app, separate data)
make install-dev                 # install it (dev-sync / install-dev-sync for the sync flavour)
make release                     # signed release APKs (needs android/keystore.properties)
make adb-connect HOST=<phone-ip>:<port>   # wireless debugging (Android 11+), then:
make install
make server-test                 # sync server tests on H2 (PostgreSQL mode)
make stack-test                  # the same tests on the compose PostgreSQL
make server-up                   # build and start the sync server and its database
make server-down                 # stop them
```

`docker-compose.yml` declares the Gradle cache as an external volume so that several projects can share it; Docker
refuses to start the `dev` service until the volume exists, hence the first line (CI does the same).

The app asks for the camera only when you scan a barcode, take a product photo or photograph a receipt, and the default **offline** build has no internet permission at all. Receipts are read on the phone (photo or PDF), reviewed by you before anything is saved, and feed a spending history by month and store.

Shopping lists can be searched and filtered (status, category, tag) and grouped by category or by tag (a product with several tags is listed under each). Long-press an item on a list, or a product on the Products tab, to select several: skip, include or remove list items, or add and remove tags, set the category or delete products in one go. Long-press also selects several price records (offer, store, date, delete), purchases on the Spending tab (store, date, delete), lines of a purchase being edited (remove) or stale prices (still correct).

Each list says what happens to the bought items when you finish a shopping trip: keep them (a recurrent list), mark them as skipped, or delete them. Finishing applies it straight away; the menu next to Finish lets you choose differently for a single trip, and Settings sets what new lists start with.

## Two builds, one app

* **offline** (default): no `INTERNET` permission, no network code. Everything stays on the phone.
* **sync**: adds the `INTERNET` permission and a sync client. It sends nothing until you set it up in
  Settings > Sync, and then talks only to the server you type in. Same application id and data as the offline build,
  so installing one over the other keeps everything.

The server (`server/`, Ktor + PostgreSQL, Docker Compose) is described in `server/README.md`:
`docker compose up -d --build server`, behind your own HTTPS reverse proxy.

```
android/   the app (its own Gradle build and Docker toolchain)
server/    the sync server
shared/    the sync wire format used by both
```

Brand parameters (`APP_NAME`, `APP_ID`, ...) are optional; see `AGENTS.md`.

## License

MIT, see `LICENSE`.
