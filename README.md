# StreamTV Browser

An open-source **Android TV / Google TV** web browser built in Kotlin with `WebView`, designed for smooth 10-foot remote control navigation, per-site TV optimizations (YouTube TV, Hotstar, Plex, Twitch), built-in ad/popup blocking, and a Userscript/Web Extension engine.

---

## Current Features

- **Android TV & Google TV Native**: Configured with `LEANBACK_LAUNCHER`, TV banner, `android.software.leanback` (`required="false"`), and `android.hardware.touchscreen` (`required="false"`).
- **3-Mode TV Navigation (`SiteProfileManager` + `TvCursorLayout`)**:
  - **TV D-Pad Mode (`NATIVE_DPAD`)**: Auto-enabled for `youtube.com/tv` (with Smart TV User-Agent) and `app.plex.tv` so D-pad arrows, OK, and Back work just like the native TV apps.
  - **Spatial D-Pad Mode (`SPATIAL_DPAD`)**: Auto-enabled for `hotstar.com`, `jiocinema.com`, `sonyliv.com`, `zee5.com`, and `twitch.tv`. Injects a spatial card-to-card focus engine with glowing cyan focus rings, smooth auto-scrolling, and hides mobile app-download banners.
  - **Virtual Cursor Mode (`CURSOR`)**: Smooth, accelerated D-pad pointer with edge auto-scrolling and touch-event click dispatch for general desktop websites.
- **Hardware Media Remote Keys**: Supports `Play/Pause`, `Fast Forward (+10s)`, and `Rewind (-10s)` on HTML5 `<video>` elements, plus fullscreen video (`onShowCustomView` / `onHideCustomView`).
- **Built-in Ad & Popup Blocker (`AdBlocker`)**: Intercepts ad/tracker domains via `shouldInterceptRequest`, blocks unsolicited popups, tracks blocked request counts, and supports custom blocked domains.
- **Userscript & Extension Engine (`ExtensionManager`)**:
  - Supports `@match` URL globbing, CSS/JS injection, and `==UserScript==` metadata headers.
  - Built-in extensions: **TV Focus Highlighter**, **Cookie Banner Auto-Dismiss**, **Dark Mode Everywhere**, and **YouTube TV Enhancer**.
  - In-app UI to toggle extensions or install custom JS/CSS userscripts.
- **Quick-Launch Bookmarks, Multi-Tab & History (`BrowserStorage`)**: Persistent 10-foot bookmark grid, tab switcher, and browsing history.

---

## Remote Controls

| Button | Action |
| :--- | :--- |
| **D-Pad** | Moves virtual cursor (`Cursor`), jumps card-to-card (`Spatial`), or controls native TV UI (`TV D-Pad`) |
| **Center / OK** | Clicks under cursor / activates focused element |
| **Menu** | Toggles the top browser toolbar |
| **Back** | Exits fullscreen video → WebView back → Home screen → Exit app |
| **Play/Pause / FF / RW** | Controls active HTML5 `<video>` playback and ±10s seeking |

---

## Top 10 Open-Source Android TV Browser GitHub Repos: Analysis & Takeaways

To benchmark StreamTV Browser against the best open-source TV browsers on GitHub, we analyzed 10 prominent projects:

| # | Repository | Engine | Standout Strengths |
| :--- | :--- | :--- | :--- |
| 1 | **`truefedex/tv-bro`** | WebView / GeckoView | Mature TV UX, EasyList ad-blocking, voice search, download manager, multi-tab & UA switching |
| 2 | **`m-salehi-v/mrowser`** | WebView + Media3 | Network sniffer detects HLS/DASH streams and hands off to **ExoPlayer** to eliminate WebView A/V sync drift + frame-rate matching |
| 3 | **`halgurdh/tv-akhi`** | GeckoView | Native **uBlock Origin** support via GeckoView + background media filters |
| 4 | **`polite0803/AxTVBrowser`** | WebView / GeckoView | Dual-engine build variants, phone-to-TV tab sync, custom TV ad rules, HLS/DASH player framework |
| 5 | **`threethan/LightningBrowser`** | GeckoView | Full Firefox WebExtension support on large-screen TVs and standalone VR headsets |
| 6 | **`AIXBrowser/AIX-TV-Browser`** | WebView | **QR-code phone pairing** (phone keyboard + trackpad), SMB/NAS local media, lightweight IPTV |
| 7 | **`sonalder-darlene/sofa-tv-browser`** | WebView | Ultra-lightweight (~2 MB), zero-telemetry privacy-first couch browser |
| 8 | **`wishissue/WishyBrowser`** | WebView | Minimalist, privacy-focused Android TV & Fire TV browsing |
| 9 | **`hathibelagal-dev/TVBrowser`** | WebView | Clean reference for D-pad key shortcuts and focus-engine mapping |
| 10 | **`arrowz-browser`** | WebView | Spatial D-pad navigation with custom focus rings + fallback pointer + media session transport controls |

### High-Impact Improvements We Can Implement Next

1. **Native HLS/DASH Video Handoff (`Media3 / ExoPlayer`)** *(inspired by `mrowser` & `AxTVBrowser`)*
   - Intercept `.m3u8` / `.mpd` / `.mp4` streams in `shouldInterceptRequest` and offer a 1-click **"Play in Native TV Player"** button using AndroidX `Media3` (`ExoPlayer`) to prevent WebView audio/video sync drift and support hardware frame-rate matching.
2. **Phone-to-TV QR Code Remote Keyboard & Trackpad** *(inspired by `AIX-TV-Browser` & `AxTVBrowser`)*
   - Spin up a tiny local HTTP/WebSocket server on the TV's LAN IP and display a QR code in the toolbar; scanning it opens a mobile web remote to type URLs/passwords or act as a touchpad.
3. **Android TV Voice Search (`RecognizerIntent`) & Download Manager** *(inspired by `tv-bro`)*
   - Add a microphone button next to the URL bar using Android's `RecognizerIntent.ACTION_RECOGNIZE_SPEECH` and a basic `DownloadManager` integration for downloading files/APKs.
4. **EasyList / Filter-List AdBlock Upgrade** *(inspired by `tv-bro` & `arrowz-browser`)*
   - Upgrade `AdBlocker` to parse standard EasyList host/URL rules and inject cosmetic CSS element-hiding rules per domain.
5. **Keep-Screen-Awake (`FLAG_KEEP_SCREEN_ON`) & MediaSession Integration** *(inspired by `arrowz-browser`)*
   - Automatically hold `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON` during fullscreen or active `<video>` playback so the TV screensaver doesn't interrupt movies.
6. **Optional GeckoView Build Flavor for Full `.xpi` Extensions** *(inspired by `tv-akhi`, `AxTVBrowser`, `LightningBrowser`)*
   - Add a `gecko` product flavor alongside the lightweight `webview` flavor for users who want native Firefox WebExtensions (e.g., uBlock Origin, SponsorBlock).

---

## Build & Run

1. Open `c:\Users\ASUS\Downloads\StreamTv` in **Android Studio**.
2. Let Gradle sync (compileSdk 35, minSdk 24, Kotlin 2.0.21).
3. Run on an **Android TV / Google TV** emulator or physical device via ADB.
