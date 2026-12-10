# Shortcuts for building and checking the app and the sync server.
# Locally every command runs inside Docker. On CI (no Docker wrapper) use: make <target> RUN=
# App parameters (APP_NAME, APP_ID, APP_URL, APP_VERSION_NAME, APP_VERSION_CODE) are read from the
# environment, so:  APP_URL=https://example.com make dev

# docker-compose.yml runs the containers as $UID:$GID so they can write to the checkout. Shells do not export these.
export UID := $(shell id -u)
export GID := $(shell id -g)

RUN    ?= docker compose run --rm dev
# The app's Gradle build lives in android/: the dev container starts there, a host run (RUN=) changes into it.
ANDROID = $(if $(strip $(RUN)),$(RUN),cd android &&)
GRADLE  = $(ANDROID) ./gradlew
SERVER  = docker compose run --rm server-dev
# Gradle for the server build. synckit skips its Android module only with -P (not from gradle.properties or the env).
SERVER_GRADLE = $(SERVER) ./gradlew --console=plain -Psynckit.android=false
SYNCKIT_DIR_HOST ?= ../synckit
export SYNCKIT_DIR_HOST
PORT    ?= 8080
# A `run` container outlives a closed terminal; one left behind would hold the port, so server-dev replaces it.
STOP_SERVER_RUN = docker ps -q --filter label=com.docker.compose.service=server-run | xargs -r docker stop >/dev/null
# testDebugUnitTest alone skips the app module (it has flavours), so each flavour is named.
TESTS   = :core:domain:test testDebugUnitTest testOfflineDebugUnitTest testSyncDebugUnitTest

.DEFAULT_GOAL := help
.PHONY: help image check test lint dev dev-offline dev-sync debug build install install-dev install-dev-sync release \
        release-check check-manifests adb-devices adb-connect clean shell server-test stack-test server-dev image-server \
        server-up server-down conformance

help: ## List the available targets
	@grep -E '^[a-zA-Z_-]+:.*## ' $(MAKEFILE_LIST) | awk -F':.*## ' '{printf "  %-17s %s\n", $$1, $$2}'

image: ## Build the Docker dev image (once, and after Dockerfile changes)
	docker compose build dev

check: ## Standard check: unit tests (both flavours) and lint
	$(GRADLE) $(TESTS) lint

test: ## Unit tests only
	$(GRADLE) $(TESTS)

lint: ## Android lint only
	$(GRADLE) lint

# Dev builds: applicationId <APP_ID>.dev.<flavour> and the name "<APP_NAME> Dev <Flavour>", so offline dev, sync dev and the real app all sit side by side with separate data.
# APKs are copied to $(DIST)/<app-name>-dev-<flavour>-<version>-<YYYYMMDDHHmm>.apk. Debug builds only; release is never renamed.
ifndef STAMP
STAMP := $(shell date +%Y%m%d%H%M)
endif
DIST        ?= dist
# Dev builds: versionName is <version>-<stamp> (stamp: YYYYMMDDHHmm). The version is APP_VERSION_NAME (environment,
# then android/app.properties, then the latest CHANGELOG.md release).
# versionCode is the yyMMddHH part of the stamp, because the full stamp does not fit Android's 32-bit versionCode. Release builds are not affected.
H           := \#
DEV_BASE     = $(or $(APP_VERSION_NAME),$(call prop,APP_VERSION_NAME),$(shell sed -n 's/^$(H)$(H) \[\([0-9][^]]*\)\].*/\1/p' CHANGELOG.md | head -n1),0.1.0)
DEV_NAME     = $(DEV_BASE)-$(STAMP)
DEV_CODE     = $(shell printf '%s' '$(STAMP)' | cut -c3-10)
DEV_VERSION  = -PAPP_VERSION_CODE=$(DEV_CODE) -PAPP_VERSION_NAME="$(DEV_NAME)"
prop  = $(shell sed -n 's/^$(1)=//p' android/app.properties 2>/dev/null)
slug  = $(shell printf '%s' '$(1)' | sed 's/[^A-Za-z0-9]\+/-/g; s/^-//; s/-$$//' | tr 'A-Z' 'a-z')
app_name = $(or $(APP_NAME),$(call prop,APP_NAME),Price Tracker)
# $(1) = flavour (lowercase, as in the Gradle output path)
apk = $(DIST)/$(call slug,$(app_name) dev $(1))-$(DEV_NAME).apk
copy_dev_apk = mkdir -p $(DIST) && cp android/app/build/outputs/apk/$(1)/debug/app-$(1)-debug.apk "$(apk)" && echo "-> $(apk)"

