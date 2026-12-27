# StreamDeckTV

An open-source **Android TV / Google TV** web browser and quick-launch hub built in Kotlin with `WebView` and `Media3 / ExoPlayer`, designed for smooth 10-foot remote control navigation, per-site TV optimizations (YouTube TV, Hotstar, Plex, Twitch), EasyList ad/popup blocking, QR-code phone remote control, and a Userscript/Web Extension engine.

---

## Install on Android TV / Google TV

1. Download the latest `app-debug.apk` from [**GitHub Releases**](https://github.com/mohit-sh7/StreamDeckTV/releases).
2. **Option A — Sideload via ADB** (from your PC):
   ```bash
   adb connect <TV_IP_ADDRESS>
   adb install -r app-debug.apk
   ```
3. **Option B — On-TV via Downloader / File Manager**:
   - Enable **Install unknown apps** for your file manager or Downloader app in Android TV Settings → Security & Restrictions.
   - Open the downloaded `app-debug.apk` and select **Install**.
4. Launch **StreamDeckTV** from your Android TV / Google TV Apps row.

---

## Screenshots

> **Note:** Real Android TV / Google TV screenshots have not been captured yet in this repository. Once you run the app on an Android TV emulator or physical TV (`adb exec-out screencap -p > docs/home.png`), place them under `docs/` and link them here:
> - `docs/home.png` — 10-Foot Quick-Launch Home & Bookmarks
> - `docs/youtube-tv.png` — Native D-Pad Mode on YouTube TV
> - `docs/phone-remote.png` — QR Code Phone Keyboard & Remote

---

## Features

- **Android TV & Google TV Native**: Configured with `LEANBACK_LAUNCHER`, TV banner, `android.software.leanback` (`required="false"`), and `android.hardware.touchscreen` (`required="false"`).
- **3-Mode TV Navigation (`SiteProfileManager` + `TvCursorLayout`)**:
  - **TV D-Pad Mode (`NATIVE_DPAD`)**: Auto-enabled for `youtube.com/tv` (with Smart TV User-Agent) and `app.plex.tv` so D-pad arrows, OK, and Back work just like the native TV apps.
  - **Spatial D-Pad Mode (`SPATIAL_DPAD`)**: Auto-enabled for `hotstar.com`, `jiocinema.com`, `sonyliv.com`, `zee5.com`, and `twitch.tv`. Injects a spatial card-to-card focus engine with glowing cyan focus rings, smooth auto-scrolling, and hides mobile app-download banners.
  - **Virtual Cursor Mode (`CURSOR`)**: Smooth, accelerated D-pad pointer with edge auto-scrolling and touch-event click dispatch for general desktop websites.
- **Native HLS/DASH Video Handoff (`StreamSniffer` + `NativePlayerActivity`)**: Detects `.m3u8`, `.mpd`, and direct `.mp4`/`.mkv`/`.webm` streams and lets you launch them in a hardware-accelerated `Media3 / ExoPlayer` player (`▶ HD`) to avoid WebView A/V sync drift.
- **Phone-to-TV QR Code Remote (`PhoneRemoteServer`)**: Built-in LAN HTTP server + QR code pairing so you can type URLs/searches and send D-pad/Play/Back/Menu commands from your phone.
- **EasyList & Cosmetic Ad/Popup Blocker (`AdBlocker`)**: Blocks ad/tracker domains, supports importing EasyList rules (`||domain^`, `##css-selector`), hides ad containers cosmetically, and blocks unsolicited popups.
- **Userscript & Extension Engine (`ExtensionManager`)**: Supports `@match` URL globbing, CSS/JS injection, and `==UserScript==` metadata headers, with built-in **TV Focus Highlighter**, **Cookie Banner Auto-Dismiss**, **Dark Mode Everywhere**, and **YouTube TV Enhancer**.
- **Voice Search, Downloads & Keep-Screen-Awake**: `RecognizerIntent` microphone search, `DownloadManager` integration, and `FLAG_KEEP_SCREEN_ON` during fullscreen video.

---

## Remote Controls

| Button | Action |
| :--- | :--- |
| **D-Pad** | Moves virtual cursor (`Cursor`), jumps card-to-card (`Spatial`), or controls native TV UI (`TV D-Pad`) |
| **Center / OK** | Clicks under cursor / activates focused element |
| **Menu** | Toggles the top browser toolbar |
| **Back** | Exits fullscreen video → WebView back → Home screen → Exit app |
| **Play/Pause / FF / RW** | Controls active HTML5 `<video>` or ExoPlayer playback and ±10s seeking |

---

## Build from Source

```bash
git clone https://github.com/mohit-sh7/StreamDeckTV.git
cd StreamDeckTV
./gradlew assembleDebug
```
*(On Windows: `gradlew.bat assembleDebug`)*

The compiled APK will be at `app/build/outputs/apk/debug/app-debug.apk`.

---

## Top 10 Open-Source Android TV Browser GitHub Repos: Analysis

| # | Repository | Engine | Standout Strengths |
| :--- | :--- | :--- | :--- |
| 1 | **`truefedex/tv-bro`** | WebView / GeckoView | Mature TV UX, EasyList ad-blocking, voice search, download manager, multi-tab & UA switching |
| 2 | **`m-salehi-v/mrowser`** | WebView + Media3 | Network sniffer detects HLS/DASH streams and hands off to **ExoPlayer** + frame-rate matching |
| 3 | **`halgurdh/tv-akhi`** | GeckoView | Native **uBlock Origin** support via GeckoView + background media filters |
| 4 | **`polite0803/AxTVBrowser`** | WebView / GeckoView | Dual-engine build variants, phone-to-TV tab sync, custom TV ad rules, HLS/DASH player |
| 5 | **`threethan/LightningBrowser`** | GeckoView | Full Firefox WebExtension support on large-screen TVs and standalone VR headsets |
| 6 | **`AIXBrowser/AIX-TV-Browser`** | WebView | QR-code phone pairing (phone keyboard + trackpad), SMB/NAS local media, lightweight IPTV |
| 7 | **`sonalder-darlene/sofa-tv-browser`** | WebView | Ultra-lightweight (~2 MB), zero-telemetry privacy-first couch browser |
| 8 | **`wishissue/WishyBrowser`** | WebView | Minimalist, privacy-focused Android TV & Fire TV browsing |
| 9 | **`hathibelagal-dev/TVBrowser`** | WebView | Clean reference for D-pad key shortcuts and focus-engine mapping |
| 10 | **`arrowz-browser`** | WebView | Spatial D-pad navigation with custom focus rings + fallback pointer + media session controls |

---

## License

This project is licensed under the **MIT License** — see [LICENSE](LICENSE) for details.
