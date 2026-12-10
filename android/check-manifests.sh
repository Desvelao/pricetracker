#!/usr/bin/env bash
# Hard constraint (AGENTS.md): the offline flavour has no INTERNET permission and no network code.
# Run from android/ (make check-manifests does this inside the dev container).
set -eu

# process<Variant>Manifest writes intermediates/merged_manifests/<variant>/ (the ...MainManifest tasks do not).
./gradlew -q processOfflineDebugManifest processOfflineReleaseManifest processSyncReleaseManifest

manifest() { find "app/build/intermediates/merged_manifests/$1" -name AndroidManifest.xml | head -1; }

# A manifest that cannot be found must fail the check, never pass it.
for variant in offlineDebug offlineRelease syncRelease; do
  [ -f "$(manifest "$variant")" ] || { echo "FAIL: no merged manifest for $variant"; exit 1; }
done

for variant in offlineDebug offlineRelease; do
  if grep -E "android.permission.INTERNET" "$(manifest "$variant")"; then
    echo "FAIL: $variant declares INTERNET"
    exit 1
  fi
done

grep -q "android.permission.INTERNET" "$(manifest syncRelease)" || { echo "FAIL: syncRelease lacks INTERNET"; exit 1; }

if grep -rEl "java\.net\.|okhttp3|io\.ktor|dev\.synckit\.android" app/src/main core/domain/src/main core/data/src/main app/src/offline; then
  echo "FAIL: network code (or synckit-android) outside src/sync"
  exit 1
fi

echo "manifests OK"
