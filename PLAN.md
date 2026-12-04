# PLAN — Phone Mirror

An Android app (on **Phone B**) that works like a small scrcpy PC client: it
pairs with **Phone A** using Android Wireless debugging, connects over Wi-Fi,
runs the official `scrcpy-server.jar` on Phone A, receives H.264 video and shows
it with `MediaCodec`.

This file explains the research, the design, the build steps, and what is still
missing.

---

## 1. The goal in one picture

```text
 Phone A (the phone being mirrored)
 ┌──────────────────────────────────────────────┐
 │ Developer options → Wireless debugging       │
 │  • pairing port + 6-digit code               │
 │  • connect port                              │
 │                                              │
 │ adbd (ADB daemon)                            │
 │   ├─ shell service                           │
 │   ├─ sync service (file push)                │
 │   └─ localabstract:scrcpy_xxxxxxxx           │
 │          ↑                                   │
 │   scrcpy-server.jar (H.264 encoder)          │
 └──────────────┬───────────────────────────────┘
                │ Wi-Fi (TCP, TLS after pairing)
                │
 Phone B (this app)                             │
 ┌──────────────▼───────────────────────────────┐
 │ 1. Pair with code   (SPAKE2 + TLS 1.3)       │
 │ 2. Connect + ADB auth                        │
 │ 3. Push scrcpy-server.jar                    │
 │ 4. Start server with app_process             │
 │ 5. Open the video socket                     │
 │ 6. Read frames → MediaCodec → TextureView    │
 └──────────────────────────────────────────────┘
```

No PC and no adb server are involved. The phone speaks the ADB protocol
directly to Phone A.

---

## 2. Research: what already exists

### 2.1 ADB libraries

