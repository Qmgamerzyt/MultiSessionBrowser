package app.multisession.browser.ui.storage

import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigInteger
import java.util.Locale

/**
 * v2.3.2-beta-4: file-manager style storage screen. Sessions are folders sized by what Gecko
 * stores under their contextId plus the session's tab thumbnails; everything else in the app's
 * private data dir is one shared bucket (page cache, app database, prefs - the safety data is
 * only ever shown as a total and is never individually deletable from here).
 *
 * Per-session bytes are found by walking [android.content.Context.getDataDir] for the
 * filesystem-safe contextId marker `gvctx<hex>` (the exact form GeckoView derives in
 * StorageController.createSafeSessionContextId, so it matches on-disk partition paths).
 * The walk runs on IO against a snapshot taken on the main thread.
 */
class StorageActivity : AppCompatActivity() {

    private val core get() = BrowserApp.core()
    private lateinit var list: LinearLayout
    private lateinit var total: TextView

    /** sessionId -> (site-data bytes, thumbnail bytes) from the last measure pass. */
    private var sizes: Map<String, Pair<Long, Long>> = emptyMap()
    private var sharedBytes = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_storage)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = findViewById(R.id.storageList)
        total = findViewById(R.id.storageTotal)
        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }

    private fun load() {
        total.text = getString(R.string.storage_calculating)
        list.removeAllViews()
        val sessions = core.sessions.sessions.value
        // Tab->session map is built here (main thread) so the IO walk only reads this snapshot.
        val tabSession = mutableMapOf<String, String>()
        sessions.forEach { s -> core.tabs.allTabsFor(s.id).forEach { tabSession[it.id] = s.id } }
        lifecycleScope.launch {
            val (site, thumbs, shared) = withContext(Dispatchers.IO) { measure(sessions, tabSession) }
            if (isDestroyed) return@launch
            sizes = sessions.associate { it.id to ((site[it.id] ?: 0L) to (thumbs[it.id] ?: 0L)) }
            sharedBytes = shared
            render(sessions)
        }
    }

    private fun measure(sessions: List<SessionEntity>, tabSession: Map<String, String>): Triple<Map<String, Long>, Map<String, Long>, Long> {
        val markers = sessions.map { gvctx(it.contextId) to it.id }
        val site = mutableMapOf<String, Long>()
        val thumbs = mutableMapOf<String, Long>()
        var shared = 0L
        val thumbsPrefix = File(filesDir, "thumbs").absolutePath + File.separator

        fun visit(f: File) {
            if (f.isDirectory) { f.listFiles()?.forEach { visit(it) }; return }
            val path = f.absolutePath
            val len = f.length()
            if (path.startsWith(thumbsPrefix)) {
                val sid = tabSession[f.name.substringBefore('.')]
                if (sid != null) thumbs[sid] = (thumbs[sid] ?: 0L) + len else shared += len
            } else {
                val hit = markers.firstOrNull { path.contains(it.first) }
                if (hit != null) site[hit.second] = (site[hit.second] ?: 0L) + len else shared += len
            }
        }
        visit(dataDir)
        return Triple(site, thumbs, shared)
    }

    private fun render(sessions: List<SessionEntity>) {
        list.removeAllViews()
        header(getString(R.string.sessions))
        sessions.forEach { s ->
            val (site, thumbs) = sizes[s.id] ?: (0L to 0L)
            val row = entry(R.drawable.ic_folder, s.name, fmt(site + thumbs))
            row.setOnClickListener { sessionActions(s) }
        }
        header(getString(R.string.storage_shared))
        val sharedRow = entry(R.drawable.ic_archive, getString(R.string.storage_cache_app), fmt(sharedBytes))
        sharedRow.setOnClickListener { confirmClearCache() }

        val grand = sizes.values.sumOf { it.first + it.second } + sharedBytes
        total.text = getString(R.string.storage_total, fmt(grand))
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

    private fun entry(icon: Int, title: String, size: String): LinearLayout {
        val row = layoutInflater.inflate(R.layout.item_storage_entry, list, false) as LinearLayout
        row.findViewById<ImageView>(R.id.entryIcon).setImageResource(icon)
        row.findViewById<TextView>(R.id.entryTitle).text = title
        row.findViewById<TextView>(R.id.entrySize).text = size
        list.addView(row)
        return row
    }

    private fun sessionActions(s: SessionEntity) {
        val items = arrayOf(
            getString(R.string.editor_rename),
            getString(R.string.storage_clear_site_data),
            getString(R.string.storage_delete_thumbs)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(s.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> SessionEditDialog.show(this, s) { name, color, _ ->
                        lifecycleScope.launch { core.sessions.update(s.id, name, color); load() }
                    }
                    1 -> confirmClearSiteData(s)
                    2 -> confirmDeleteThumbs(s)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClearSiteData(s: SessionEntity) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storage_clear_site_data)
            .setMessage(R.string.storage_clear_site_data_confirm)
            .setPositiveButton(R.string.clear) { _, _ ->
                lifecycleScope.launch {
                    core.sessions.clearData(s.id, cookies = true, storage = true, cache = false, history = false)
                    Toast.makeText(this@StorageActivity, R.string.session_data_cleared, Toast.LENGTH_SHORT).show()
                    load()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteThumbs(s: SessionEntity) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storage_delete_thumbs)
            .setMessage(R.string.storage_delete_thumbs_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                // ThumbnailStore.delete queues onto its own executor - safe to call here.
                core.tabs.allTabsFor(s.id).forEach { ThumbnailStore.delete(it.id) }
                load()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClearCache() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storage_cache_app)
            .setMessage(R.string.storage_clear_cache_confirm)
            .setPositiveButton(R.string.clear) { _, _ ->
                core.engine.clearCaches()
                load()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun fmt(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private companion object {
        /** Same derivation as GeckoView's StorageController.createSafeSessionContextId ("gvctx%x"). */
        fun gvctx(contextId: String): String = "gvctx" + BigInteger(contextId.toByteArray()).toString(16)
    }
}
