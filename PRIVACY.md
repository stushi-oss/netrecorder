# netrecorder privacy notice

Effective: 2026-12-31 · netrecorder v0.6.0 Early Preview

netrecorder is designed as a local-only usage ledger. This notice describes
what the current app processes, where it is kept and what it does not do.

## Data processed on the device

When the owner grants Usage Access, Android's `NetworkStats` APIs provide
per-UID and device-level observations associated with cellular and Wi-Fi
network types, including byte counters, time buckets and coverage status.
netrecorder uses those observations to calculate recorded totals, provisional
current-day values, trends and per-app rankings.

For attribution and display, the app resolves the installed packages associated
with observed UIDs, including their labels and icons. It may store an opaque
package/application identity with the attributed usage. The ledger also keeps
operational metadata such as its start time, accounting time zone, update
history, settings and widget snapshots.

This processing happens inside the app's private storage on the device. The
ledger does not require an account or profile and does not ask for a name,
email address, phone number or precise location.

## Storage and deletion

Usage facts, app attribution and settings are stored in app-private databases
and preferences. Android backup is disabled (`allowBackup=false`). Clearing the
app's storage or uninstalling it deletes the app's ledger and settings. Resetting
the device or losing the device can also erase them. History is not synced to
a new phone and netrecorder cannot restore an uninstalled ledger.

Android separately maintains system usage records. Uninstalling netrecorder
does not delete those operating-system records, and changing the app's stored
history does not change the OS's own counters.

## Permissions

- **Usage Access / `PACKAGE_USAGE_STATS`** permits the app to read Android's
  system usage statistics. The owner grants it in system settings and can revoke
  it there. Revocation pauses new observation; old ledger rows remain available
  until the app's data is cleared.
- **`QUERY_ALL_PACKAGES`** lets the app resolve labels and icons for installed
  packages represented in Usage Access data, including apps without launcher
  entries. This makes attribution readable and supports app selection in
  widgets. It does not grant network access or Usage Access.

AndroidX scheduling and widget components contribute `WAKE_LOCK` (short local
work), `RECEIVE_BOOT_COMPLETED` (restore scheduled work after reboot) and
`ACCESS_NETWORK_STATE` (read connectivity state). These support local refresh
and do not grant network access. netrecorder removes WorkManager's optional
foreground-service component and permission. See
[README.md](README.md#permissions).

## No network, account, cloud, advertising or analytics

The release manifest does **not** request `android.permission.INTERNET`.
netrecorder has no sign-in, cloud sync, remote service, advertising SDK,
third-party analytics, crash-reporting SDK or tracking SDK in its dependency
graph. It does not upload the ledger, usage statistics, package list or device
identifiers.

Downloading an APK or opening project documentation uses the separate browser,
app store or file-transfer tool chosen by the owner; those tools have their own
practices. netrecorder does not perform an in-app update check or phone home.

## Accuracy and system data

Android network statistics can be `PARTIAL`, delayed, bucketed or incomplete
for tethering, VPNs, work profiles, removed users, unusual device accounting and
OEM-specific implementations. The app preserves unknown and partial states
instead of filling them with zero. netrecorder does not access operator,
carrier or billing systems. Its totals are local system estimates and are not
a carrier bill or a guarantee that a bill will match byte for byte.

## Contact and changes

This notice describes the source in this repository as of the effective date.
Questions and privacy-relevant bug reports may be filed through the public issue
tracker at <https://github.com/stushi-oss/netrecorder/issues>. Do not post your
local ledger, device identifiers or other private data in an issue. Material
changes will be documented in this file and the project changelog.
