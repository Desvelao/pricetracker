# Price Tracker

A native, offline Android app that records what products cost at each store, shows the lowest current price, keeps
the price history, and works out the cheapest way to buy a shopping list. Local storage first: no account and no network unless you choose the optional sync build.
See `docs/USER_MANUAL.md` for the user manual (sync-only features are marked 🌐), `AGENTS.md` for developer notes.

## Screenshots

Taken with invented data.

<table>
<tr>
<td align="center"><img src="docs/screenshots/products.png" width="200" alt="Products with their lowest current price"><br>Products</td>
<td align="center"><img src="docs/screenshots/product-history.png" width="200" alt="Price history of a product by store"><br>Price history</td>
<td align="center"><img src="docs/screenshots/shopping-list.png" width="200" alt="Shopping list with best split and two-store plan"><br>Shopping list</td>
<td align="center"><img src="docs/screenshots/shopping-mode.png" width="200" alt="Shopping mode with ticked items"><br>Shopping mode</td>
</tr>
<tr>
<td align="center"><img src="docs/screenshots/receipt-review.png" width="200" alt="Receipt review with matched lines"><br>Receipt review</td>
<td align="center"><img src="docs/screenshots/spending.png" width="200" alt="Spending by month and store"><br>Spending</td>
<td align="center"><img src="docs/screenshots/stores.png" width="200" alt="Stores"><br>Stores</td>
<td align="center"><img src="docs/screenshots/sync-setup.png" width="200" alt="Sync setup in the sync build"><br>Sync setup (sync build)</td>
</tr>
<tr>
<td align="center"><img src="docs/screenshots/price-feed.png" width="200" alt="A price feed with its visibility and products"><br>Price feed (sync build)</td>
<td align="center"><img src="docs/screenshots/products-feeds.png" width="200" alt="Products with feed marks and the Mine and Feeds switch"><br>Feeds on Products (sync build)</td>
<td align="center"><img src="docs/screenshots/sync-scope.png" width="200" alt="What this phone syncs"><br>What this phone syncs (sync build)</td>
</tr>
</table>

## Download

Get the APKs from [Releases](https://github.com/Desvelao/pricetracker/releases) (Android 8.0 or newer). Each release has
both builds (see [Two builds, one app](#two-builds-one-app)):

| File | What it is |
|---|---|
| `pricetracker-offline-<version>.apk` | The default app, with no internet permission |
| `pricetracker-sync-<version>.apk` | The same app plus sync with your own server |
| `*.aab`, `*-mapping.txt` | App bundles for stores, and the R8 maps to read crash traces; not needed to install |
| `SHA256SUMS` | Checksums of the files above |

To check a download, run this in the folder that holds it and `SHA256SUMS`:

```bash
sha256sum -c --ignore-missing SHA256SUMS
```

Open the APK on the phone and allow installation from that source when Android asks.

## Build and run

Only Docker is needed on the host.

```bash
docker volume create brain-training-androind_gradle-cache   # once per machine: the Gradle cache, shared with sibling projects
make image                       # build the toolchain image once
make check                       # unit tests (both flavours) and lint
make dev                         # dev APKs of both flavours in dist/ ("<name> Dev", id <APP_ID>.dev: installs next to the real app, separate data)
                                 # dev-offline / dev-sync for one; versionName <version>-YYYYMMDDHHmm, versionCode yyMMddHH
make install-dev                 # install it (install-dev-sync for the sync flavour; both flavours share the dev id)
make release                     # signed APKs and AABs (needs signing, see below)
make adb-connect HOST=<phone-ip>:<port>   # wireless debugging (Android 11+), then:
make install                     # offline debug build under the real app id
make server-test                 # sync server tests on H2 (PostgreSQL mode)
make stack-test                  # the same tests on the compose PostgreSQL
make server-up                   # build and start the sync server and its database
make server-down                 # stop them
make help                        # every target
```

`docker-compose.yml` declares the Gradle cache as an external volume so that several projects can share it; Docker
refuses to start the `dev` service until the volume exists, hence the first line (CI does the same).
`make <target> RUN=` runs Gradle on the host instead of in Docker (used by the release workflow).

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

## App parameters

The name, id and URL are build parameters. Precedence: `-P` Gradle property, then environment variable, then the
tracked `android/app.properties`, then the default in `android/app/build.gradle.kts`.

| Parameter | `android/app.properties` |
|---|---|
| `APP_NAME` | `Price Tracker` |
| `APP_ID` | `io.github.desvelao.pricetracker` |
| `APP_URL` | `https://github.com/Desvelao/pricetracker` |
| `APP_VERSION_NAME` / `APP_VERSION_CODE` | not set (the release workflow sets them; defaults `0.1.0` / `1`) |

```bash
APP_NAME="My App" APP_ID=com.example.myapp make dev
```

`make dev`, `make install-dev` and `make install` set their own version: `<version>-<stamp>`, where the version is
`APP_VERSION_NAME` or else the latest release in `CHANGELOG.md`. The version code comes from the stamp, so
`APP_VERSION_CODE` is ignored.

## Release signing

Create a keystore inside the container (kept out of git) and `android/keystore.properties`. Skip this if you already
have `android/release.jks`: **never overwrite it**, or you cannot update an installed app.

```bash
docker compose run --rm dev bash -c '
  test ! -e release.jks || { echo "release.jks already exists"; exit 1; }
  PW=$(head -c 24 /dev/urandom | base64 | tr -dc A-Za-z0-9 | head -c 24)
  keytool -genkeypair -keystore release.jks -alias release -keyalg RSA -keysize 4096 -validity 10000 \
    -dname "CN=Release" -storepass "$PW" -keypass "$PW"
  printf "storeFile=release.jks\nstorePassword=%s\nkeyAlias=release\nkeyPassword=%s\n" "$PW" "$PW" > keystore.properties'
```

Or pass `SIGNING_KEYSTORE`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD` as environment
variables. A release build without signing details fails on purpose. Back up the keystore.

## Releases

`.github/workflows/release.yml` tests, signs and builds both flavours on GitHub and publishes a GitHub Release.

1. Add repository secrets: `SIGNING_KEYSTORE_BASE64` (`base64 -w0 android/release.jks`), `SIGNING_STORE_PASSWORD`,
   `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`.
2. Move the `Unreleased` entries in `CHANGELOG.md` under a new `## [x.y.z] - date` heading.
3. Tag and push: `git tag v1.2.3 && git push origin v1.2.3`. Pre-release tags (`v1.2.3-rc.1`, `-beta.N`, `-alpha.N`)
   create a GitHub pre-release.

Release tags use `versionCode = major*10000 + minor*100 + patch` and `versionName` `1.2.3+<sha>`. A local
`make release` builds version `0.1.0` with code `1` unless you pass both, for example
`APP_VERSION_NAME=0.1.0 APP_VERSION_CODE=100 make release`.

**Updating from a build made before 2026-11-28** (version code `20261114`): Android refuses the smaller code. Once,
export a backup in the app (keep receipt photos ticked), uninstall, install the new release, import the backup and set
up sync again if you used it.

## License

MIT, see `LICENSE`.
