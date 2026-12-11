package app.multisession.browser.core

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import app.multisession.browser.update.StableRelease

/** Snapshot of the last successful update check, written by `update.UpdateChecker`. */
data class UpdateCache(val checkedAt: Long, val forVersion: String, val release: StableRelease)

/**
 * Single access point for app configuration (backed by the default SharedPreferences,
 * which is also what the Settings screen edits). Nothing sensitive is stored here.
 */
object Prefs {
    const val KEY_SEARCH_ENGINE = "search_engine"
    const val KEY_CUSTOM_SEARCH = "custom_search_url"
    const val KEY_HOMEPAGE = "homepage"
    const val KEY_JAVASCRIPT = "javascript_enabled"
    const val KEY_THIRD_PARTY_COOKIES = "third_party_cookies"
    const val KEY_UA_MODE = "user_agent_mode"
    const val KEY_CUSTOM_UA = "custom_user_agent"
    const val KEY_THEME = "theme"
    const val KEY_ASK_DOWNLOAD = "ask_before_download"
    const val KEY_AUTOPLAY = "media_autoplay"
    const val KEY_ZOOM = "zoom_enabled"
    /** Global page-scale default (percent, stored as a string because it comes from a ListPreference). */
    const val KEY_PAGE_SCALE = "page_scale"
    const val KEY_SAFE_BROWSING = "safe_browsing"
    const val KEY_OPEN_EXTERNAL_APPS = "open_external_apps"
    const val KEY_LIVE_TAB_LIMIT = "live_tab_limit"
    const val KEY_ACTIVE_SESSION = "active_session_id"
    const val KEY_WEBRTC_COMPAT = "webrtc_compat"
    const val KEY_IDLE_HIBERNATE = "idle_hibernate_minutes"
    /** Web console messages -> logcat (site diagnostics; always on in debug builds). */
    const val KEY_CONSOLE_LOG = "console_log"
    /** In-app update check: last successful GitHub `releases/latest` fetch (valid 24h + the versionName it ran for). */
    const val KEY_UPDATE_CHECKED_AT = "update_checked_at"
    const val KEY_UPDATE_FOR_VERSION = "update_for_version"
    const val KEY_UPDATE_LATEST_TAG = "update_latest_tag"
    const val KEY_UPDATE_APK_URL = "update_apk_url"
    const val KEY_UPDATE_APK_NAME = "update_apk_name"

    private const val DDG = "https://duckduckgo.com/?q=%s"

    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        sp = PreferenceManager.getDefaultSharedPreferences(context)
    }

    fun searchUrlFor(query: String): String {
        val template = when (sp.getString(KEY_SEARCH_ENGINE, "google")) {
            "google" -> "https://www.google.com/search?q=%s"
            "bing" -> "https://www.bing.com/search?q=%s"
            "custom" -> sp.getString(KEY_CUSTOM_SEARCH, null)?.takeIf { it.contains("%s") } ?: DDG
            else -> DDG
        }
        return template.replace("%s", Uri.encode(query))
    }

    val homepage: String
        get() = sp.getString(KEY_HOMEPAGE, "")?.trim()?.takeIf { it.isNotEmpty() } ?: UrlUtils.START_PAGE

    val javaScriptEnabled: Boolean get() = sp.getBoolean(KEY_JAVASCRIPT, true)
    val thirdPartyCookies: Boolean get() = sp.getBoolean(KEY_THIRD_PARTY_COOKIES, true)
    val uaMode: String get() = sp.getString(KEY_UA_MODE, "default") ?: "default"
    val customUserAgent: String get() = sp.getString(KEY_CUSTOM_UA, "") ?: ""
    val askBeforeDownload: Boolean get() = sp.getBoolean(KEY_ASK_DOWNLOAD, true)
    val mediaAutoplay: Boolean get() = sp.getBoolean(KEY_AUTOPLAY, false)
    val zoomEnabled: Boolean get() = sp.getBoolean(KEY_ZOOM, true)
    val consoleLog: Boolean get() = sp.getBoolean(KEY_CONSOLE_LOG, false)

    /**
     * Global default page scale in percent (50..200, 100 = no scaling). Hard-coded here rather than
     * read from `engine.PageScale` so `core` never depends on the engine; the bounds are the same ones
     * `PageScale.clamp` enforces. A site with its own rule ignores this — see `engine/PageScale`.
     */
    val pageScaleDefault: Int
        get() = (sp.getString(KEY_PAGE_SCALE, "100") ?: "100").toIntOrNull()?.coerceIn(50, 200) ?: 100
    val safeBrowsing: Boolean get() = sp.getBoolean(KEY_SAFE_BROWSING, true)
    val openExternalApps: Boolean get() = sp.getBoolean(KEY_OPEN_EXTERNAL_APPS, true)
    /** WebRTC device compatibility prefs for Gecko (audio output enumeration / full-duplex audio). Default on. */
    val webrtcCompat: Boolean get() = sp.getBoolean(KEY_WEBRTC_COMPAT, true)

    /** Maximum number of open GeckoSessions kept at once (active tab included). */
    val liveTabLimit: Int
        get() = (sp.getString(KEY_LIVE_TAB_LIMIT, "6") ?: "6").toIntOrNull()?.coerceIn(1, 30) ?: 6

    /** Background tabs unused for this many minutes release their GeckoSession (0 = only the live-tab limit applies). */
    val idleHibernateMinutes: Int
        get() = (sp.getString(KEY_IDLE_HIBERNATE, "30") ?: "30").toIntOrNull()?.coerceIn(0, 720) ?: 30

    var activeSessionId: String?
        get() = sp.getString(KEY_ACTIVE_SESSION, null)
        set(value) = sp.edit().putString(KEY_ACTIVE_SESSION, value).apply()

    /** Last successful update check; `UpdateChecker` treats it as fresh for 24h and only for the versionName it ran under. */
    var updateCache: UpdateCache?
        get() {
            val at = sp.getLong(KEY_UPDATE_CHECKED_AT, 0L)
            if (at == 0L) return null
            val forVersion = sp.getString(KEY_UPDATE_FOR_VERSION, null) ?: return null
            val tag = sp.getString(KEY_UPDATE_LATEST_TAG, null) ?: return null
            val url = sp.getString(KEY_UPDATE_APK_URL, null) ?: return null
            val name = sp.getString(KEY_UPDATE_APK_NAME, null) ?: return null
            return UpdateCache(at, forVersion, StableRelease(tag, url, name))
        }
        set(value) {
            val e = sp.edit()
            if (value == null) {
                e.remove(KEY_UPDATE_CHECKED_AT).remove(KEY_UPDATE_FOR_VERSION)
                    .remove(KEY_UPDATE_LATEST_TAG).remove(KEY_UPDATE_APK_URL).remove(KEY_UPDATE_APK_NAME)
            } else {
                e.putLong(KEY_UPDATE_CHECKED_AT, value.checkedAt)
                    .putString(KEY_UPDATE_FOR_VERSION, value.forVersion)
                    .putString(KEY_UPDATE_LATEST_TAG, value.release.version)
                    .putString(KEY_UPDATE_APK_URL, value.release.apkUrl)
                    .putString(KEY_UPDATE_APK_NAME, value.release.apkName)
            }
            e.apply()
        }

    fun nightMode(): Int = when (sp.getString(KEY_THEME, "system")) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    fun registerListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = sp.registerOnSharedPreferenceChangeListener(l)
    fun unregisterListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = sp.unregisterOnSharedPreferenceChangeListener(l)
}
