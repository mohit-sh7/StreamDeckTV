<div align="center">

<img src="app/src/main/res/drawable-xhdpi/tv_banner.png" alt="StreamDeckTV banner" width="320">

# StreamDeckTV

**The web on your TV, built for the remote: a lightweight launcher and browser for Android TV and Google TV.**

![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![Android](https://img.shields.io/badge/Android-API%2024%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Rust](https://img.shields.io/badge/Rust-adblock--rust-000000?style=for-the-badge&logo=rust&logoColor=white)
![License](https://img.shields.io/badge/License-All%20Rights%20Reserved-red?style=for-the-badge)
![Version](https://img.shields.io/badge/Version-1.7.3-2FD57A?style=for-the-badge)

[Demo](#demo) · [Features](#features) · [Quick Start](#quick-start) · [Architecture](#architecture)

</div>

---

## Demo

![StreamDeckTV opening animation](assets/splash.gif)

### Screenshots

<table>
<tr>
<td width="50%" align="center"><img src="assets/home-dot-style.png" alt="Home: Dot style" width="100%"><br><sub><b>Home: Dot style</b></sub></td>
<td width="50%" align="center"><img src="assets/home-glass.png" alt="Home: Glass" width="100%"><br><sub><b>Home: Glass</b></sub></td>
</tr>
<tr>
<td width="50%" align="center"><img src="assets/browsing.png" alt="Browsing with the floating toolbar" width="100%"><br><sub><b>Browsing with the floating toolbar</b></sub></td>
<td width="50%" align="center"><img src="assets/tv-shields.png" alt="TV Shields" width="100%"><br><sub><b>TV Shields</b></sub></td>
</tr>
<tr>
<td colspan="2" align="center"><img src="assets/design-picker.png" alt="Design picker" width="50%"><br><sub><b>Design picker</b></sub></td>
</tr>
<tr>
<td width="50%" align="center"><img src="assets/phone-remote-cursor.png" alt="Phone remote in cursor mode" width="60%"><br><sub><b>Phone remote: Cursor</b></sub></td>
<td width="50%" align="center"><img src="assets/phone-remote-dpad.png" alt="Phone remote in D-pad mode" width="60%"><br><sub><b>Phone remote: D-pad</b></sub></td>
</tr>
</table>

## Features

- **Remote-first navigation:** Spatial D-pad focus, an on-screen cursor and TV Mode for easier reading from the sofa.
- **TV Shields:** Ad and tracker blocking with EasyList, EasyPrivacy, uBlock Origin lists and your own HTTPS filters. Hotstar blocking is off by default.
- **Native playback:** Detected HLS, DASH and direct video streams can open in a Media3 ExoPlayer screen.
- **Phone Remote:** Scan a QR code to type and control the TV from a phone on the same network.
- **13 designs:** Switch the whole layout and look, from Cinema Rows to Terminal, with a choice of wallpapers.
- **Extensions and shortcuts:** Built-in page tweaks, custom userscripts and launcher tiles for YouTube TV, Hotstar, Plex and Twitch.

## Architecture

```mermaid
flowchart LR
    Remote([TV remote]) --> Main[MainActivity]
    Phone([Phone browser]) -->|LAN HTTP + session token| Server[PhoneRemoteServer]
    Server --> Main
    Main --> Home[HomeRenderer]
    Main --> Web[WebView tabs]
    Web --> Shields{AdBlocker}
    Shields -->|blocked| Stub[Substitute response]
    Shields -->|allowed| Net[(Web)]
    Shields -.->|native engine if built| Rust[adblock-rust via JNI]
    Web --> Sniffer[StreamSniffer]
    Sniffer -->|stream opened by user| Player[NativePlayerActivity]
    Ext[ExtensionManager] -->|CSS and JS| Web
```

## Tech Stack

| Category | Technology | Purpose |
|---|---|---|
| Language | Kotlin 2.0.21, Java 17 target | Application code |
| TV UI | AndroidX Leanback 1.0.0, TVProvider 1.0.0, Material 1.12.0 | TV interface and home screen channel |
| Web engine | Android WebView, AndroidX WebKit 1.12.1 | Browsing and page scripts |
| Video | Media3 ExoPlayer 1.5.1 | HLS and DASH playback |
| Blocking | Rust `adblock` 0.13.9, `jni` 0.21 | Native filter matching, with Kotlin fallback |
| Pairing | ZXing 3.5.3 | QR code generation |
| Testing | JUnit 4.13.2, Robolectric 4.14.1 | JVM unit tests |
| Build and CI | Gradle 8.9, Android Gradle Plugin 8.7.3, GitHub Actions | Tests, APK builds, tagged releases |

## Quick Start

**Requirements:** JDK 17 and Android SDK 35. The app runs on Android 7.0 (API 24) or later.

```bash
git clone https://github.com/mohit-sh7/StreamDeckTV.git
cd StreamDeckTV
./gradlew assembleDebug
```

Install on a device or emulator with ADB enabled:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows PowerShell, use `.\gradlew.bat` in place of `./gradlew`.

Run the tests:

```bash
./gradlew testDebugUnitTest
```

### Optional: native ad-block engine

Without this step, the app uses its Kotlin engine. Building the Rust library needs Rust and the Android NDK.

```bash
rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android
cargo install cargo-ndk --locked
RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384" cargo ndk \
  --manifest-path native/adblock-jni/Cargo.toml \
  -t armeabi-v7a -t arm64-v8a -t x86 -t x86_64 \
  -o app/src/main/jniLibs build --release
```

Then run `./gradlew assembleDebug` again.

### Release builds

```bash
./gradlew assembleRelease
```

<details>
<summary>Environment Variables</summary>

<br>

No `.env` file is used. These are needed only for signing release builds. Without `RELEASE_KEYSTORE_PATH`, no release signing is configured.

| Variable | Description |
|---|---|
| `RELEASE_KEYSTORE_PATH` | Path to your keystore file |
| `RELEASE_KEYSTORE_PASSWORD` | Keystore password |
| `RELEASE_KEY_ALIAS` | Alias of the signing key |
| `RELEASE_KEY_PASSWORD` | Password for that key |

In GitHub Actions, store the last three as repository secrets, plus `RELEASE_KEYSTORE_BASE64` (the keystore, Base64-encoded). The workflow sets the path itself. Without the keystore secret, CI builds a debug APK.

</details>

## Project Structure

```text
StreamDeckTV/
├── .github/workflows/        # CI: test, build, release
├── app/src/
│   ├── main/
│   │   ├── java/com/streamtv/browser/
│   │   │   ├── browser/      # WebView, blocking, cursor, URL rules
│   │   │   ├── data/         # Local storage
│   │   │   ├── extensions/   # Userscripts and page tweaks
│   │   │   ├── player/       # Native video player
│   │   │   ├── remote/       # Phone Remote server
│   │   │   ├── tv/           # TV home screen channel
│   │   │   ├── tvmode/       # TV reading mode
│   │   │   ├── ui/           # Home, designs, dialogs
│   │   │   └── update/       # In-app updater
│   │   ├── assets/           # Remote, welcome and reader pages
│   │   └── res/              # Android resources
│   └── test/                 # Unit tests
└── native/adblock-jni/       # Rust JNI bridge
```
