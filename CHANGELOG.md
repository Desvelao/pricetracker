# Changelog

All notable changes to this project are documented here.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses
[Semantic Versioning](https://semver.org/). Add every user-visible change under `Unreleased`; the release
workflow publishes the matching section as the GitHub Release notes.

## [Unreleased]

### Fixed
- Sync server: the Docker health check no longer reports a working server as unhealthy.

## [0.1.0] - 2026-11-28

First release.

### Added
- Offline price tracker: products and stores, dated price records, price history, shopping lists with best-split and
  single-store totals, shopping mode, barcodes, product photos, receipt scanning, spending history, CSV export and
  ZIP backup.
- A second `sync` build that syncs with a self-hosted server.
