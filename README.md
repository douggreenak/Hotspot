# Hotspot

A small Android app with a simple on/off switch that starts a Wi-Fi hotspot with a network
name and password you choose.

## Screenshots

| Off | Validation | On |
|---|---|---|
| <img src="screenshots/off.png" width="240"> | <img src="screenshots/error.png" width="240"> | <img src="screenshots/on.png" width="240"> |

Captured from the app running on an Android 16 emulator (version 1.0; version 1.1 adds an "Internet" card with the proxy details).

## How it works

Android doesn't let regular apps set the name/password of the system tethering hotspot, and
local-only hotspots get random credentials. The one public API that accepts both is a
**Wi-Fi Direct group**, so the switch controls that. Android requires the network name to start
with `DIRECT-xx-`, so "MyHotspot" appears as `DIRECT-k7-MyHotspot`.

### Sharing the internet

A Wi-Fi Direct group is only a network; Android doesn't route internet through it, and apps can't
switch on real tethering. So when the hotspot starts, the app also runs a small **HTTP/HTTPS proxy**
on the hotspot's address (port 8282) as a foreground service. Traffic from connected devices goes
out over the phone's own connection (mobile data or Wi-Fi).

The app has a "How it works" guide with per-device steps (Android, iPhone, Windows, Mac) and troubleshooting.

On the other device: join the network, open that network's Wi-Fi settings, set **Proxy → Manual**,
and enter the host and port shown in the app (normally `192.168.49.1` and `8282`).

Limits: only apps that honour the system proxy setting get internet (browsers and most apps do; some
games, VPNs and system services ignore it). It carries TCP web traffic only, no UDP/QUIC or
DNS-over-UDP tricks. For real device-wide tethering use the system hotspot, via the link in the app,
which can't use a custom network name.

The proxy only listens on the hotspot interface and refuses requests to loopback and link-local
addresses.

## Install

Download the APK from the [latest release](../../releases/latest) and open it on your
phone (allow "install unknown apps"), or `adb install <apk>`.
The APK is signed with a debug key.

Requires Android 10 or newer. Asks for Nearby devices permission (Android 13+) or Location (older).

## Build

```
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk` (needs JDK 17 and the Android SDK).