| Project | Pairing? | Notes |
|---|---|---|
| [dadb](https://github.com/mobile-dev-inc/dadb) (Kotlin) | **No** | Very nice API, used by Maestro. `adb pair` is still an open request ([issue #25](https://github.com/mobile-dev-inc/dadb/issues/25)). Good for USB/`tcpip:5555`, not enough for Wireless debugging. |
| [libadb-android](https://github.com/MuntashirAkon/libadb-android) | **Yes** | Android ADB client with SPAKE2/TLS pairing, shell, sync and direct `localabstract` streams. Dual GPL-3.0/Apache-2.0. Published on JitPack. **Chosen.** |
| [AdbLib](https://github.com/DeviceFarmer/AdbLib) | No | Older Java ADB library. Useful reference, but predates Android 11 pairing. |
| `adb` binary / adb server | n/a | Cannot be shipped and run normally from an Android app, and the ADB *server* is a PC-side program. Speaking ADB directly is cleaner. |

### 2.2 Existing Android scrcpy clients

| Project | What it shows |
|---|---|
| [Miuzarte/ScrcpyForAndroid](https://github.com/Miuzarte/ScrcpyForAndroid) | A mature, actively maintained Android scrcpy client. Full of features (audio, input, clipboard, mDNS). Large codebase with a native core. Used here as a UX and feature reference, not copied. |
| [dhun2666/scrcpy-client-for-android](https://github.com/dhun2666/scrcpy-client-for-android) | Apache-2.0 Android client for scrcpy 5.0.1 over Wireless debugging. It vendors libadb and confirms the same SPAKE2/TLS + `localabstract` approach. |
| [NetrisTV/ws-scrcpy](https://github.com/NetrisTV/ws-scrcpy) | Web client. Useful for understanding the video protocol. |
| [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy) | Official server and the protocol document (`doc/develop.md`). |

The important finding: on a *PC*, scrcpy asks the local **adb server** to set up
a forward. On Android we have no adb server, but we do not need one: after
starting the server we can open the abstract socket ourselves with an ADB
`OPEN localabstract:scrcpy_<scid>` request. That is the key trick.

### 2.3 Versions and licenses

- **scrcpy-server 5.0.1** (official release, Apache-2.0), pinned.
  The server refuses to run with a client version other than its own.
- **libadb-android 3.1.1** (Apache-2.0 option), plus:
  - **spake2-android 2.2.1** (LGPL-3.0) — pairing crypto.
  - **Conscrypt Android 2.5.3** (Apache-2.0) — TLS 1.3 key export.
  - **BouncyCastle** (MIT) — self-signed ADB certificate generation.
- The app code in this repository is Apache-2.0.

---

## 3. How the app works

### Step 1 — Pair

Phone A shows a **pairing port** and a **6-digit code**. The app generates one
RSA key + self-signed certificate and keeps them in its private files. It opens
a TLS connection to the pairing port, exchanges the code with SPAKE2, and sends
its public key. Phone A now trusts that key.

> The pairing dialog must stay open while pairing. After it closes, the pairing
> port stops accepting connections.

### Step 2 — Connect

Phone A's Wireless debugging screen shows a different **connect port**. The app
opens a TCP connection and speaks ADB. On Android 11+ the daemon asks for TLS
(`A_STLS`); libadb upgrades the socket and authenticates with the certificate
from step 1. Usually no "Allow USB debugging?" dialog appears because the key
was already trusted during pairing. If it does appear, tap **Allow**.

### Step 3 — Push and start the server

- Push `scrcpy-server.jar` from the APK assets to
  `/data/local/tmp/scrcpy-server.jar` using ADB's `sync:` service.
- Run it through the ADB `shell:` service:

```text
CLASSPATH=/data/local/tmp/scrcpy-server.jar app_process / \
  com.genymobile.scrcpy.Server 5.0.1 \
  scid=<random hex> log_level=info \
  video=true audio=false control=true \
  tunnel_forward=true send_dummy_byte=false \
  max_size=1280 max_fps=30 video_bit_rate=8000000 cleanup=true
```

`tunnel_forward=true` means the server creates
`localabstract:scrcpy_<scid>` and waits for us. That is why no `adb forward` is
needed.

### Step 4 — Read the video protocol

With `audio=false`, the video socket is the first socket. The server sends:

```text
64 bytes   device name (UTF-8, zero padded)
4 bytes    codec id, big-endian ("h264" = 0x68323634)

then a sequence of 12-byte headers:

Session packet (rotation / new capture):
  byte 0 bit 7 = 1
  bytes 4..7   = width
  bytes 8..11  = height

Media packet:
  byte 0 bit 6 = configuration packet (SPS/PPS)
  byte 0 bit 5 = key frame
  bits 0..60   = PTS in microseconds
  bytes 8..11  = payload size
```

### Step 5 — Decode

`MediaCodec` is configured for `video/avc` at the session width/height, with the
`TextureView`'s `Surface` as output. Configuration packets are queued with
`BUFFER_FLAG_CODEC_CONFIG`; key frames get `BUFFER_FLAG_KEY_FRAME`. A small
queue decouples network reads from decoding, and old frames are dropped when
the queue is full so latency stays low.

When Phone A rotates, the server sends a new session packet. The decoder is
recreated with the new size and the video is letterboxed on screen.

### Step 6 — Control socket and touch

With `control=true` the server accepts a **second** socket, right after the
video socket. The client must open both before it starts reading video, because
the server waits for the control connection before sending the device name.

Control messages are written to the second socket as big-endian binary:

```text
touch  (32 bytes): u8 type=2, u8 action, i64 pointerId,
                   i32 x, i32 y, u16 screenW, u16 screenH,
                   u16 pressure, i32 actionButton, i32 buttons
key    (14 bytes): u8 type=0, u8 action, i32 keycode, i32 repeat, i32 meta
text   (5 + n)   : u8 type=1, i32 byteLength, UTF-8 bytes
scroll (21 bytes): u8 type=3, i32 x, i32 y, u16 screenW, u16 screenH,
                   i16 hScroll, i16 vScroll, i32 buttons
display power (2): u8 type=10, u8 on
rotate     (1 byte): u8 type=11
```

`x`, `y`, `screenW` and `screenH` are in **video pixels**. The server maps them
to the real device size and rotation itself. A touch on Phone B is therefore
transformed with the inverse of the letterbox matrix before it is sent.

Implemented controls:

- Single-finger tap, drag and long-press.
- Two-finger gestures (pinch, multi-finger taps) using Android pointer ids.
- On-screen **Back**, **Home**, **Recent**, **Rotate**, **Power** and **Shot**
  buttons.
- **Screen off** sends `TYPE_SET_DISPLAY_POWER` with `on=false`, so Phone A's
  panel goes dark while the encoder keeps running. Ending the session sends
  `on=true` and the server is started with `cleanup=true`, so the display is
  never left dark.
- A dedicated writer coroutine serializes messages so touch events never block
  the UI thread.

### Step 7 — 0.3 quality-of-life features

- **Saved devices + retry.** A host/port/name is saved after the first video
  frame arrives. Tapping it fills the form and connects again. A dropped
  connection is rebuilt with exponential backoff (1, 2, 4, 8, 15, then 30
  seconds, capped). Authentication and pairing failures stop the retry loop.
- **Quality presets.** Low (720 px / 15 fps / 2 Mbps), Medium (1280 px / 30 fps
  / 8 Mbps), High (1920 px / 60 fps / 16 Mbps), or a custom value. Settings are
  saved and used when the next session starts.
- **View modes.** Follow Phone B (automatic), force landscape, or match Phone
  A's current video orientation. The video is always letterboxed without
  stretching.
- **Screenshots.** `TextureView.getBitmap()` captures the current frame and
  saves a PNG through `MediaStore` (Android 10+) or the app's Pictures folder
  (Android 8–9).

Still to add: hardware keyboard passthrough, clipboard sync, recording, and file
transfer (0.4); audio forwarding, mDNS discovery and file pull (0.5).

---

## 4. Build in small steps

The repository is now at step 6. Each step is small enough to test alone.

| Step | What | Status |
|---|---|---|
| 0 | Android project, single screen, GitHub Actions APK build | **Done** |
| 1 | Stable ADB identity + pairing with a code | **Done** |
| 2 | ADB connect, sync push, shell, start scrcpy-server | **Done** |
| 3 | Open `localabstract` video socket, parse headers | **Done** |
| 4 | MediaCodec H.264 → TextureView, fit/letterbox, rotation | **Done** |
| 5 | Clear errors, status log, stop/cleanup, docs | **Done** |
| 6 | Control socket, touch/multi-touch, Back/Home/Recent/Rotate | **Done** |
| 7 | Saved devices, retry, power/screen-off, quality, view modes, screenshots (0.3) | **Done** |
| 8 | Keyboard, clipboard, recording, file push (0.4) | Next |
| 9 | Audio, mDNS discovery, file pull (0.5) | Later |

---

## 5. Build the APK without a PC

1. Create a new **empty GitHub repository**.
2. Put this folder in it and push:

   ```bash
   git init -b main
   git add .
   git commit -m "Phone Mirror MVP"
   git remote add origin https://github.com/YOUR_NAME/YOUR_REPO.git
   git push -u origin main
   ```

   The `scrcpy-server.jar` is deliberately **not** committed. The workflow
   downloads the exact 5.0.1 file and checks its SHA-256 before building.

3. Open the repository's **Actions** tab → **Build APK** → wait for the green
   check. It also runs automatically on every push and pull request.
4. Open the finished run, download the **phone-mirror-debug-apk** artifact
   (a zip), unzip it, and install `app-debug.apk` on Phone B.

   Android will ask to allow installing unknown apps. The APK is debug-signed,
   which is fine for personal use.

The workflow installs Java 17, Android SDK 35, downloads the server, runs
`./gradlew assembleDebug`, and uploads the APK.

Local build (only if you have a computer with Java 17 + Android SDK 35):

```bash
./scripts/fetch-scrcpy-server.sh
./gradlew assembleDebug
```

---

## 6. Use the app

On **Phone A**:

1. Connect both phones to the **same Wi-Fi** network.
2. Enable **Developer options** and **Wireless debugging**.
3. Tap **Pair device with pairing code**. Note the IP, pairing port and code.

On **Phone B**:

1. Open Phone Mirror.
2. Enter the IP, pairing port and 6-digit code. Tap **Pair**.
3. Wait for "Paired successfully".
4. Close the pairing dialog on Phone A. The Wireless debugging screen now shows
   a **connect port**.
5. Optionally open **Video quality** and choose a preset or custom values.
6. Enter that connect port and tap **Connect and mirror**.
7. If Phone A asks to allow USB debugging, tap **Allow**.
8. The screen should appear after the server starts (usually 2–5 seconds).

After a successful connection, Phone A appears under **Saved devices** on the
main screen. Tap it to reconnect. Long-press it to forget it. Turning Wireless
debugging off and on again changes the connect port, so update the port once
before tapping the saved device.

The phone being mirrored must stay awake and connected. While mirroring, the
bottom bar offers **Power**, **Screen off**, **Shot** (screenshot) and **View**
(orientation mode). The display is restored when you close the mirror.

---

## 7. Known limits of this MVP

- **Touch and navigation only.** No hardware keyboard, clipboard, recording or
  audio yet.
- Manual ports. No mDNS auto-discovery yet. A saved device only reconnects by
  itself while Phone A keeps the same connect port; after a reboot the port
  usually changes and must be entered again.
- Retries use the same port and back off to 30 seconds. Pairing/auth errors
  stop the loop instead of retrying.
- Video is always H.264. Quality presets are applied when a session starts, not
  to an already-running session.
- Android 8.0+ on Phone B (the app), Android 11+ on Phone A for pairing.
- Some vendor ROMs kill background network connections. Keep the app in the
  foreground and disable battery optimization for it.
- Two phones on the same Wi-Fi is required; guest Wi-Fi / AP isolation blocks it.
- The debug APK is for personal testing, not Play Store distribution.

---

## 8. Troubleshooting

| Symptom | Likely cause |
|---|---|
| Pairing fails immediately | Wrong pairing port, dialog closed, wrong code, or phones on different networks. |
| Pairing succeeds but connect times out | Using the pairing port instead of the connect port, or the port changed. |
| "Could not open localabstract:scrcpy_…" | scrcpy-server failed to start. The app shows the tail of the server log. Check Android version and that the asset exists. |
| "Allow USB debugging?" keeps appearing | Pairing key was not stored. Forget Phone A's pairing and pair again. |
| Saved device keeps failing | Phone A's connect port changed after a reboot or Wireless debugging toggle. Enter the new port once. |
| "Connection lost… Retrying in …" forever | Phone A is off-network or the port is wrong. Check Wi-Fi and the connect port; pairing errors stop retrying automatically. |
| Screen off leaves Phone A dark | Close the mirror and reconnect once. The app sends power-on on exit and the server is started with `cleanup=true`. |
| Screenshot is black | The app is showing DRM-protected content, or no frame has arrived yet. |
| Black screen but no error | Codec/decoder issue. Try reconnecting; check `logcat` for `scrcpy-decoder`. |
| Video is rotated or stretched | Rotation is handled by session packets; if the app is letterboxing, that is expected. |

---

## 9. Security notes

ADB is a powerful debugging interface. This app only talks to a phone that the
user explicitly paired, and it stores its private key in the app's private
storage. Still:

- Only pair with phones you own or are allowed to control.
- Use a trusted private Wi-Fi network. Do not expose ADB ports to the internet.
- The pairing code is short-lived; do not share it.
- Anyone with the app's private key and network access to Phone A could control
  it, so protect Phone B with a screen lock.
- Uninstalling the app deletes the key; Phone A keeps the old authorization
  until you remove it in Wireless debugging settings.

---

## 10. File map

```text
app/src/main/java/dev/phonemirror/app/
  MainActivity.kt       IP / ports / code, pairing, saved devices, quality
  MirrorActivity.kt     full-screen TextureView, touch, controls, screenshots
  MirrorSession.kt      connect → push → start → video + control, retry loop
  ControlProtocol.kt    scrcpy 5.0.1 touch/key/text/scroll/power serialization
  AppPrefs.kt           saved devices, quality presets and view mode
  RetryPolicy.kt        reconnect backoff delays
  AdbIdentity.kt        RSA key + self-signed certificate
  SyncPush.kt           minimal ADB sync file push
  ScrcpyProtocol.kt     5.0.1 header parsing
  VideoDecoder.kt       MediaCodec H.264 decoder

.github/workflows/build.yml   builds the APK on GitHub
scripts/fetch-scrcpy-server.sh downloads the pinned server
```

---

## 11. Sources

- scrcpy protocol: <https://github.com/Genymobile/scrcpy/blob/master/doc/develop.md>
- scrcpy server source: <https://github.com/Genymobile/scrcpy/tree/v5.0.1/server>
- libadb-android: <https://github.com/MuntashirAkon/libadb-android>
- dadb (pairing gap): <https://github.com/mobile-dev-inc/dadb/issues/25>
- ScrcpyForAndroid: <https://github.com/Miuzarte/ScrcpyForAndroid>
- scrcpy-client-for-android: <https://github.com/dhun2666/scrcpy-client-for-android>
