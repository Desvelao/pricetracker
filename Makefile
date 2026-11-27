# Everything runs in Docker; the host needs only Docker and an editor.
RUN = docker compose run --rm dev
SERVER = docker compose run --rm server-dev

.PHONY: dev dev-sync install-dev install-dev-sync check-manifests release-check image test build install lint adb-connect shell release server-test server-up server-down stack-test

# Dev builds: applicationId <APP_ID>.dev and the name "<APP_NAME> Dev", so they sit next to the real app with separate data.
# APKs are copied to $(DIST)/<app-name>-dev-<flavour>-<date>.apk. Debug builds only; release is never renamed.
STAMP ?= $(shell date +%Y%m%d-%H%M)
DIST  ?= dist
prop  = $(shell sed -n 's/^$(1)=//p' android/brand.properties 2>/dev/null)
slug  = $(shell printf '%s' '$(1)' | sed 's/[^A-Za-z0-9]\+/-/g; s/^-//; s/-$$//' | tr 'A-Z' 'a-z')
app_name = $(or $(APP_NAME),$(call prop,APP_NAME),Price Tracker)
# $(1) = flavour (lowercase, as in the Gradle output path)
copy_dev_apk = mkdir -p $(DIST) && cp android/app/build/outputs/apk/$(1)/debug/app-$(1)-debug.apk "$(DIST)/$(call slug,$(app_name) dev $(1))-$(STAMP).apk" && echo "-> $(DIST)/$(call slug,$(app_name) dev $(1))-$(STAMP).apk"

dev: ## Dev APK (offline flavour) into dist/
	$(RUN) ./gradlew -PDEV_BUILD=true assembleOfflineDebug
	$(call copy_dev_apk,offline)

dev-sync: ## Dev APK (sync flavour) into dist/
	$(RUN) ./gradlew -PDEV_BUILD=true assembleSyncDebug
	$(call copy_dev_apk,sync)

install-dev: ## Install the offline dev build next to the real app
	$(RUN) ./gradlew -PDEV_BUILD=true installOfflineDebug

install-dev-sync: ## Install the sync dev build next to the real app
	$(RUN) ./gradlew -PDEV_BUILD=true installSyncDebug

image:
	docker compose build

# The standard check for the Android app: both flavours (offline and sync), unit tests and lint.
test:
	$(RUN) ./gradlew :core:domain:test testDebugUnitTest testOfflineDebugUnitTest testSyncDebugUnitTest lint

# Fails if the offline manifests declare a network permission or network code leaks outside src/sync.
check-manifests:
	$(RUN) bash ./check-manifests.sh

# Minified release APKs plus the manifest check. Smoke test the sync APK on a device before releasing
# (sign in, Sync now): R8 once broke the scanner and the sync flavour relies on reflection.
release-check: check-manifests release

# Debug APKs: android/app/build/outputs/apk/{offline,sync}/debug/
build:
	$(RUN) ./gradlew assembleDebug

# Signed release APKs (needs android/keystore.properties): android/app/build/outputs/apk/{offline,sync}/release/
release:
	$(RUN) ./gradlew assembleOfflineRelease assembleSyncRelease

# Wireless debugging: make adb-connect HOST=192.168.1.20:37000 (pair first with: $(RUN) adb pair <host:port>)
adb-connect:
	$(RUN) adb connect $(HOST)

# Installs the offline flavour; use `$(RUN) ./gradlew installSyncDebug` for the sync flavour.
install:
	$(RUN) ./gradlew installOfflineDebug

shell:
	$(RUN) bash

# Sync server unit tests (H2 in PostgreSQL mode).
server-test:
	$(SERVER) ./gradlew test

# The same tests against the compose PostgreSQL.
stack-test:
	docker compose up -d --wait db
	$(SERVER) env TEST_JDBC_URL=jdbc:postgresql://db:5432/pricetracker TEST_JDBC_USER=pricetracker TEST_JDBC_PASSWORD=$${POSTGRES_PASSWORD:-change-me} ./gradlew cleanTest test

# Start / stop the sync server and its database (see server/README.md).
server-up:
	docker compose up -d --build server

server-down:
	docker compose down
