# Privacy Policy

**Last updated: 2026-12-13**

Short version: MultiSession Browser is a local app. No accounts, no developer server, no
tracking, no ads, no analytics, no AI processing. Your browsing data stays on your device.
Nothing is sold or shared with third parties for marketing.

## Who to contact

Open a GitHub issue: <https://github.com/Qmgamerzyt/MultiSessionBrowser/issues>

## Data stored on your device

Everything lives in the app's private storage on your device and is never uploaded by us:

- **Browsing data (Room/SQLite):** sessions, tabs, tab groups, recently closed tabs and
  groups, per-session history, bookmarks, site permissions, downloads list, workspaces.
- **Site data (held by the engine, isolated per session):** cookies, localStorage,
  IndexedDB, cache.
- **Incognito sessions** are never persisted.
- **Android cloud backup is disabled** for this app (`allowBackup="false"`), so system
  backups never include this data.

You can delete it at any time: **Settings** offers clear cookies / storage / cache / history
per session, plus **Clear history of all sessions**. Uninstalling the app removes everything.

## What leaves your device

Only when you use the app, and only to the service involved:

| Destination | Why | When |
|---|---|---|
| Websites you visit | Normal browsing — the site sees your IP address and user agent, as with any browser | Whenever a page loads |
| Google, Bing or DuckDuckGo (your search setting) | Your search queries | When you search |
| `connectivitycheck.gstatic.com`, `cp.cloudflare.com`, `www.msftconnecttest.com` | Captive-portal / online check (tiny "generate 204" probes, no personal data) | Network checks |
| `api.github.com` | App update check: installed version vs latest release. No personal data | App open at most once per 24 h, or Settings → **Check for update** |
| `addons.mozilla.org` | Search, details and install of the Firefox add-ons you choose | When you use the Extensions screen |
| Google Safe Browsing (via the Gecko engine) | Warn about dangerous sites using abbreviated URL checks | On by default; toggle under Settings → **Safe Browsing** |

Web pages may themselves load third parties (ads, analytics, CDNs) — that is the site's
behavior, not ours. Each session's cookies and site data stay isolated to that session.

## What we never collect

- No email addresses, no accounts, no personal profile.
- No telemetry, no crash reports, no advertising IDs, no analytics of our own.
- No AI services — nothing you browse is sent to any AI model.
- Nothing sold or shared with third parties for marketing.

## The engine (GeckoView by Mozilla)

The browsing engine is Mozilla's GeckoView. This app does not enable or configure Mozilla
telemetry or crash reporting (GeckoView ships with unified telemetry disabled, and this
project adds no reporting of its own). For anything the engine does under its own defaults,
see Mozilla's privacy notice: <https://www.mozilla.org/privacy/>

## Children

The app collects no data from anyone, including children.

## Changes

Changes to this policy are committed to this file in the project repository and noted in
the release changelog. Contact: GitHub issues (link above).
