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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * v2.3.2-beta-5: one level inside a session folder (file-manager drill-down).
 * Three states popped by back: FOLDERS (Site data / Thumbnails / Rename) ->
 * ORIGINS (per-origin sizes, delete one origin) or THUMBS (per-tab previews, delete one/all).
 *
 * Deleting an origin dir targets exactly this session's copy (the dir name carries the session's
 * gvctx marker) after hibernating the session's GeckoSessions; cookies live in Gecko's shared
 * sqlite and are NOT touched per-origin - only the "Clear all site data" escape hatch clears them.
 */
class StorageSessionActivity : AppCompatActivity() {

    private val core get() = BrowserApp.core()
    private lateinit var list: LinearLayout
    private lateinit var total: TextView
    private lateinit var session: SessionEntity
    private var loadJob: Job? = null
    private var state = State.FOLDERS

    private enum class State { FOLDERS, ORIGINS, THUMBS }

    /** sessionId -> (originDirSegment -> (bytes, samplePath)) + thumbs tabId -> bytes from last scan. */
    private var origins: List<Triple<String, Long, String>> = emptyList()   // segment, bytes, samplePath
    private var thumbs: List<Pair<String, Long>> = emptyList()               // tabId, bytes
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

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (state != State.FOLDERS) { state = State.FOLDERS; render() } else finish()
            }
        })
        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed(); return true
    }

    private fun load() {
        loadJob?.cancel()
        total.text = getString(R.string.storage_calculating)
        list.removeAllViews()
        val s = session
        val tabSession = mutableMapOf<String, String>()
        core.tabs.allTabsFor(s.id).forEach { tabSession[it.id] = s.id }
        val marker = StorageScan.gvctx(s.contextId)
        val thumbsPrefix = File(filesDir, "thumbs").absolutePath + File.separator
        loadJob = lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { StorageScan.scan(dataDir) }
            if (isDestroyed) return@launch

            val groups = mutableMapOf<String, Pair<Long, String>>()   // segment -> (bytes, samplePath)
            var site = 0L
            val thumbGroups = mutableMapOf<String, Long>()
            var thumb = 0L
            entries.forEach { e ->
                if (e.path.contains(marker)) {
                    val seg = StorageScan.originSegment(e.path, marker) ?: return@forEach
                    val cur = groups[seg]
                    groups[seg] = ((cur?.first ?: 0L) + e.size) to (cur?.second ?: e.path)
                    site += e.size
                } else if (e.path.startsWith(thumbsPrefix)) {
                    val sid = tabSession[e.path.substringAfterLast('/').substringBefore('.')]
                    if (sid != null) {
                        val tabId = e.path.substringAfterLast('/').substringBefore('.')
                        thumbGroups[tabId] = (thumbGroups[tabId] ?: 0L) + e.size
                        thumb += e.size
                    }
                }
            }
            origins = groups.map { (seg, v) -> Triple(seg, v.first, v.second) }.sortedByDescending { it.second }
            thumbs = thumbGroups.map { it.key to it.value }.sortedByDescending { it.second }
            siteBytes = site
            thumbBytes = thumb
            render()
        }
    }

    private fun render() {
        list.removeAllViews()
        when (state) {
            State.FOLDERS -> {
                total.text = getString(R.string.storage_session_breakdown, fmt(siteBytes), fmt(thumbBytes))
                header(session.name)
                entry(R.drawable.ic_folder, getString(R.string.storage_site_data), fmt(siteBytes)) {
                    state = State.ORIGINS; render()
                }
                entry(R.drawable.ic_image, getString(R.string.storage_thumbnails), fmt(thumbBytes)) {
                    state = State.THUMBS; render()
                }
                entry(R.drawable.ic_label, getString(R.string.storage_rename_session), session.name) { rename() }
            }
            State.ORIGINS -> {
                total.text = getString(R.string.storage_session_breakdown, fmt(siteBytes), fmt(thumbBytes))
                header(getString(R.string.storage_site_data))
                if (origins.isEmpty()) emptyRow()
                origins.forEach { (seg, bytes, sample) ->
                    entry(R.drawable.ic_folder, StorageScan.prettyOrigin(seg), fmt(bytes)) {
                        confirmDeleteOrigin(seg, bytes, sample)
                    }
                }
                entry(R.drawable.ic_delete, getString(R.string.storage_clear_all_site_data), fmt(siteBytes)) {
                    confirmClearAll()
                }
            }
            State.THUMBS -> {
                total.text = getString(R.string.storage_session_breakdown, fmt(siteBytes), fmt(thumbBytes))
                header(getString(R.string.storage_thumbnails))
                if (thumbs.isEmpty()) emptyRow()
                thumbs.forEach { (tabId, bytes) ->
                    val title = core.tabs.get(tabId)?.title?.takeIf { it.isNotBlank() } ?: tabId.take(8)
                    entry(R.drawable.ic_image, title, fmt(bytes)) { confirmDeleteThumb(tabId) }
                }
                entry(R.drawable.ic_delete, getString(R.string.storage_delete_all_thumbs), fmt(thumbBytes)) {
                    confirmDeleteAllThumbs()
                }
            }
        }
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

    private fun confirmDeleteOrigin(seg: String, bytes: Long, sample: String) {
        val pretty = StorageScan.prettyOrigin(seg)
        MaterialAlertDialogBuilder(this)
            .setTitle(pretty)
            .setMessage(getString(R.string.storage_delete_origin_confirm, pretty, fmt(bytes)))
            .setPositiveButton(R.string.delete) { _, _ ->
                val dir = StorageScan.originDirPath(sample, seg)
                lifecycleScope.launch {
                    // Close this session's GeckoSessions first so Gecko is idle on that origin,
                    // then remove exactly this session's copy of it (other sessions keep theirs).
                    core.tabs.hibernateSession(session.id)
                    withContext(Dispatchers.IO) { File(dir).deleteRecursively() }
                    if (!isDestroyed) load()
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
        list.postDelayed({ if (!isDestroyed) load() }, 1000)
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

    private fun entry(icon: Int, title: String, size: String, onClick: () -> Unit): LinearLayout {
        val row = layoutInflater.inflate(R.layout.item_storage_entry, list, false) as LinearLayout
        row.findViewById<ImageView>(R.id.entryIcon).setImageResource(icon)
        row.findViewById<TextView>(R.id.entryTitle).text = title
        row.findViewById<TextView>(R.id.entrySize).text = size
        row.findViewById<ImageView>(R.id.entryChevron).isVisible = true
        row.setOnClickListener { onClick() }
        list.addView(row)
        return row
    }

    private fun toolbar() = findViewById<MaterialToolbar>(R.id.toolbar)

    private fun fmt(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
    }
}
