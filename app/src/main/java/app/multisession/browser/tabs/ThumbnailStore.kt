package app.multisession.browser.tabs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.multisession.browser.core.AppLog
import java.io.File

/**
 * Bounded on-disk store for tab preview thumbnails (JPEG, <=360 px wide, q65) and favicons
 * (48 px PNG) so the tab grid keeps real previews across restarts (v2.3.0-beta-1).
 *
 * Files live in `filesDir/thumbs/`: `<tabId>.jpg` and `<tabId>.fav.png`. Total size is capped at
 * [MAX_BYTES]; the oldest files by mtime are deleted first (a card falls back to the placeholder).
 * Private (incognito) tabs are never written: callers pass `persist = false`, which no-ops before
 * any I/O. A tab id's file survives swipe-close so Undo can [copy] it onto the reopened tab;
 * permanent removal is [delete].
 *
 * Every function performs file I/O - call from `Dispatchers.IO`/`Default`, never the main thread.
 * All failure paths log through [AppLog]; nothing is swallowed silently.
 *
 * v2.3.0-beta-1
 */
object ThumbnailStore {

    private const val TAG = "ThumbStore"
    private const val MAX_BYTES = 8L * 1024 * 1024
    private const val JPEG_QUALITY = 65
    private const val THUMB_EXT = ".jpg"
    private const val FAV_EXT = ".fav.png"

    @Volatile
    private var dir: File? = null

    /** Called once from BrowserCore.init. */
    fun init(context: Context) {
        dir = File(context.filesDir, "thumbs").apply { mkdirs() }
    }

    /** JPEG-encodes [bmp] (already <=360 px) atomically, then prunes the budget. No-op when [persist] is false. */
    fun save(tabId: String, bmp: Bitmap, persist: Boolean) {
        if (!persist) return
        val d = dir ?: return
        write(d, File(d, tabId + THUMB_EXT + ".tmp"), File(d, tabId + THUMB_EXT)) { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        }
        prune(d)
    }

    /** PNG-encodes a 48 px favicon. No-op when [persist] is false. */
    fun saveFavicon(tabId: String, bmp: Bitmap, persist: Boolean) {
        if (!persist) return
        val d = dir ?: return
        write(d, File(d, tabId + FAV_EXT + ".tmp"), File(d, tabId + FAV_EXT)) { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    /** Decoded preview, or null when absent/corrupt (a corrupt file is deleted and logged). */
    fun load(tabId: String): Bitmap? = decode(File(dir ?: return null, tabId + THUMB_EXT))

    /** Decoded favicon, or null when absent/corrupt. */
    fun loadFavicon(tabId: String): Bitmap? = decode(File(dir ?: return null, tabId + FAV_EXT))

    /** Copies thumb + favicon from one tab id to another (close -> Undo / workspace restore mint new ids). */
    fun copy(fromTabId: String, toTabId: String) {
        if (fromTabId == toTabId) return
        val d = dir ?: return
        try {
            File(d, fromTabId + THUMB_EXT).takeIf { it.exists() }?.copyTo(File(d, toTabId + THUMB_EXT), overwrite = true)
            File(d, fromTabId + FAV_EXT).takeIf { it.exists() }?.copyTo(File(d, toTabId + FAV_EXT), overwrite = true)
        } catch (t: Throwable) {
            AppLog.w(TAG, "copy failed $fromTabId -> $toTabId", t)
        }
    }

    /** Removes both files of a tab id (permanent close trim, session destroy, budget). */
    fun delete(tabId: String) {
        val d = dir ?: return
        try {
            File(d, tabId + THUMB_EXT).delete()
            File(d, tabId + FAV_EXT).delete()
        } catch (t: Throwable) {
            AppLog.w(TAG, "delete failed $tabId", t)
        }
    }

    // ------------------------------------------------------------------ internals

    /** Temp file + rename, so a killed write never leaves a half-decoded preview. */
    private fun write(d: File, tmp: File, target: File, encode: (java.io.OutputStream) -> Boolean) {
        try {
            tmp.outputStream().use { out ->
                if (!encode(out)) { AppLog.w(TAG, "encode failed for ${target.name}"); tmp.delete(); return }
            }
            if (!tmp.renameTo(target)) { AppLog.w(TAG, "rename failed for ${target.name}"); tmp.delete() }
        } catch (t: Throwable) {
            AppLog.w(TAG, "write failed for ${target.name}", t)
            tmp.delete()
        }
    }

    private fun decode(f: File): Bitmap? {
        if (!f.exists()) return null
        return try {
            val bmp = BitmapFactory.decodeFile(f.absolutePath)
            if (bmp == null) { AppLog.w(TAG, "corrupt file removed: ${f.name}"); f.delete() }
            bmp
        } catch (t: Throwable) {
            AppLog.w(TAG, "load failed for ${f.name}", t)
            f.delete()
            null
        }
    }

    /** Keeps total size at or below [MAX_BYTES], deleting the oldest files first. */
    private fun prune(d: File) {
        try {
            val files = d.listFiles { f -> f.isFile && (f.name.endsWith(THUMB_EXT) || f.name.endsWith(FAV_EXT)) } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= MAX_BYTES) break
                val len = f.length()
                if (f.delete()) total -= len else AppLog.w(TAG, "prune delete failed: ${f.name}")
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "prune failed", t)
        }
    }
}
