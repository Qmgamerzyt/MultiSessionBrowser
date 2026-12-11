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
- Feature work starts from a short design spec; releases are beta-train until a feature wave ships
  (see changelog policy below).

---

## Changelog

Releases follow a **beta train**: while only fixes land, versions increment `2.2.0-beta-1`,
`2.2.0-beta-2`, …; the next feature wave starts a new minor. After `2.2.0-stable` the app stays
on the train again: each feature wave ships as `-beta-N` for on-device testing until the next
stable cut (current wave: `2.3.0-beta-2`).

### 2.3.0-beta-2
- **Changed — tab cards rebuilt to Chrome's geometry:** 24dp card radius, 8dp cell margin, a 40dp
  title row (favicon + title + ⋮ menu as the card's single top-right control — the separate close
  cross is gone and **Close tab** now lives inside that menu) and a
  thumbnail inset 4dp with 20dp top / 12dp bottom radii; group cards now show their name row *above*
  the mosaic (16dp radius, 4dp tile insets with 4dp radii).
- **Changed — responsive grid:** column count follows Chrome's rule — 2 columns under 600dp, 3 from
  600–799dp, 4 from 800dp — and every cell's height is derived from the column width at Chrome's
  0.85 aspect ratio, so cards re-aspect exactly on rotation instead of keeping a fixed height.
- **Changed — Chrome's live-reflow drag:** the grid reflows *while* you drag — neighbours shift
  under the finger and the release simply keeps wherever the model already moved (the old
  nearest-card guessing at drop time is gone). Drop targeting uses Chrome's 50%-overlap rule: the
  card the dragged card actually covers decides between a group join (ring highlight — the covered
  card shrinks to 0.8 behind a 24dp-radius ring) and a plain reorder.
- **Changed — drag and swipe feel:** the dragged card sits at 0.8 scale / 0.8 alpha over 218ms like
  Chrome, a swiping card fades to 0.2 alpha across 144dp of travel with one haptic when it first
  crosses that distance, and a long-press released *without moving* now opens the tab (Chrome's
  hold-release); any translation or action suppresses that tap.
- **Fixed — live reflow to the right:** dragging a card to the right of its right-hand neighbour now
  slides that neighbour left (the reflow insert was a no-op for the immediately-following card, so
  only the other directions moved). The dragged card now also lands exactly where its centre
  points: it takes the crossed card's slot instead of stopping one cell short, and an adjacent pair
  of group cards swaps again.

### 2.3.0-beta-1
- **New — real page previews on tab cards:** each card shows a JPEG of the actual page (captured
  once the page finishes loading, never mid-load), persisted in a bounded 8 MB cache so previews
  survive restarts; private/incognito sessions are never written to disk.
- **New — one card per group:** a whole tab group occupies a single grid cell with a 2×2 preview
  mosaic, `+N` overflow count, colour dot, name and menu — tapping it opens the group view.
- **New — group detail view:** Chrome-style member list with back arrow, group name, add-tab and
  menu; members can be drag-reordered there without ever ungrouping (order persists).
- **Changed — tab card header:** title + close in a compact header (URL row removed; the favicon
  slot is reserved — GeckoView 155 exposes no site-icon callback, so it stays empty for now).

### 2.2.1-beta-1
- **Fixed — header overlapping the status bar / notch on Android 15+:** devices running Android 15
  (API 35) enforce edge-to-edge for apps targeting SDK 35, so the system stopped reserving the
  status-bar strip and ignored the theme's bar colours — the app never applies window insets, which
  is why the session chip / toolbar rendered *under* the clock and cutout on those phones while
  Android 9–14 looked fine. The app theme now opts out of edge-to-edge enforcement
  (`windowOptOutEdgeToEdgeEnforcement`), restoring the fitted layout on every screen; older devices
  ignore the attribute and are unchanged.

### 2.2.0-stable
- **New — delete button in Downloads:** every download row now has its own trash button that
  removes the file from storage AND takes the entry off the list (one confirm for a real file;
  unfinished entries go straight).
- **New — "GitHub repository" button in the sidebar:** opens this repository in a tab — but if a
  tab of the **current session** already has the repository open (even an archived one), it
  switches to that tab instead of stacking a duplicate.
- **Changed — About moved to its own page:** everything that used to sit inline under
  Settings → About (engine & session isolation, copyright) now lives on a dedicated About screen,
  opened by a new **About** button in Settings, and the page shows the app version too.

### 2.2.0-beta-5
- **Fixed — crash when the internet was closed** (`CalledFromWrongThreadException`): the
  connectivity callback delivered on the system's internal handler thread; it is now explicitly
  bound to the main thread.
- **Fixed — connectivity feedback died after the first navigation:** cleanup code had landed in
  the wrong function and silently unregistered the callback on every URL load; it now lives in
  `onDestroy` where it belongs.
- **New — connection-quality border on the session name (replaces the Online/Offline popup):** a
  thin border around the header session name shows live latency — **green** ≤ 1 s (good), **yellow**
  ≤ 5 s, **red** > 5 s (responding but slow), **no color** when there is no usable internet
  (data/Wi-Fi on but nothing loads). Probed on every connectivity change and refreshed every 30 s
  while online (three `generate_204` fallback hosts).

### 2.2.0-beta-4
- **Removed — the permanent download strip under the address bar** (the "Downloading x · 42%" line
  that sat at the top of the app). All download feedback is the floating card now.
- **Changed — the floating download card appears at the TOP of the screen** (it used to slide up
  from the bottom): exactly 5 seconds, tap or drag down opens Downloads, any other drag dismisses.
