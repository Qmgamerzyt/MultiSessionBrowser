package app.multisession.browser.ui.storage

import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import app.multisession.browser.BrowserApp
import app.multisession.browser.R
import app.multisession.browser.data.db.SessionEntity
import app.multisession.browser.data.db.contextId
import app.multisession.browser.tabs.ThumbnailStore
import app.multisession.browser.ui.sessions.SessionEditDialog
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * v2.3.2-beta-5: one level inside a session folder (file-manager drill-down).
 * Three states popped by back: FOLDERS (Site data / Thumbnails / Rename) ->
 * ORIGINS (per-origin sizes, delete one origin) or THUMBS (per-tab previews, delete one/all).
 *
 * Deleting an origin targets exactly this session's copy (the dir name carries the session's
 * gvctx marker) after hibernating the session's GeckoSessions; cookies live in Gecko's shared
 * sqlite and are NOT touched per-origin - only the "Clear all site data" escape hatch clears them.
 *
 * v2.3.2-beta-5 review fixes: rows group by pretty origin across every quota repo/suffix variant
 * and delete ALL of those dirs; grouping runs on IO; state survives rotate; load runs in onResume;
 * delete result is reported; stale rows stay visible while rescanning.
 */
class StorageSessionActivity : AppCompatActivity() {

    private val core get() = BrowserApp.core()
    private lateinit var list: LinearLayout
    private lateinit var total: TextView
    private lateinit var session: SessionEntity
    private var loadJob: Job? = null
    private var rescan: Runnable? = null
    private var state = State.FOLDERS
    private var loaded = false

    private enum class State { FOLDERS, ORIGINS, THUMBS }

    /** One origin as shown: merged across quota repos / suffix variants, every real dir kept. */
    private class OriginGroup(val pretty: String) {
        var bytes = 0L
        val dirs = mutableSetOf<String>()
    }

