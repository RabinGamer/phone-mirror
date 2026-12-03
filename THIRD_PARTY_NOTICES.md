# Third-party notices

Phone Mirror bundles or links the following open-source components.

## scrcpy-server 5.0.1

- Project: https://github.com/Genymobile/scrcpy
- Copyright: Romain Vimont and contributors
- License: Apache License 2.0
- Use: pushed to Phone A and executed there; also packaged in the APK assets.

## libadb-android 3.1.1

- Project: https://github.com/MuntashirAkon/libadb-android
- Copyright: 2021 Muntashir Al-Islam
- License: dual GPL-3.0-or-later / Apache-2.0; this project uses the Apache-2.0 option.
- Use: ADB protocol, shell/sync/streams, SPAKE2 pairing.

## spake2-java / spake2-android 2.2.1

- Project: https://github.com/MuntashirAkon/spake2-java
- License: GNU Lesser General Public License v3.0 (LGPL-3.0)
- Use: SPAKE2 password-authenticated key exchange for ADB pairing.
- The library is used as a separately packaged AAR/native shared library. Its
  source is available at the project URL above.

## Conscrypt Android 2.5.3

- Project: https://github.com/google/conscrypt
- Copyright: The Android Open Source Project
- License: Apache License 2.0
- Use: TLS 1.3 and keying-material export during pairing.

## BouncyCastle (bcprov / bcpkix 1.81)

- Project: https://www.bouncycastle.org/
- Copyright: The Legion of the Bouncy Castle Inc.
- License: MIT-style Bouncy Castle License
- Use: generating the self-signed ADB client certificate.

## AndroidX / Kotlin / Kotlin Coroutines

- Projects: https://android.googlesource.com/platform/frameworks/support,
  https://kotlinlang.org/
- Licenses: Apache License 2.0
- Use: Android UI/runtime support and coroutines.

---

The full Apache License 2.0 text is in [LICENSE](LICENSE). Other license texts
are available from the project URLs above.
