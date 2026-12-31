# Changelog

All notable public netrecorder changes are documented here. Releases use
Semantic Versioning-style names for a pre-1.0 Android package; Android's
monotonic `versionCode` is the installable update identity.

## v0.6.0 — 2026-12-31 — First GitHub Early Preview

- Introduces the netrecorder brand, package `app.trafficlight.ledger`, and its
  first production-signed GitHub preview (`versionCode` 6).
- Adds the local ledger for day, week, month, year and all recorded history,
  with recorded cellular/Wi-Fi totals, provisional current-day values,
  per-app attribution and explicit unknown, gaps and partial coverage.
- Adds compact, adaptive and wide Material 3 interfaces, light/dark themes,
  dynamic color and accessible usage summaries.
- Adds 2×2, 4×2 and 4×4 home-screen widgets with monochrome adaptive icon
  support and local snapshot refresh.
- Keeps processing on-device: no account, no cloud, no advertising or analytics,
  no Android backup and no `INTERNET` permission.
- Adds GPLv3, upstream Traffic Light, project-source and third-party notices in
  About/Settings and public project documentation.
- Adds environment-only production release signing and disables Gradle's
  configuration cache for signed builds; debug builds retain the debug key.

### Preview limitations

- Tested on emulator API 36 and API 37 only; physical OEM devices and API 28–30
  have not been verified.
- Android `NetworkStats` can be incomplete or `PARTIAL`. Totals are local system
  observations, not a carrier bill, and earlier-than-authorization intervals are
  unknown.
- History stays on this app installation. Clear data, uninstall, device reset
  or device loss erases the ledger; there is no account, transfer or backup.
- This GitHub prerelease is not a Google Play release and is not a stable 1.0.
