# Phone Mirror

Mirror another Android phone from your Android phone, over Wi-Fi, without a PC.

Phone Mirror is a small scrcpy client for Android. It pairs with Phone A using
Android 11+ Wireless debugging, pushes the official `scrcpy-server.jar`, opens
the video socket directly over ADB, and decodes H.264 with `MediaCodec` into a
full-screen view.

> This is an early build with **touch, navigation, quality presets and quick
> reconnect**. Audio, a full keyboard and clipboard sync are still on the
> roadmap. See [PLAN.md](PLAN.md) for the design, research and roadmap.

## Features

- Pair with a 6-digit Wireless debugging code (SPAKE2 + TLS 1.3).
- Connect directly over ADB/TCP, no adb server and no PC.
- Pushes and runs the official scrcpy 5.0.1 server.
- Low-latency H.264 decoding with `MediaCodec`.
- Touch input on Phone A: tap, drag, long-press and two-finger gestures.
- On-screen **Back**, **Home**, **Recent**, **Rotate**, **Power** and **Shot**
  buttons.
- **Screen off** keeps mirroring while Phone A's display is dark.
- **Saved devices** for one-tap reconnect, plus automatic retry with backoff
  after a dropped connection.
- **Video quality presets** (Low / Medium / High) and a custom resolution, FPS
  and bitrate option.
- **View modes**: follow Phone B, force landscape, or match Phone A's video
  orientation.
- **Screenshots** are saved to Phone B's Pictures/PhoneMirror folder.
- Handles rotation and letterboxes the video correctly.
- GitHub Actions workflow builds the APK for you.

## Requirements

- **Phone B** (the app): Android 8.0 or newer.
- **Phone A** (mirrored): Android 11 or newer for Wireless debugging.
- Both phones on the same Wi-Fi network.
- Phone A: Developer options and Wireless debugging enabled.

## Build the APK with GitHub Actions (no PC)

1. Push this repository to GitHub.
2. Open **Actions → Build APK**.
3. Wait for the run to finish, then download the
   **phone-mirror-debug-apk** artifact.
4. Unzip it and install `app-debug.apk` on Phone B.

The workflow downloads the pinned scrcpy-server 5.0.1 release and verifies its
SHA-256 before building. The server file is not committed to the repository.

## Use

On Phone A:

1. Open **Developer options → Wireless debugging**.
2. Tap **Pair device with pairing code** and keep the dialog open.

On Phone B:

1. Enter Phone A's IP, the pairing port and the 6-digit code. Tap **Pair**.
2. After pairing, close the dialog on Phone A.
3. Enter the **connect port** shown on the Wireless debugging screen.
4. Tap **Connect and mirror**. Tap **Allow** on Phone A if asked.

The first frame usually appears within a few seconds. Tap the mirrored screen to
control Phone A. The buttons along the bottom send Back, Home, Recent, Rotate,
Power and Shot (screenshot). **Screen off** turns Phone A's display off while
keeping the mirror alive; the display is restored when the session ends.

A successful connection is saved. Next time, tap the saved device on the main
screen to reconnect. Choose **Video quality** before connecting; the setting
applies to the next session. If the connection drops, the app retries with
increasing delays (1 s, 2 s, 4 s … up to 30 s) and stops for pairing or
authentication errors.

## Local build

Needs Java 17 and Android SDK 35:

```bash
./scripts/fetch-scrcpy-server.sh
./gradlew assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

## Limitations

- No audio, hardware-keyboard passthrough or clipboard sync yet.
- The connect port changes when Wireless debugging is restarted, so a saved
  device only reconnects automatically while that port stays the same. mDNS
  discovery is planned.
- Network drops are retried, but a changed port needs a fresh connect.
- Some DRM-protected apps appear black in the mirror and in screenshots.
- Debug-signed APK for personal use.

## Security

ADB gives powerful access to the mirrored phone. Only pair devices you own or
are authorized to control, use a trusted private network, and do not expose ADB
ports to the internet. The app keeps its ADB private key in its private storage.

## License

The app code is licensed under Apache-2.0. It uses the official scrcpy server
(Apache-2.0), libadb-android (Apache-2.0), Conscrypt (Apache-2.0), BouncyCastle
(MIT) and spake2-android (LGPL-3.0). See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
