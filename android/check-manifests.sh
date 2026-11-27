#!/usr/bin/env bash
# Hard constraint (AGENTS.md): the offline flavour has no INTERNET permission and no network code.
# Run from android/ (make check-manifests does this inside the dev container).
set -eu

./gradlew -q processOfflineDebugMainManifest processOfflineReleaseMainManifest processSyncReleaseMainManifest

manifest() { find "app/build/intermediates/merged_manifests/$1" -name AndroidManifest.xml | head -1; }

for variant in offlineDebug offlineRelease; do
  if grep -E "android.permission.INTERNET" "$(manifest "$variant")"; then
    echo "FAIL: $variant declares INTERNET"
    exit 1
  fi
done

grep -q "android.permission.INTERNET" "$(manifest syncRelease)" || { echo "FAIL: syncRelease lacks INTERNET"; exit 1; }

if grep -rEl "java\.net\.|okhttp3|io\.ktor" app/src/main core/domain/src/main core/data/src/main app/src/offline; then
  echo "FAIL: network code outside src/sync"
  exit 1
fi

echo "manifests OK"