dev: dev-offline dev-sync ## Dev APKs (both flavours) into dist/

dev-offline: ## Dev APK (offline flavour) into dist/
	$(GRADLE) -PDEV_BUILD=true $(DEV_VERSION) assembleOfflineDebug
	$(call copy_dev_apk,offline)

dev-sync: ## Dev APK (sync flavour) into dist/
	$(GRADLE) -PDEV_BUILD=true $(DEV_VERSION) assembleSyncDebug
	$(call copy_dev_apk,sync)

install-dev: ## Install the offline dev build next to the real app
	$(GRADLE) -PDEV_BUILD=true $(DEV_VERSION) installOfflineDebug

install-dev-sync: ## Install the sync dev build next to the real app
	$(GRADLE) -PDEV_BUILD=true $(DEV_VERSION) installSyncDebug

debug: dev ## Alias of dev

check-manifests: ## Fail if the offline build declares INTERNET or network code leaks out of src/sync
	$(ANDROID) bash ./check-manifests.sh

build: ## Debug APKs of both flavours in android/app/build/outputs/apk/{offline,sync}/debug/
	$(GRADLE) assembleDebug

install: ## Build and install the offline debug APK on a device/emulator (install-dev keeps the real app)
	$(GRADLE) $(DEV_VERSION) installOfflineDebug

release: ## Build the signed release APKs and AABs of both flavours (needs signing, see README)
	$(GRADLE) assembleOfflineRelease assembleSyncRelease bundleOfflineRelease bundleSyncRelease

# Smoke test the sync APK on a device before releasing (sign in, Sync now): R8 once broke the scanner and the sync
# flavour relies on reflection.
release-check: check-manifests release ## The manifest check, then the release build

adb-devices: ## List devices seen by adb inside the container
	$(ANDROID) adb devices

# Wireless debugging: pair first with `adb pair <host:port>` in `make shell`.
adb-connect: ## Connect to a phone: make adb-connect HOST=192.168.1.20:37000
	$(ANDROID) adb connect $(HOST)

clean: ## Remove build outputs (and the APKs in dist/)
	$(GRADLE) clean
	rm -f $(DIST)/*.apk

shell: ## Open a shell in the dev container
	$(ANDROID) bash

# Sync server: an app server on synckit-server, from ../synckit (or SYNCKIT_DIR_HOST).
server-test: ## Sync server tests on the throwaway test-db PostgreSQL
	docker compose up -d --wait test-db
	$(SERVER) env TEST_JDBC_URL=jdbc:postgresql://test-db:5432/pricetracker_test TEST_JDBC_USER=pricetracker \
	  TEST_JDBC_PASSWORD=test ./gradlew --console=plain -Psynckit.android=false cleanTest test

stack-test: server-test ## Alias of server-test (the tests always use PostgreSQL now)

server-dev: ## Build the server and run it from source on :8080 (PORT=...) with PostgreSQL, open sign-up (Ctrl-C to stop)
	@$(STOP_SERVER_RUN)
	$(SERVER_GRADLE) installDist
	docker compose up -d --wait db
	docker compose run --rm --service-ports server-run

image-server: ## Build synckit-base (in ../synckit), then the server image
	$(MAKE) -C $(SYNCKIT_DIR_HOST) docker-base
	docker compose build server

server-up: image-server ## Build and start the sync server image and its database (needs JWT_SECRET, see server/README.md)
	docker compose up -d --wait server

server-down: ## Stop them
	@$(STOP_SERVER_RUN)
	docker compose down

conformance: ## synckit's conformance suite against the server of `make server-dev` (run that first)
	cd $(SYNCKIT_DIR_HOST) && docker compose run --rm -e CONFORMANCE_URL=http://localhost:$(PORT) \
	  -e CONFORMANCE_TYPE=list dev ./gradlew --console=plain -Psynckit.android=false :synckit-conformance:conformanceTest