- **Fixed — the Online/Offline chip showed nothing:** toggling the connection quickly cancelled the
  delayed check before it ever displayed; Offline/Online is now announced immediately on every
  change (the short grace period only smooths Wi-Fi → data handovers).
- **Fixed — small downloads that finished within their 5-second card** now morph in place to
  "Downloaded" with an **Open** button (a very fast download used to show no card at all).
- **New — concurrent downloads:** the card shows "N downloading" while several transfers run, and
  simultaneous start/result events queue up so each one still gets its 5 seconds.
- **Fixed — shade notifications:** no progress bar without numbers anymore — a paused download
  keeps the bar and says "Paused · X of Y"; any lingering ongoing progress bar is cleared on every
  update (it used to survive when notification permission was denied).

### 2.2.0-beta-3
- **Fixed — downloads could not be cancelled on a weak network and removed entries came back:**
  pause/cancel/delete now interrupt the transfer immediately instead of waiting for the stalled
  connection to return; a download removed from the list can no longer resurrect itself, and a
  file is never deleted underneath a running transfer (which could leave a "finished" download
  pointing at nothing — "file does not exist" when opened).
- **Fixed — address-bar suggestions:** the "Go to" row for a typed host and the new "Execute" row
  for any `:` input (scheme URLs included) now appear FIRST, so backspacing `https://` off a URL
  reliably shows the open-as-link suggestion instead of only "Search for".
- **New — connectivity feedback:** an Online/Offline chip pops up at the bottom edge for ~2.5 s
  whenever the connection is lost or restored (Chrome-style awareness without the offline page).
- **Changed — download notifications:** the permanent progress notification is gone. While the app
  is open a download card slides up from the bottom for exactly 5 seconds (tap or drag down opens
  the Downloads screen, any other drag dismisses it); the shade keeps only paused and finished
  notifications.
- **Changed — release notes:** every GitHub release now states what changed and what was fixed
  directly in the release body (extracted from this changelog) instead of linking to it.

### 2.2.0-beta-2
- **Address bar: any `:` input is executable.** Instead of an ever-growing per-scheme allowlist,
  any typed command/URL containing a colon (`file:`, `http:`, `data:`, `intent:`, `javascript:`, …)
  is executed as-is and never sent to the search engine; schemeless hosts (`example.com:8080`)
  still get `https://` automatically. `file:` URLs load only inside the projects folder (unchanged
  engine policy). While the address bar is focused, an **Execute ▶ button** appears whenever the
  input contains `:` — one tap runs it (Enter/Go works as before).

### 2.2.0-beta-1
- **Critical fix — tabs disappearing after a restart:** app start-up is now fault-isolated per
  data source, so a single unreadable database row can no longer zero the tab grid, skip
  extension start-up, or leave the session half-restored while cookies and history keep working.
  Oversized page-state blobs are capped when written and re-read row-by-row on restore; every
  launch records a status report (`init_status.txt`) and surfaces any failure through the
  existing Copy/Share "Crash captured" notification, so the exact stack can be reported straight
  from the phone.
- **In-app HTML project editor:** CodeMirror 5 (syntax highlighting, line numbers, Ctrl/Cmd-F find),
  project file tree with create/rename/delete, 800 ms debounced autosave with flush-on-preview/back,
  read-only `project.json`, UTF-8/2 MB/extension allowlist enforcement, and two entry points —
  *Edit* on the projects screen and *Edit project* in the browser menu (visible only on project pages).
- Repository open-sourced: README rewritten for contributors, development notes moved out of the
  source tree, release notes published on every GitHub Release.

### 2.1.10
- Regression fixes: pull-to-refresh on inner scrollers, extension popup touch passthrough, download
  notification actions, tab-grid drop-to-group & mid-gesture drag, selected-tab card styling.
- Page zoom now uses native `fullZoom` through a patched `omni.ja` (works on strict-CSP sites such as Discord).
- Web console → logcat toggle for on-device site diagnostics.
- Performance pass: skipped redundant Gecko IPCs on tab switches, title-only DB writes for SPA title
  churn, throttled download/notifier rebuilds, cold-start instrumentation.

### 2.1.9
- `browser.cookies` and cookie handling addressed per session's own isolated jar.

### 2.1.8
- WebExtension fixes: active-tab wiring, per-session delegates, tab-specific actions, popup lifecycle,
  add-on downloads and install feedback.

### 2.1.7
- HUD removed; fullscreen exit control, address-bar/progress fixes, pull-to-refresh, download
  notifications, full context menu with selection actions, tab-grid gestures with undo, "Add
  extension" by AMO address, add-on details/update check, Incognito naming, confirmation/undo audit.

### 2.1.6
- Fullscreen restoration via a single `applyChrome()`; extension install from pages + AMO catalog;
  host handoff for the Extensions screen.

### 2.1.5
- Fixed TabsSheet inflate crash; removed HUD menu buttons; floating close-fullscreen button.

### 2.1.4
- One stable APK signing key with a CI signer-pinning gate; crash Copy/Share notification.

### 2.1.3
- Header/HUD clean-up, fullscreen nub, crash-trace capture on uncaught exceptions.

### 2.1.2 → 2.0.0
- GeckoView 155 migration (replacing the system WebView), URL-bar suggestions, CI/release
  hardening; 2.0.x introduced session-isolated site permissions, app-owned downloads, tab groups,
  session ordering, `javascript:` handling and WebExtension support.
