# netrecorder

**netrecorder v0.6.0 — first GitHub Early Preview**

netrecorder is a local-first Android network-usage ledger. It uses Android's
system statistics to show recorded cellular and Wi-Fi use, per-app rankings,
period trends and home-screen widgets. Its installable release identity is
`app.trafficlight.ledger`, with the label **netrecorder**.

This is an early preview of an independently distributed modified version of
[Traffic Light](https://github.com/leekleak/traffic-light), licensed under
GPLv3. It is distributed through GitHub Releases, not Google Play.

## What it does

- Keeps a local ledger of recorded cellular and Wi-Fi usage for a natural day,
  week, month, year and all recorded history.
- Distinguishes confirmed totals, today's provisional observation and missing
  or partial coverage. Missing evidence is not displayed as zero.
- Shows per-app usage attribution and explicitly separates unattributed or
  system-level differences from app totals.
- Offers compact and wide layouts, light/dark themes, dynamic color where the
  platform supports it, and an adaptive Material 3 interface.
- Provides 2×2, 4×2 and 4×4 Glance app widgets with light/dark presentation.
- Uses WorkManager for local background collection and refresh.

## Requirements and install

Android 9 (API 28) or newer is the declared minimum. The v0.6.0 preview was
exercised on emulator API 36 and API 37 only.

1. Download `netrecorder-v0.6.0.apk` from the GitHub Release and verify it with
   the accompanying `SHA256SUMS.txt` if desired.
2. On Android, allow installation from the app or browser you use to download
   the APK, then install it. Android may warn that the source is not a store.
3. Open **netrecorder**, read the onboarding explanation and choose **前往系统设置授权**.
   Grant Usage Access in Android settings, then return to the app. A first
   observation begins when authorization is recorded; earlier time is unknown.
4. Long-press the home screen, choose widgets, and add a netrecorder 2×2, 4×2
   or 4×4 widget if desired.

Documentation links in this repository do not require the app to access the
internet. The release APK itself has no `INTERNET` permission.

## Privacy and limitations

netrecorder has no account, cloud service, advertising, analytics or tracking
SDK, and does not transmit the ledger. Usage history and settings live in the
app's private on-device storage. Android backup is disabled, so uninstalling
the app, clearing its storage, resetting the device or losing the device can
erase history; ledger history is not transferred to a new phone.

See [PRIVACY.md](PRIVACY.md) for the full data-handling description and
permission purposes.

Android system statistics are a device-local estimate and can be incomplete
(`PARTIAL`), delayed, bucketed or affected by tethering, VPN, profiles and
manufacturer changes. netrecorder does not read carrier records and its totals
are **not a carrier bill or a guaranteed byte-for-byte match** to one. Uninstall
does not erase Android's own external usage records maintained by the OS.

This Early Preview has been tested only on emulator API 36/37. Physical-device
behavior and API 28–30 are not verified, and no OEM-specific behavior is
guaranteed. Gaps are expected to be reported as gaps.

## Permissions

The release declares five permissions. The product-controlled permissions are:

- `PACKAGE_USAGE_STATS` (Usage Access): read Android's per-UID network usage
  observations. It is granted through the special system settings screen; it
  is not a normal runtime network permission.
- `QUERY_ALL_PACKAGES`: resolve installed application labels and icons for the
  UIDs found in system usage data, including apps without a launcher entry.
  This broad package-visibility permission is used for attribution and display;
  it grants neither Usage Access nor network access.

The remaining three permissions come from the AndroidX scheduling/components
used by the app: `WAKE_LOCK` lets WorkManager finish short local work,
`RECEIVE_BOOT_COMPLETED` lets it restore scheduled work after a reboot, and
`ACCESS_NETWORK_STATE` allows AndroidX components to read connectivity state.
None grants network access. netrecorder removes WorkManager's optional
foreground-service permission and component in its manifest merge. The exact
permission list of a release APK can be inspected with `aapt2 dump permissions`
or `apkanalyzer`. netrecorder does not request `INTERNET`.

## Local data and updates

The ledger lives in the app sandbox. `clear data` or uninstall removes it.
Android system backup is turned off to keep the ledger on this installation.
Revoking Usage Access pauses new observation; previously recorded history
remains visible and can be deleted by clearing app data.

Later GitHub APKs must use the same production certificate to update this
installation. The release notes and this repository publish the certificate
SHA-256 fingerprint for verification. Debug builds signed with the Android
debug key use a `.debug` package suffix and are not upgrades for the release.

## Build from source

Requirements: JDK 17, an Android SDK with compile/target API 37 and build-tools
able to sign the result, plus network access for Gradle dependencies. A Gradle
wrapper is included. Point Gradle at the SDK with `ANDROID_HOME` or an
untracked `local.properties` containing `sdk.dir`.

Run the public tree's tests and debug build:

```sh
./gradlew --no-configuration-cache \
  :ledger-model:test :ledger-data:testDebugUnitTest \
  :ledger-android:testDebugUnitTest :app-ledger:testDebugUnitTest \
  :app-ledger:assembleDebug
```

The debug APK is `app-ledger/build/outputs/apk/debug/app-ledger-debug.apk` and
uses the normal Android debug key with package `app.trafficlight.ledger.debug`.

Release signing is supplied only through the process environment:

```sh
export NETRECORDER_KEYSTORE_PATH=/secure/path/to/netrecorder-release.p12
export NETRECORDER_KEY_ALIAS=netrecorder
# Read the password from an OS credential store into the environment without
# printing it. Do not put it in a source file, Gradle property or shell script.
export NETRECORDER_KEYSTORE_PASSWORD="$(your-secret-manager read-command)"
./gradlew --no-configuration-cache :app-ledger:assembleRelease
```

No keystore or password is included in this repository. If none of the three
variables is set, `assembleRelease` produces an unsigned artifact and never
falls back to the debug key. Supplying only some variables fails configuration.
Gradle's configuration cache is disabled for these builds so signing secrets
are not written to its cache. The signed APK is written to
`app-ledger/build/outputs/apk/release/app-ledger-release.apk`; R8 output and its
mapping are under `app-ledger/build/outputs/mapping/release/`.

## Source, licence and upstream

- Source: <https://github.com/stushi-oss/netrecorder>
- Licence: GNU General Public License version 3.0 (GPLv3), in [LICENSE](LICENSE).
- Upstream: [Traffic Light](https://github.com/leekleak/traffic-light), also
  GPLv3. netrecorder is an independently branded and modified derivative. The
  public tree keeps the ledger modules needed by the netrecorder application
  and omits unrelated Traffic Light apps, integrations and experimental tools.
- Attribution and dependency notices: [NOTICE](NOTICE) and
  [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
- Release history: [CHANGELOG.md](CHANGELOG.md).

netrecorder is free software: you may redistribute and/or modify it under
GPLv3. It is provided without warranty, including without the implied warranties
of merchantability or fitness for a particular purpose.
