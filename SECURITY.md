# Security Policy

## Supported Versions

Only the latest release tag on `main` (currently `v1.7.1`) receives security fixes and updates.

## Reporting a Vulnerability

If you discover a security issue in StreamDeckTV (for example, in `PhoneRemoteServer`, WebView navigation policies, extension injection, or `AppUpdater`):

1. **Do not** open a public issue with exploit details.
2. Report it privately via GitHub Security Advisories or by contacting the repository owner (`@mohit-sh7`) directly.
3. Include steps to reproduce, affected version (`versionName` / `versionCode`), and potential impact.

## Security Design Notes

- **Phone Remote (`PhoneRemoteServer.kt`)**: Requires a per-session random token embedded in the QR pairing URL, enforces socket timeouts and request size limits, and processes commands through a single-threaded FIFO queue.
- **Network Policy (`BrowserUrlPolicy.kt`)**: Allows cleartext `http://` only for private LAN addresses (e.g., local Plex servers); upgrades public `http://` main-frame navigations to `https://`.
- **Untrusted Page Data (`PageReaderModels.kt`)**: JSON extracted by `page_reader.js` is parsed and validated as untrusted input before rendering native TV views.
- **Release Signing**: Signing keystores and passwords are stored exclusively in GitHub Actions Secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) and are never committed to the repository.
- **No Hardcoded Secrets**: Secret assignments referenced in `.github/workflows/android.yml` use `${{ secrets.* }}` syntax injected at CI runtime.
