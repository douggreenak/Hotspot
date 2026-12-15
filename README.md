# Hotspot

A small Android app with a simple on/off switch that starts a Wi-Fi hotspot with a network
name and password you choose.

## Screenshots

| Off | Validation | On |
|---|---|---|
| <img src="screenshots/off.png" width="240"> | <img src="screenshots/error.png" width="240"> | <img src="screenshots/on.png" width="240"> |

Captured from the app running on an Android 16 emulator.

## How it works

Android doesn't let regular apps set the name/password of the system tethering hotspot, and
local-only hotspots get random credentials. The one public API that accepts both is a
**Wi-Fi Direct group**, so the switch controls that. Android requires the network name to start
with `DIRECT-xx-`, so "MyHotspot" appears as `DIRECT-k7-MyHotspot`.

**Limitation:** this network does not route the phone's mobile data. To share mobile internet,
use the "open system hotspot settings" link in the app (you can set a name and password there too).

## Install

Download `hotspot-1.0.apk` from the [latest release](../../releases/latest) and open it on your
phone (allow "install unknown apps"), or `adb install hotspot-1.0.apk`.
The APK is signed with a debug key.

Requires Android 10 or newer. Asks for Nearby devices permission (Android 13+) or Location (older).

## Build

```
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk` (needs JDK 17 and the Android SDK).
