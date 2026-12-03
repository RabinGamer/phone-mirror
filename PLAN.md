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
  video=true audio=false control=false \
  tunnel_forward=true send_dummy_byte=false \
  max_size=1280 max_fps=30 video_bit_rate=8000000 cleanup=false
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

---

## 4. Build in small steps

The repository is already at step 5. Each step is small enough to test alone.

| Step | What | Status |
|---|---|---|
| 0 | Android project, single screen, GitHub Actions APK build | **Done** |
| 1 | Stable ADB identity + pairing with a code | **Done** |
| 2 | ADB connect, sync push, shell, start scrcpy-server | **Done** |
| 3 | Open `localabstract` video socket, parse headers | **Done** |
| 4 | MediaCodec H.264 → TextureView, fit/letterbox, rotation | **Done** |
| 5 | Clear errors, status log, stop/cleanup, docs | **Done** |
| 6 | Touch + keyboard control (control socket) | Next |
| 7 | Audio, clipboard, mDNS port discovery, quality presets | Later |
| 8 | Saved-device screen, QR pairing, file transfer, recording | Later |

### What step 6 needs

To add control, start the server with `control=true`. The server then accepts a
second socket after the video socket. Touch messages are a small binary
protocol: type byte, action, pointer id, x, y, width, height, pressure, buttons.
Then map `MotionEvent` coordinates from the letterboxed view back to Phone A's
video coordinates. Keyboard text and key events follow the same idea.

This MVP intentionally sets `control=false` so there is only one socket to get
right first.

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
5. Enter that connect port and tap **Connect and mirror**.
6. If Phone A asks to allow USB debugging, tap **Allow**.
7. The screen should appear after the server starts (usually 2–5 seconds).

The phone being mirrored must stay awake and connected. Turning Wireless
debugging off and on again changes the connect port.

---

## 7. Known limits of this MVP

- **Video only.** No touch/keyboard control yet (step 6), no audio.
- Manual ports. No mDNS auto-discovery yet.
- Fixed video settings: max 1280 px, 30 fps, 8 Mbps, H.264.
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
  MainActivity.kt       IP / ports / code, pairing
  MirrorActivity.kt     full-screen TextureView, lifecycle
  MirrorSession.kt      connect → push → start → video socket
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