    private var origins: List<OriginGroup> = emptyList()
    private var thumbs: List<Pair<String, Long>> = emptyList()
    private var siteBytes = 0L
    private var thumbBytes = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_storage)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = findViewById(R.id.storageList)
        total = findViewById(R.id.storageTotal)
        session = core.sessions.get(intent.getStringExtra(EXTRA_SESSION_ID)) ?: run { finish(); return }
        toolbar.title = session.name
        savedInstanceState?.let { state = State.values()[it.getInt(KEY_STATE, 0)] }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (state != State.FOLDERS) { state = State.FOLDERS; render() } else finish()
            }
        })
        // First load and every return-from-background happen in onResume.
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_STATE, state.ordinal)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed(); return true
    }

    /** Scan result built entirely on IO (walk + grouping) so main only renders. */
    private data class ScanResult(
        val origins: List<OriginGroup>,
        val thumbs: List<Pair<String, Long>>,
        val site: Long,
        val thumb: Long
    )

    private fun load() {
        loadJob?.cancel()
        rescan?.let { list.removeCallbacks(it); rescan = null }
        total.text = getString(R.string.storage_calculating)
        // Old rows stay visible until the new numbers land - no blank "Calculating" flash.
        val s = session
        val tabSession = mutableMapOf<String, String>()
        core.tabs.allTabsFor(s.id).forEach { tabSession[it.id] = s.id }
        val marker = StorageScan.gvctx(s.contextId)
        val thumbsPrefix = File(filesDir, "thumbs").absolutePath + File.separator
        loadJob = lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { classify(marker, thumbsPrefix, tabSession) }
            if (isDestroyed) return@launch
            origins = r.origins
            thumbs = r.thumbs
            siteBytes = r.site
            thumbBytes = r.thumb
            loaded = true
            render()
        }
    }

    private suspend fun classify(
        marker: String,
        thumbsPrefix: String,
        tabSession: Map<String, String>
    ): ScanResult {
        val groups = linkedMapOf<String, OriginGroup>()
        var site = 0L
        val thumbGroups = mutableMapOf<String, Long>()
        var thumb = 0L
        StorageScan.scan(dataDir).forEach { e ->
            if (e.path.contains(marker)) {
                val seg = StorageScan.originSegment(e.path, marker) ?: return@forEach
                val pretty = StorageScan.prettyOrigin(seg)
                val g = groups.getOrPut(pretty) { OriginGroup(pretty) }
                g.bytes += e.size
                g.dirs += StorageScan.originDirPath(e.path, seg)
                site += e.size
            } else if (e.path.startsWith(thumbsPrefix)) {
                val tabId = e.path.substringAfterLast('/').substringBefore('.')
                if (tabSession.containsKey(tabId)) {
                    thumbGroups[tabId] = (thumbGroups[tabId] ?: 0L) + e.size
                    thumb += e.size
                }
            }
        }
        return ScanResult(
            origins = groups.values.sortedByDescending { it.bytes },
            thumbs = thumbGroups.map { it.key to it.value }.sortedByDescending { it.second },
            site = site,
            thumb = thumb
        )
    }

    private fun render() {
        list.removeAllViews()
        total.text = getString(R.string.storage_session_breakdown, fmt(siteBytes), fmt(thumbBytes))
        when (state) {
            State.FOLDERS -> {
                header(session.name)
                entry(R.drawable.ic_folder, getString(R.string.storage_site_data), fmt(siteBytes), nav = true) {
                    state = State.ORIGINS; render()
                }
                entry(R.drawable.ic_image, getString(R.string.storage_thumbnails), fmt(thumbBytes), nav = true) {
                    state = State.THUMBS; render()
                }
                entry(R.drawable.ic_label, getString(R.string.storage_rename_session), session.name) { rename() }
            }
            State.ORIGINS -> {
                header(getString(R.string.storage_site_data))
                // Pinned top: after a long origin list a bottom row would be buried.
                entry(R.drawable.ic_delete, getString(R.string.storage_clear_all_site_data), fmt(siteBytes)) {
                    confirmClearAll()
                }
                if (loaded && origins.isEmpty()) emptyRow()
                origins.forEach { g ->
                    entry(R.drawable.ic_folder, g.pretty, fmt(g.bytes)) { confirmDeleteOrigin(g) }
                }
            }
            State.THUMBS -> {
                header(getString(R.string.storage_thumbnails))
                if (loaded && thumbs.isEmpty()) emptyRow()
                thumbs.forEach { (tabId, bytes) ->
                    entry(R.drawable.ic_image, tabTitle(tabId), fmt(bytes)) { confirmDeleteThumb(tabId) }
                }
                entry(R.drawable.ic_delete, getString(R.string.storage_delete_all_thumbs), fmt(thumbBytes)) {
                    confirmDeleteAllThumbs()
                }
            }
        }
    }

    /** Title -> url -> "Untitled tab" (a raw tabId hash matches no tab he knows). */
    private fun tabTitle(tabId: String): String {
        val tab = core.tabs.get(tabId)
        return tab?.title?.takeIf { it.isNotBlank() }
            ?: tab?.url?.takeIf { it.isNotBlank() }
            ?: getString(R.string.storage_untitled_tab)
    }

    private fun rename() {
        SessionEditDialog.show(this, session) { name, color, _ ->
            lifecycleScope.launch {
                core.sessions.update(session.id, name, color)
                session = core.sessions.get(session.id) ?: session
                toolbar().title = session.name
                render()
            }
        }
    }

    private fun confirmDeleteOrigin(g: OriginGroup) {
        var msg = getString(R.string.storage_delete_origin_confirm, g.pretty, fmt(g.bytes))
        if (g.dirs.size > 1) msg += " " + getString(R.string.storage_origin_folders, g.dirs.size)
        MaterialAlertDialogBuilder(this)
            .setTitle(g.pretty)
            .setMessage(msg)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    // Close this session's GeckoSessions first so Gecko is idle on that origin,
                    // then remove exactly this session's copies of it (other sessions keep theirs).
                    core.tabs.hibernateSession(session.id)
                    // hibernate only queues GeckoSession.close() (fire-and-forget); give Gecko's
                    // storage thread a beat to flush before pulling the dir out from under it.
                    // shortcut: fixed 500ms settle; if a heavy page leaves SQLITE_IOERR residue,
                    // chain a real completion signal instead.
                    delay(500)
                    val ok = withContext(Dispatchers.IO) {
                        g.dirs.all { p -> val f = File(p); !f.exists() || f.deleteRecursively() }
                    }
                    if (isDestroyed) return@launch
                    Toast.makeText(
                        this@StorageSessionActivity,
                        if (ok) getString(R.string.storage_freed, fmt(g.bytes))
                        else getString(R.string.storage_delete_failed),
                        Toast.LENGTH_LONG
                    ).show()
                    load()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteThumb(tabId: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.storage_delete_thumbs))
            .setMessage(R.string.storage_delete_thumb_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                ThumbnailStore.delete(tabId)   // queued on ThumbnailStore's own executor
                rescanSoon()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteAllThumbs() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storage_delete_all_thumbs)
            .setMessage(R.string.storage_delete_thumbs_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                core.tabs.allTabsFor(session.id).forEach { ThumbnailStore.delete(it.id) }
                rescanSoon()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClearAll() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storage_clear_all_site_data)
            .setMessage(R.string.storage_clear_site_data_confirm)
            .setPositiveButton(R.string.clear) { _, _ ->
                // clearData returns Unit (GeckoResult not exposed) - rescanSoon is the truth
                // signal: if the async clear failed the numbers simply stay put.
                lifecycleScope.launch {
                    core.sessions.clearData(session.id, cookies = true, storage = true, cache = false, history = false)
                    Toast.makeText(this@StorageSessionActivity, R.string.session_data_cleared, Toast.LENGTH_SHORT).show()
                    rescanSoon()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** v2.3.2-beta-5: clears land asynchronously; rescan after they land (see StorageActivity). */
    private fun rescanSoon() {
        total.text = getString(R.string.storage_calculating)
        rescan?.let { list.removeCallbacks(it) }
        val r = Runnable { rescan = null; if (!isDestroyed) load() }
        rescan = r
        list.postDelayed(r, 1000)
    }

    private fun header(text: String) {
        val tv = TextView(this)
        tv.text = text
        tv.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
        tv.setTextColor(MaterialColors.getColor(tv, com.google.android.material.R.attr.colorOnSurfaceVariant))
        val pad = (16 * resources.displayMetrics.density).toInt()
        tv.setPadding(0, pad, 0, pad / 2)
        list.addView(tv)
    }

    private fun emptyRow() {
        val tv = TextView(this)
        tv.text = getString(R.string.storage_none)
        tv.setTextColor(MaterialColors.getColor(tv, com.google.android.material.R.attr.colorOnSurfaceVariant))
        tv.setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)
        list.addView(tv)
    }

    /** chevron only on rows that navigate deeper; action rows (dialogs) show none. */
    private fun entry(icon: Int, title: String, size: String, nav: Boolean = false, onClick: () -> Unit): LinearLayout {
        val row = layoutInflater.inflate(R.layout.item_storage_entry, list, false) as LinearLayout
        row.findViewById<ImageView>(R.id.entryIcon).setImageResource(icon)
        row.findViewById<TextView>(R.id.entryTitle).text = title
        row.findViewById<TextView>(R.id.entrySize).text = size
        row.findViewById<ImageView>(R.id.entryChevron).isVisible = nav
        row.setOnClickListener { onClick() }
        list.addView(row)
        return row
    }

    private fun toolbar() = findViewById<MaterialToolbar>(R.id.toolbar)

    private fun fmt(bytes: Long): String = StorageScan.fmt(bytes)

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
        private const val KEY_STATE = "state"
    }
}
