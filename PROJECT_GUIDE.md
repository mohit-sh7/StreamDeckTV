# StreamDeckTV — Project Guide

**StreamDeckTV** is an Android TV / Google TV web browser built in **Kotlin** (`minSdk 24`, `targetSdk 35`, current version `v1.7.1`, `versionCode 22`) designed for 10-foot TV screens where all navigation happens through a TV remote (D-pad, OK, Back, Menu) or a companion Phone-to-TV remote.

---

## Table of Contents

1. [Overview & Key Capabilities](#1-overview--key-capabilities)
2. [Architecture & Package Structure](#2-architecture--package-structure)
3. [Core Subsystems](#3-core-subsystems)
4. [Themes, Wallpapers & UI Experience](#4-themes-wallpapers--ui-experience)
5. [TV Shields (Ad & Tracker Blocking)](#5-tv-shields-ad--tracker-blocking)
6. [TV Mode & Page Reader](#6-tv-mode--page-reader)
7. [Phone-to-TV Remote Control](#7-phone-to-tv-remote-control)
8. [In-App Updater](#8-in-app-updater)
9. [Build, Test & CI/CD Pipeline](#9-build-test--cicd-pipeline)
10. [Tech Stack & Dependencies](#10-tech-stack--dependencies)
11. [Current Version & Repo Health Notes](#11-current-version--repo-health-notes)

---

## 1. Overview & Key Capabilities

| Area | What StreamDeckTV Does |
| :--- | :--- |
| **10-Foot TV Navigation** | Supports three per-site input modes: `NATIVE_DPAD` (YouTube TV, Plex), `SPATIAL_DPAD` (Hotstar, Twitch, general desktop sites), and `CURSOR` (virtual mouse fallback). |
| **Desktop-First Rendering** | Identifies as a desktop browser (`Linux x86_64` UA + client hints + `1280px` viewport) by default for non-TV sites so websites serve desktop layouts instead of mobile ones. |
| **13 Switchable Designs** | Full layout/color/typography/border themes (`Soft dark`, `Dot style`, `Glass`, `Material`, `Live tiles`, `Cinema rows`, `Console`, `One-hand soft`, `Brutalist`, `Terminal`, `Swiss`, `Synthwave`, `Paper`) plus 6 wallpaper options including Bing Daily. |
| **Brave-Style TV Shields** | Integrates `brave/adblock-rust` (`v0.13.9`) via JNI with a pure-Kotlin fallback (`AdBlockRules`) supporting EasyList rules, `$important`, `$redirect`, `$removeparam`, cosmetic filtering, and per-site toggles. |
| **Native TV Mode & Reader** | Converts supported pages into native Android TV views (`Grid`, `Article`, `Video`, `Other`) with site recipes (starting with Hotstar). |
| **Native Media3 Player** | Sniffs HLS/DASH streams and hands playback to `NativePlayerActivity` (Media3 ExoPlayer) with cookie/Referer/User-Agent forwarding. |
| **Phone-to-TV Remote** | Runs a token-authenticated LAN HTTP server with a QR pairing dialog so a phone on the same Wi-Fi can act as a keyboard, D-pad, and browser controller. |
| **Voice Search** | Native Kotlin `VoiceSearchPanel` using `SpringAnimation` and Android `SpeechRecognizer` with live waveform bars and reduced-motion support. |
| **Home Screen Integration** | Publishes bookmarks and installed web apps to an Android TV Preview Channel (`TvChannelHelper`) and exposes `LEANBACK_LAUNCHER` activity aliases for YouTube TV, Hotstar, Plex, and Twitch. |
| **Auto-Update Flow** | Checks GitHub Releases on cold start and renders a 3-screen TV-native update flow (Update available → Live download progress → Restart complete on next launch). |

---

## 2. Architecture & Package Structure

The repository is a single-module Gradle Android project (`:app`) plus a native Rust JNI crate (`native/adblock-jni/`).

```text
StreamTv/
├── .github/workflows/
│   └── android.yml              # CI: Rust JNI (4 ABIs), unit tests, signed APK & GitHub Release
├── native/adblock-jni/
│   ├── Cargo.toml               # brave/adblock-rust v0.13.9 JNI wrapper (MPL-2.0)
│   └── src/                     # Rust JNI bindings -> libstreamdeck_adblock.so
├── app/
│   ├── build.gradle.kts         # SDK 24..35, JDK 17, ViewBinding, Media3, ZXing, Robolectric
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/
│       │   │   ├── page_reader.js       # Untrusted JSON extractor for TV Mode
│       │   │   ├── recipes/hotstar.json # Site recipe for Hotstar rows/cards
│       │   │   ├── remote.html          # Companion phone remote web UI
│       │   │   └── welcome.html         # First-run introductory tour
│       │   └── java/com/streamtv/browser/
│       │       ├── MainActivity.kt      # Single-task TV host activity & key routing
│       │       ├── browser/             # WebView, ad blocking, profiles, cursor, fullscreen
│       │       ├── data/                # BrowserStorage (bookmarks, tabs, history, apps)
│       │       ├── extensions/          # Userscript / CSS extension manager
│       │       ├── model/               # Data classes (Bookmark, Tab, History, InstalledApp)
│       │       ├── player/              # StreamSniffer, PlayerHeaderPolicy, NativePlayerActivity
│       │       ├── remote/              # PhoneRemoteServer, RemoteKeyMapper, RemoteTheme
│       │       ├── tv/                  # TvChannelHelper (Android TV preview channel)
│       │       ├── tvmode/              # PageReaderModels & TvModeController
│       │       ├── ui/                  # ThemeManager, HomeRenderer, FocusRingView, Dialogs, Splash
│       │       └── update/              # AppUpdater (GitHub Releases 3-screen flow)
│       └── test/                        # JUnit + Robolectric tests (e.g. BrowserCoreTests)
├── gradlew / gradlew.bat
└── settings.gradle.kts
```

---

## 3. Core Subsystems

### Entry Point & Lifecycle — `MainActivity.kt`
- Declared with `launchMode="singleTask"` and handles both `LEANBACK_LAUNCHER` and standard `LAUNCHER` intents, plus `http`/`https` `VIEW` intents.
- Handles `LEANBACK_LAUNCHER` activity aliases (`.YouTubeTvAlias`, `.HotstarAlias`, `.PlexAlias`, `.TwitchAlias`) via `streamdeck.target_url` metadata so each streaming site can launch directly.
- On cold start (`savedInstanceState == null`):
  - Shows `welcome.html` if onboarding has not been completed.
  - Otherwise shows `AppOpeningSplash` (native Kotlin animated splash overlay matching `Splash.dc.html`; **separate** from `welcome.html`).
  - Triggers `AppUpdater.checkForUpdate(...)` off the main thread.
- Centralizes remote key routing in strict Back priority order:
  1. Close browser's own overlay/dialog.
  2. Close site pop-up (even over full-screen video).
  3. Exit full-screen video without losing playback position.
  4. Navigate back in page history (skipping redirect loops) or prompt to exit.

### WebView & Site Profiles — `browser/`
- **`TvWebViewFactory.kt`**: Creates configured WebViews with consistent desktop user-agent/client-hints injection (`DESKTOP_MODE_JS`), safe cookie settings, and `onRenderProcessGone` handling.
- **`SiteProfileManager.kt`**: Resolves per-host profiles (`YouTube TV`, `Hotstar TV`, `Plex`, `Twitch`, desktop fallback). Injects:
  - Spatial D-pad navigation with center-based half-plane scoring, column X memory, tiny-button penalty, modal skeleton detection, sidebar rail hover expand/collapse, and a `position: fixed` `#sdtv-focus-ring` overlay synced to `--sdtv-accent`.
  - No spatial scripts or observers are injected on `NATIVE_DPAD` sites.
- **`DoublePressFullscreenHelper.kt`**: Coordinates double-press `OK` (within `400 ms`) for fullscreen video toggle, recursive same-origin `<iframe>` video lookup, and ignores key repeats / muted autoplay previews.
- **`TvCursorLayout.kt`**: Virtual cursor fallback for sites that require pointer control.
- **`BrowserUrlPolicy.kt` & `UrlHelper.kt`**: Handles URL vs search classification, LAN `http://` allowance (e.g. local Plex servers), and upgrading public `http://` main-frame navigations to `https://`.
- **`BackHistoryHelper.kt`**: Prevents getting stuck in redirect loops when pressing Back.

### Media Playback — `player/`
- **`StreamSniffer.kt`**: Detects playable HLS/DASH stream URLs from WebView traffic.
- **`PlayerHeaderPolicy.kt`**: Passes `Cookie`, `Referer`, and `User-Agent` headers to ExoPlayer without leaking cookies to unrelated domains.
- **`NativePlayerActivity.kt`**: Dedicated Media3 ExoPlayer screen with D-pad accessible playback controls.

---

## 4. Themes, Wallpapers & UI Experience

Managed by `ThemeManager.kt` and rendered by `HomeRenderer.kt`, `ThemeDrawables.kt`, `ToolbarStyle.kt`, and `FocusRingView.kt`.

- **13 Designs**:
  - *Sidebar layout*: `Soft dark` (`#2FD57A`), `One-hand soft` (`#3E91FF`), `Terminal` (`#33FF66`), `Swiss` (`#C4170C`).
  - *Special layouts*: `Dot style` (hero HH/MM clock card, `#FF3B30`), `Glass` (aurora radial mesh, `#8B6CFF`), `Brutalist` (high-contrast yellow `#FFE500` / black).
  - *Grid/Default layouts*: `Material`, `Live tiles`, `Cinema rows`, `Console`, `Synthwave`, `Paper`.
- **6 Wallpapers**: `Design default`, `Bing Daily Wallpaper` (cached per day), `Aurora Night`, `Crimson Sunset`, `Nothing Monochrome`, `Emerald Mist`.
- **Live Site Icons**: `SiteIconParser.kt` & `SiteLogoHelper.kt` dynamically fetch site icons (web manifest → apple-touch-icon → `<link rel="icon">` including SVG via `androidsvg` → `og:image` → `/favicon.ico`) and cache results.
- **App Opening Splash**: `AppOpeningSplash.kt` draws the `#000000` radial-glow backdrop, `144dp` squircle gradient logo with 3 sequential `PathMeasure` wind strokes, and a `48dp` spinner ring, respecting reduced-motion preferences.
- **Voice Search**: `VoiceSearchPanel.kt` slides down with `SpringAnimation`, streams partial speech results, and animates 9 waveform bars from `onRmsChanged`.

---

## 5. TV Shields (Ad & Tracker Blocking)

- **`AdBlocker.kt`**: Coordinates network request interception (`shouldInterceptRequest` & `ServiceWorkerClient`), cosmetic hiding, tracking-parameter stripping, pop-up blocking, and per-page blocked request logs.
- **`AdBlockNativeBridge.kt`**: JNI bridge to `libstreamdeck_adblock.so` (`brave/adblock-rust v0.13.9`, `MPL-2.0`, 16 KB page-aligned in CI).
- **`AdBlockRules.kt`**: Pure-Kotlin fallback parser/matcher preserving Brave rule precedence (`$important` → `$redirect` → block → `@@` exception).
- **`ShieldsListsManager.kt`**: Manages bundled & HTTPS-updated filter lists with validation and rollback on failure.
- **`TvShieldsDialog.kt`**: D-pad friendly 2-column control dialog (`Shields` | `Lists` | `Privacy` | `More options`).
- **Hotstar Safety Option**: Hotstar ad blocking is **OFF by default** with an explicit warning modal (`Cancel` focused by default). When off, nothing is blocked, hidden, or injected on `*.hotstar.com`.

---

## 6. TV Mode & Page Reader

- **`app/src/main/assets/page_reader.js`**: Extracts structured JSON (rows, cards, titles, images, episodes, links, metadata) and sends it to Kotlin as untrusted data.
- **`app/src/main/assets/recipes/hotstar.json`**: Site-specific selector recipe with automatic fallback to generic extraction.
- **`PageReaderModels.kt` & `TvModeController.kt`**: Classifies pages into:
  - `Grid`: Hero banner + horizontal `RecyclerView` rows + episode tiles.
  - `Article`: Centered readable column (`840dp` max width) with `80%–160%` text scaling.
  - `Video`: Enlarged player controls (`-10s`, Play/Pause, `+10s`).
  - `Other`: Elevated text size, clear focus ring, clutter reduction.
- Includes a floating bottom pill with `A−`, `%`, `A+`, `PgUp`, `PgDn`, comfort filters (`Normal`, `Night Dim`, `Warm Night`, `High Contrast`), `Menu`, and `Original`.

---

## 7. Phone-to-TV Remote Control

- **`PhoneRemoteServer.kt`**: Embedded HTTP server on port `8787` (falls back to an ephemeral port if busy).
  - Generates a per-session random authentication token embedded in the QR URL.
  - Enforces socket timeouts, request size caps, and executes commands in order via a single-threaded FIFO queue.
- **`RemoteKeyMapper.kt`**: Maps phone remote actions to TV key/browser actions.
- **`RemoteTheme.kt` & `assets/remote.html`**: Mirrors the active TV theme dynamically on the phone and defaults to the D-pad ring layout.

---

## 8. In-App Updater

- **`AppUpdater.kt`**: Checks `https://api.github.com/repos/mohit-sh7/StreamDeckTV/releases/latest` off the main thread on cold start after onboarding.
- Compares `tag_name` numerically with `versionName` and requires an `app-release.apk` asset.
- Uses a 3-screen native TV UI:
  1. **Update available** — displays real version, APK size, and release notes (`Later` focused by default).
  2. **Updating StreamDeckTV** — downloads to `cacheDir/updates` with live percentage/progress bar and `Retry`/`Later` error handling.
  3. **Update complete** — shown on the next launch after Android completes the self-update installation.
- Uses a non-exported `FileProvider` and handles `REQUEST_INSTALL_PACKAGES` permission settings on Android 8+.

---

## 9. Build, Test & CI/CD Pipeline

### Local Build (Windows PowerShell, JDK 17)
```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat testDebugUnitTest --tests com.streamtv.browser.BrowserCoreTests assembleDebug
```

- Output debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Note: `native/adblock-jni/` compiles in CI via `cargo-ndk`. Locally without Rust installed, the app runs seamlessly using the pure-Kotlin `AdBlockRules` fallback.

### GitHub Actions (`.github/workflows/android.yml`)
Triggered on pushes to `main`, `v*` tags, pull requests to `main`, and manual `workflow_dispatch`:
1. Sets up JDK 17, Gradle 8.9, and Rust (`aarch64`, `armv7`, `i686`, `x86_64` Android targets).
2. Builds `libstreamdeck_adblock.so` with 16 KB page alignment (`-Wl,-z,max-page-size=16384`).
3. Runs `./gradlew testDebugUnitTest --no-daemon`.
4. Builds a signed release APK when `RELEASE_KEYSTORE_*` secrets are configured (falls back to debug APK otherwise).
5. Uploads APK artifacts and publishes a GitHub Release automatically on `v*` tags.

---

## 10. Tech Stack & Dependencies

- **Language**: Kotlin (JVM 17), Rust (JNI ad blocker), JS/HTML/CSS (assets)
- **Android**: `compileSdk 35`, `targetSdk 35`, `minSdk 24`, ViewBinding
- **UI & TV**: `androidx.core:core-ktx`, `appcompat`, `leanback`, `tvprovider`, `recyclerview`, `material`, `dynamicanimation`, `webkit`
- **Media**: Media3 ExoPlayer (`exoplayer`, `exoplayer-hls`, `exoplayer-dash`, `ui`) `1.5.1`
- **Utilities**: `com.caverock:androidsvg-aar:1.4` (SVG favicons), `com.google.zxing:core:3.5.3` (QR codes)
- **Testing**: JUnit `4.13.2`, Robolectric `4.14.1`, `androidx.test:core:1.6.1`

---

## 11. Current Version & Repo Health Notes

- **Latest Version**: `v1.7.1` (`versionCode = 22`, commit `8558bf6`).
- **RepoHealth Audit (`v0.5.3`)**: Ran locally and removed immediately (never committed). Score: **41 / 100 (Grade D)**.
  - *Strengths*: Active development (`12/15` — 104 commits in 6 months, 22 release tags, commit today), clean TODO/tech debt (`7/7` — 0 TODO/FIXME markers), CI configuration (`10/15`).
  - *Why the score is lowered (actionable + tool limitations)*:
    - `README.md` currently only contains `hi`.
    - No `LICENSE`, `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`, or `CHANGELOG.md`.
    - CI runs unit tests and APK build, but has no lint or coverage step.
    - `RepoHealth` did not recognize Kotlin/Gradle test files or `build.gradle.kts` as a lockfile/manifest, and flagged a generic secret assignment + `.gitignore` secret patterns.
