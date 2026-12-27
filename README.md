# StreamDeckTV

A TV browser with D-pad navigation, virtual cursor, ad blocking, and custom userscripts for Android TV and Google TV.

---

## What It Is (and Isn't)

- **It is** an Android `WebView` + `Media3/ExoPlayer` browser tailored for 10-foot TV screens and remote controls.
- **It is not** an Android app launcher — the home screen tiles are website bookmarks, not installed Android TV apps.
- **Extensions** are 4 built-in JS/CSS userscripts plus a local paste box for adding your own scripts (`==UserScript==` / CSS), not an online extension store.
- **Protected DRM video** (e.g., Hotstar, SonyLIV): `WebChromeClient.onPermissionRequest` grants `RESOURCE_PROTECTED_MEDIA_ID`, though Widevine playback has not been tested on a physical TV yet.

---

## Features

- **3-Mode TV Navigation (`SiteProfileManager` + `TvCursorLayout`)**:
  - **TV D-Pad Mode (`NATIVE_DPAD`)**: Auto-enabled for `youtube.com/tv` (with Smart TV User-Agent) and `app.plex.tv` so D-pad arrows, OK, and Back go straight to the site's native TV UI.
  - **Spatial D-Pad Mode (`SPATIAL_DPAD`)**: Auto-enabled for `hotstar.com`, `jiocinema.com`, `sonyliv.com`, `zee5.com`, and `twitch.tv`. Injects card-to-card D-pad focus navigation with a focus ring and auto-scroll.
  - **Virtual Cursor Mode (`CURSOR`)**: Accelerated D-pad pointer with edge auto-scrolling and click dispatch for general desktop websites.
  - Site modes and User-Agent update automatically when clicking links between sites.
- **Native HLS/DASH Handoff (`StreamSniffer` + `NativePlayerActivity`)**: Detects `.m3u8`, `.mpd`, and `.mp4`/`.mkv`/`.webm` streams and offers a **`▶ HD`** button to open them in `Media3 / ExoPlayer`.
- **Token-Authenticated Phone Remote (`PhoneRemoteServer`)**: Built-in LAN HTTP server + QR code pairing with a random per-session token required on every request.
- **Ad & Popup Blocker (`AdBlocker` + `AdBlockRules`)**: Host blocking, EasyList rule import (`||domain^`, `##css-selector`), cosmetic element hiding, and unsolicited popup blocking.
- **Custom Userscripts (`ExtensionManager`)**: Built-in **TV Focus Highlighter**, **Cookie Banner Hider** (CSS-only, never clicks Accept), **Dark Mode Everywhere**, and **YouTube TV Enhancer**, plus isolated per-script injection for custom JS/CSS.
- **Voice Search & Downloads**: `RecognizerIntent` microphone input and `DownloadManager` integration.

---

## Install on Android TV / Google TV

1. Download the latest APK from [**GitHub Releases**](https://github.com/mohit-sh7/StreamDeckTV/releases).
2. **Sideload via ADB**:
   ```bash
   adb connect <TV_IP_ADDRESS>
   adb install -r app-release.apk
   ```
   *(If upgrading from a debug build to a release-signed build, uninstall the old debug build first.)*

---

## Build & Test

```bash
git clone https://github.com/mohit-sh7/StreamDeckTV.git
cd StreamDeckTV
./gradlew testDebugUnitTest assembleDebug
```
*(On Windows: `gradlew.bat testDebugUnitTest assembleDebug`)*

### Release Signing in CI

To sign all GitHub Releases with one fixed key (so updates install cleanly over previous versions), generate a keystore and add these 4 repository secrets in **Settings → Secrets and variables → Actions**:
- `RELEASE_KEYSTORE_BASE64`: base64-encoded `.jks` file (`base64 -w0 release.jks`)
- `RELEASE_KEYSTORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

---

## Screenshots

> Real Android TV screenshots have not been captured yet. Run on an Android TV device or emulator and capture with `adb exec-out screencap -p > docs/home.png`.

---

## License

MIT License — see [LICENSE](LICENSE).
