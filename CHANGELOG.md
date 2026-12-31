# Changelog

All notable changes to **StreamDeckTV** are documented in this file.

## [1.7.3] - 2026-12-31
### Added
- `"Exit full screen?"` confirmation dialog on Back when in native or CSS/DOM fullscreen (`Stay` focused by default; exiting fullscreen never navigates the page back).
- Smooth spring-like entrance animations (`alpha` + `scale` + lift, reduced-motion aware) on all 3 `AppUpdater` screens, QR Phone Remote dialog, Extensions dialog, and fullscreen exit dialog.
- Full **TV Shields** controls in the mobile Phone Remote (per-site toggle, Standard/Aggressive mode, Bypass once, Reset count, Open on TV) and instant `pointerdown` dispatch with non-overlapping D-pad ring hitboxes.

### Fixed
- Skipped `"Watch in full screen?"` prompt on YouTube, `NATIVE_DPAD` TV apps, and already-fullscreen videos.
- Made unpierceable cross-origin video `<iframe>`s (e.g. `reanime.cz` → `flixcloud.cc`) focusable in `SPATIAL_DPAD`.
- Redesigned Extensions dialog with active count subtitle, JS/CSS/★ badges, version/Custom pills, monospace match patterns, focus scaling, and crisp `ON`/`OFF` pills.

## [1.7.2] - 2026-12-30
### Added
- Stricter `PROMPTABLE_VIDEO_JS` fullscreen prompt detector with 3-hit stability (`candidateKey` / `candidateHits`), keeping the existing detector for `FLAG_KEEP_SCREEN_ON`.
- Per-site `NO_POPUP_HOSTS` list (`reanime.cz`) blocking popups in `onCreateWindow` when TV Shields is enabled.

### Fixed
- Fixed Hotstar detail modal detection (`[data-testid="modalContent"]`), `aria-hidden="true"` portal filtering, and `[data-testid="closeButton"]` Back-button closing.
- Updated README license badge to `All Rights Reserved`, cleaned up `LICENSE` and `CONTRIBUTING.md`, removed `continue-on-error` from CI Rust JNI & lint steps, and suppressed `MissingSuperCall` on `onBackPressed()`.

## [1.7.1] - 2026-12-29
### Added
- Native Kotlin `AppOpeningSplash` animation on cold start and restart after onboarding (`Splash.dc.html` design), keeping `welcome.html` unchanged.
- Support for reduced-motion preferences in the opening splash.

### Fixed
- Fixed `RadialGradient` parameter type mismatch (`b.top.toFloat()`) in `AppOpeningSplash.kt`.

## [1.7.0] - 2026-12-29
### Added
- Consistent desktop mode (`Linux x86_64` UA, client hints, `matchMedia`, `1280px` viewport) via `TvWebViewFactory.DESKTOP_MODE_JS`.
- `"Watch in full screen?"` prompt shown once per playing video (ignoring muted previews/ads).
- D-pad fullscreen video controls (`LEFT`/`RIGHT` seek, `UP`/`DOWN` volume, `OK` play/pause).
- Native 3-screen `AppUpdater` flow (`Update available`, live download progress, and `Update complete` on next launch).

### Fixed
- Removed translucent grey panels under custom dialogs/overlays by setting transparent window backgrounds.
- Enforced strict single-press Back order: overlay → site pop-up → exit fullscreen → previous page.

## [1.6.10] - 2026-12-29
### Fixed
- Removed inconsistent JS platform spoofing (`Win32` / `userAgentData` mismatch).
- Fixed `TvShieldsDialog` light-theme rail color and `showExtensionsDialog()` initial focus preservation.
- Fixed duplicate `R` key handler, added `flushBlockedCount()` and handler cleanup in `onPause`/`onDestroy`.
- Switched `VoiceSearchPanel` waveform animation to GPU-accelerated `scaleY` and suppressed `RestrictedApi` lint warnings in `TvChannelHelper.kt`.

## [1.6.9] - 2026-12-29
### Added
- Single focus manager improvements: safe modal CTAs (excluding Buy/Subscribe/Delete), rail exit on `RIGHT`, `cachedFocusables` cache, and no spatial scripts on `NATIVE_DPAD` sites.
- Keep screen on (`FLAG_KEEP_SCREEN_ON`) only during active video playback.

### Fixed
- Gated `nudgeFromRemote()` behind `InputMode.CURSOR` so Phone Remote uses D-pad mode properly.

## [1.6.8] - 2026-12-29
### Added
- Native Kotlin `VoiceSearchPanel` with `SpringAnimation`, `SpeechRecognizer`, live partial results, and 9-bar waveform.

## [1.6.7] - 2026-12-29
### Fixed
- Fixed Hotstar detail modal focus trap, skeleton retry loop, sidebar rail expand/collapse, carousel centering, and 350ms debounced hover portals.

## [1.6.5] - 2026-12-29
### Fixed
- Fixed `SPATIAL_DPAD` center-based half-plane scoring, tiny-button penalty, `position: fixed` `#sdtv-focus-ring` overlay, live `--sdtv-accent` sync, recursive iframe fullscreen lookup, and double-press `OK` fullscreen handling across `CURSOR` and `SPATIAL_DPAD`.

## [1.6.0] - 2026-12-29
### Added
- Brave-style **TV Shields** (`brave/adblock-rust` v0.13.9 JNI + pure-Kotlin fallback, filter list updater, 4-tab D-pad control dialog, Hotstar default-OFF warning modal).
- Native **TV Mode & Page Reader** (`page_reader.js`, `recipes/hotstar.json`, Grid/Article/Video/Other views).
- Redesigned UI themes, wallpapers, Phone Remote, Extensions, and in-app updater.
