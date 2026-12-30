# Contributing to StreamDeckTV

Thank you for your interest in contributing to **StreamDeckTV**.

## Development Setup

- **JDK**: JDK 17 (`JAVA_HOME` pointing to JDK 17; Gradle 8.9 / AGP 8.7.3)
- **Android SDK**: `compileSdk 35`, `targetSdk 35`, `minSdk 24`
- **Rust (optional)**: Only required if modifying `native/adblock-jni/` (`brave/adblock-rust` JNI bindings). Without Rust installed locally, the app automatically falls back to the pure-Kotlin `AdBlockRules` engine.

## Local Build & Tests

On Windows (PowerShell):

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat testDebugUnitTest --tests com.streamtv.browser.BrowserCoreTests assembleDebug
```

On macOS / Linux:

```bash
./gradlew testDebugUnitTest --tests com.streamtv.browser.BrowserCoreTests assembleDebug
```

## Guidelines

1. **Small, focused commits** — keep one logical change per commit on a feature branch.
2. **TV-first UX** — every screen, overlay, and dialog must be fully operable with a TV remote (`D-pad`, `OK`, `Back`, `Menu`). No hover-only or touch-only controls.
3. **Verify before pushing** — run unit tests and `assembleDebug` locally so CI stays green.
4. **Never commit secrets or build outputs** — do not commit `.jks` keystores, `.env` files, `.kotlin/`, or `*.apk` artifacts.
5. **Respect `welcome.html`** — the first-run introductory tour (`app/src/main/assets/welcome.html`) is separate from the cold-start `AppOpeningSplash` animation.
