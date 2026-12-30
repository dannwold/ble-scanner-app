# BLE Scanner

A small native Android app (Kotlin + Jetpack Compose) for scanning nearby
Bluetooth Low Energy devices and inspecting them over GATT.

Package: `com.dannwold.blescanner` · minSdk 26 (Android 8.0) · target/compile SDK 34

## What it does

- **Scan** for nearby BLE devices with Start/Stop. Devices are deduplicated by
  MAC address, RSSI updates live, and the list is sorted strongest signal first.
- Each row shows the advertised name (or "Unknown"), MAC address, RSSI in dBm
  with a signal-strength bar indicator, connectable flag, last-seen time,
  advertised service UUIDs, and manufacturer data when present.
- **Filter** the list by name, MAC address, or service UUID.
- **Tap a device** for a detail screen with the full advertisement: service
  UUIDs, manufacturer data, service data, TX power, advertise flags, and the
  raw advertisement bytes in hex.
- **Connect** over GATT, discover services, and browse every service and
  characteristic with its properties (READ / WRITE / NOTIFY / …).
- **Read** any readable characteristic and see the value as hex and UTF-8.
- Clean disconnect, and clear states for Bluetooth being off or permission
  being denied.

## Permissions explained

- **Android 12+:** `BLUETOOTH_SCAN` (with `neverForLocation`, so scan results
  are not used to derive your location) and `BLUETOOTH_CONNECT`. Android shows
  these as the "Nearby devices" permission.
- **Android 11 and below:** `ACCESS_FINE_LOCATION`, which older Android
  versions require before an app may receive BLE scan results. The app does
  not track, store, or send your location anywhere.
- No internet permission, no accounts, no analytics. Everything stays on-device.

## Build

Requirements: JDK 17 and the Android SDK (platform 34, build-tools 34).

```sh
./gradlew assembleDebug
```

The debug APK lands at:

```
app/build/outputs/apk/debug/app-debug.apk
```

Point Gradle at your SDK with a `local.properties` file (not committed):

```
sdk.dir=/path/to/Android/sdk
```

## Install the APK on a phone

1. Copy `app-debug.apk` (or `BLE-Scanner-debug.apk`) to the phone.
2. Tap it. Android will ask you to allow installing unknown apps for the app
   you opened it from (Files, Chrome, etc.) — allow it, then install.
3. Open **BLE Scanner**, grant the Nearby devices permission, turn Bluetooth
   on, and tap **Start scan**.

This is a debug build signed with the standard Android debug key, so it
installs fine for personal use but is not a Play Store release build.

## GitHub Actions

`.github/workflows/build.yml` builds the debug APK on every push (and on
manual dispatch) and uploads it as the `BLE-Scanner-debug-apk` artifact, so
you can download fresh APKs from the Actions tab without building locally.
