package app.multisession.browser.update

import android.os.Build
import app.multisession.browser.BuildConfig
import app.multisession.browser.core.Prefs
import app.multisession.browser.core.UpdateCache
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A stable GitHub release carrying one APK asset for this device's ABI. */
data class StableRelease(
    /** `tag_name` with the leading `v` stripped, e.g. `2.3.0-stable`. */
    val version: String,
    val apkUrl: String,
    val apkName: String,
)

/**
 * Stable-only in-app update check (spec 2026-12-11).
 *
 * Why GitHub's `releases/latest`: that endpoint returns only non-prerelease, non-draft
 * releases by GitHub's definition, so beta/alpha/rc tags are never offered - "stable only"
 * needs no filtering of our own. There is no push, no server and no new dependency: one
 * blocking `HttpURLConnection` GET (the [app.multisession.browser.extensions.AmoApi] pattern)
 * plus a SharedPreferences cache.
 *
 * Cache policy: at most one network fetch per 24h (unauthenticated GitHub API = 60 req/hr
 * per IP) AND only for the [BuildConfig.VERSION_NAME] it was fetched under - updating the app
 * invalidates the cache automatically. A `force = true` check (the Settings row) always hits
 * the network; the app-open popup never does.
 *
 * All functions are blocking (socket + JSON): call them from `Dispatchers.IO` inside
 * `runCatching` / [check], never from the main thread.
 */
object UpdateChecker {
    private const val URL_LATEST = "https://api.github.com/repos/Qmgamerzyt/MultiSessionBrowser/releases/latest"
    private const val TIMEOUT_MS = 15_000
    private const val CACHE_TTL_MS = 24 * 60 * 60 * 1000L
    private val TAG_PARSE = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:-(.+))?$""")

    /**
     * Pure version comparison. `latest`/`current` are versionNames or tags (`v` prefix allowed).
     *
     * 1. Unparseable string -> `false` ([fetchLatest] validates the remote tag before this
     *    ever sees it; locally we never nag on a parse quirk).
     * 2. Compare the (major, minor, patch) triple lexicographically.
     * 3. Equal triple -> `true` iff [latest] is release-style (no suffix, or exactly `stable`)
     *    AND [current] is prerelease-style (suffix present, not `stable`). That offers
     *    `2.3.0-beta-3` the `2.3.0-stable` release while never offering a stable install an
     *    older/beta tag (no downgrades).
     */
    fun isNewer(latest: String, current: String): Boolean {
        val l = TAG_PARSE.matchEntire(latest) ?: return false
        val c = TAG_PARSE.matchEntire(current) ?: return false
        val lt = Triple(
            l.groupValues[1].toIntOrNull() ?: return false,
            l.groupValues[2].toIntOrNull() ?: return false,
            l.groupValues[3].toIntOrNull() ?: return false,
        )
        val ct = Triple(
            c.groupValues[1].toIntOrNull() ?: return false,
            c.groupValues[2].toIntOrNull() ?: return false,
            c.groupValues[3].toIntOrNull() ?: return false,
        )
        if (lt.first != ct.first) return lt.first > ct.first
        if (lt.second != ct.second) return lt.second > ct.second
        if (lt.third != ct.third) return lt.third > ct.third
        // Equal triple -> the suffix rule (rule 3 of the KDoc).
        val latestSuffix = l.groupValues[4].takeIf { it.isNotEmpty() }
        val currentSuffix = c.groupValues[4].takeIf { it.isNotEmpty() }
        val latestIsRelease = latestSuffix == null || latestSuffix == "stable"
        val currentIsPre = currentSuffix != null && currentSuffix != "stable"
        return latestIsRelease && currentIsPre
    }

    /**
     * Blocking GET of `releases/latest`; throws on network/HTTP/parse failure or when the
     * release has no APK asset for this device's primary ABI. GitHub rejects requests
     * without a `User-Agent`, so it is always sent.
     */
    fun fetchLatest(): StableRelease {
        val conn = URL(URL_LATEST).openConnection() as HttpURLConnection
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.setRequestProperty("User-Agent", "MultiSessionBrowser/${BuildConfig.VERSION_NAME}")
        conn.setRequestProperty("Accept", "application/json")
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IllegalStateException("GitHub returned HTTP $code")
            val json = conn.inputStream.use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
            val version = json.optString("tag_name").removePrefix("v")
            if (!TAG_PARSE.matches(version)) throw IllegalStateException("Unparseable release tag: $version")
            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "armeabi-v8a"
            val needle = if (abi == "arm64-v8a") "arm64-v8a" else "armeabi-v7a"
            val assets = json.optJSONArray("assets")
            var match: Pair<String, String>? = null   // apkUrl to apkName
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name")
                    if (name.endsWith(".apk") && name.contains(needle)) {
                        match = a.optString("browser_download_url") to name
                        break
                    }
                }
            }
            val (apkUrl, apkName) = match ?: throw IllegalStateException("Release has no APK asset for $needle")
            return StableRelease(version, apkUrl, apkName)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * The one entry point: `success(null)` = up-to-date, `success(release)` = update available,
     * `failure` = could not check (offline, rate-limited, malformed). Never throws.
     * [force] bypasses the 24h cache (Settings row); the app-open popup passes `false`.
     */
    fun check(force: Boolean): Result<StableRelease?> = runCatching {
        val now = System.currentTimeMillis()
        if (!force) {
            val cached = Prefs.updateCache
            if (cached != null && now - cached.checkedAt in 0..CACHE_TTL_MS &&
                cached.forVersion == BuildConfig.VERSION_NAME
            ) {
                return@runCatching cached.release.takeIf { isNewer(it.version, BuildConfig.VERSION_NAME) }
            }
        }
        val latest = fetchLatest()
        Prefs.updateCache = UpdateCache(now, BuildConfig.VERSION_NAME, latest)
        latest.takeIf { isNewer(it.version, BuildConfig.VERSION_NAME) }
    }
}
