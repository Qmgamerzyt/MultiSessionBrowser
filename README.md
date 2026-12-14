# MultiSession Browser

**A private, multi-session Android browser built on Mozilla GeckoView.**
Every *session* is a fully isolated browsing identity — its own cookies, logins, storage and site
permissions — and every session holds any number of tabs that share that identity. Run your work,
personal and incognito lives side by side without signing out of anything.

[![Build APK](https://github.com/Qmgamerzyt/MultiSessionBrowser/actions/workflows/build-apk.yml/badge.svg)](https://github.com/Qmgamerzyt/MultiSessionBrowser/actions/workflows/build-apk.yml)
[![Latest release](https://img.shields.io/github/v/release/Qmgamerzyt/MultiSessionBrowser)](../../releases)
[![Discord](https://img.shields.io/badge/Discord-server-5865F2?logo=discord&logoColor=white)](https://discord.gg/RJX8XNt53h)

- **Engine:** Mozilla GeckoView 155 (the Firefox engine) — not the system WebView
- **Android:** 9+ (minSdk 28), arm64-v8a & armeabi-v7a APKs
- **Source:** open — build it yourself with GitHub Actions, no local toolchain required

---

## Features

**Sessions**
- Create, rename, colour, reorder and delete sessions; one session is always the *default*
- Incognito sessions (Gecko private mode, never persisted), duplicate-a-session (tabs only — never cookies), per-session reset
- Session drawer with live tab counts; cold start always opens the default session

**Tabs**
- Chrome-like tab grid with thumbnails, swipe-to-close (with undo), drag-to-reorder, pinning, archiving
- Tab groups: create, colour, collapse, drag tabs in/out; empty groups persist
- Recently closed tabs & groups, reopen-closed-tab, live-tab limit with hibernation for memory

**Privacy & isolation**
- Each session gets its own Gecko session context (`contextId`): cookies, localStorage, IndexedDB,
  service workers, cache and permissions are partitioned per session — engine-level, not a wrapper
- Per-site, per-session permission manager (camera, microphone, location, notifications, autoplay, DRM, desktop site)
- No credential autofill, no third-party telemetry; Safe Browsing and tracking protection follow Gecko

**Browsing**
- Full Firefox engine: modern JavaScript/WebAssembly, WebSockets, popups (`window.open` / `target=_blank`), file & camera upload,
  downloads with session cookies, HTTP auth, SSL warnings, fullscreen video, WebRTC audio
- Address-bar suggestions (history, bookmarks, search), desktop mode per tab, custom user agents
- App-owned download manager: pause/resume/cancel/retry, type classification, share/open/copy link
- WebExtension support (install from AMO; see the in-app Extensions screen for current limits)
- Persistent site permissions, pull-to-refresh, per-tab page zoom (native `fullZoom`, CSP-proof)

**Local HTML projects & HTML-to-APK**
- Import ZIP/HTML, paste HTML, edit files **in-app** (CodeMirror editor with syntax highlighting,
  file tree, find, 800 ms autosave, preview-in-tab), export as ZIP
- Package your own site in `app/src/main/assets/www/` and the built APK opens it as its home page

**Persistence**
- Room/SQLite (WAL): sessions, tabs, groups, per-session history, bookmarks, permissions, downloads,
  workspaces, recently-closed — restored after process death or reboot

---

## Install

1. Grab the newest APK from **[Releases](../../releases)** (`…-arm64-v8a-release.apk` for almost every phone,
   `…-armeabi-v7a-release.apk` for older 32-bit devices).
2. Open it and allow "install unknown apps" for your file manager/browser.
3. Update in place any time a newer release ships (same signing key on every release).

Every release page lists a full changelog of what changed.

---

## Build it yourself (no local tools)

1. Fork/push this repository to GitHub (keep the hidden `.github/` directory).
2. Open **Actions → Build APK** — it runs on every push to `main` and can be started manually.
3. When it finishes, download the **MultiSessionBrowser-…-release** (or `-debug`) artifact and install the APK.
4. Optional: tag a version — `git tag v2.2.0-beta-1 && git push --tags` — and the APKs are attached
   to a GitHub Release with the changelog automatically.

The build refuses stale checkouts (`versionCode` gate), requires the pinned release keystore secrets
and verifies the signer fingerprint, and keeps the browsing engine on GeckoView (a CI guard rejects
WebView references outside the in-app editor host).

### Release signing (repository secrets)
`KEYSTORE_BASE64` (`base64 -w0 my.jks`), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Without them the release APK falls back to the debug key — fine for testing, but such builds cannot
update over a properly signed release.

### Build locally
JDK 17 + Android SDK (platform 37.1, build-tools 36.0.0):

```
gradle wrapper --gradle-version 9.4.1   # once, generates ./gradlew
./gradlew assembleDebug
```

### Toolchain (versions verified together)

| Component | Version |
|---|---|
| Android Gradle Plugin | 9.2.1 (built-in Kotlin; Kotlin Gradle plugin 2.4.20 via buildscript classpath) |
| Gradle | 9.4.1 |
| KSP / Room | 2.3.12 / 2.8.5 |
| GeckoView | 155.0.20260903215306 (`geckoViewVersion` in `app/build.gradle.kts`) |
| JDK | 17 |
| compileSdk / targetSdk / minSdk | 37.1 / 35 / 28 (Android 9) |

---

## Repository layout

```
app/src/main/java/app/multisession/browser/
  core/        BrowserCore, AppLog, Prefs — process-wide state
  data/        Room database (entities, DAOs, repository)
  tabs/        TabManager, Tab model, restore/hibernation
  session/     SessionManager, per-session Gecko isolation
  engine/      GeckoEngine, session factories, delegates
  ui/          browser, sessions, tabs, library, settings, projects
  projects/    local HTML projects + in-app editor
  extensions/  WebExtension wiring
  downloads/   app-owned download manager
  permissions/ per-site permission store
.github/workflows/   CI: build, sign, gate, publish
tools/               omni.ja patch script used by CI
```

## Contributing

Issues and pull requests are welcome.

- Describe bugs with your device, Android version, app version and exact steps; a `logcat`
  snippet with tag `MSB.*` is gold.
- Keep the project conventions: version-tagged KDoc for user-visible changes, additive-only Room
  migrations, no new `try/catch` that swallows failures silently, CI is the compile gate.
- Feature work starts from a short design spec; releases are beta-train until a feature wave ships.

---

## Legal

- [Privacy policy](PRIVACY.md) · [Terms of service](TERMS.md) · [License (MIT)](LICENSE)
- Firefox is a trademark of the Mozilla Foundation. MultiSession Browser uses Mozilla's
  GeckoView engine (MPL 2.0) and is not affiliated with or endorsed by Mozilla.
