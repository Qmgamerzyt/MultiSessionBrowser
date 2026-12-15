package app.multisession.browser.ui.storage

import kotlinx.coroutines.ensureActive
import java.io.File
import java.math.BigInteger
import java.util.Locale

/**
 * v2.3.2-beta-5: shared disk-walk helpers for the storage screens.
 *
 * A session's Gecko data lives in origin directories named `origin^...geckoViewUserContextId=gvctx<hex>`
 * (OriginAttributes::CreateSuffix prefixes `^`, URLParams serialises key=value; QuotaManager appends
 * the suffix to the origin dir - dom/quota/PrincipalUtils.cpp). So: marker in path = this session's
 * file, and the outermost DIRECTORY segment carrying the marker IS the session's copy of that origin.
 *
 * The same origin name can exist in several quota repos (storage/default, /permanent, /temporary)
 * and under partitioned-suffix variants - callers must keep every real dir, not just one sample.
 */
object StorageScan {

    data class Entry(val path: String, val size: Long)

    /** Same derivation as GeckoView's StorageController.createSafeSessionContextId ("gvctx%x"). */
    fun gvctx(contextId: String): String = "gvctx" + BigInteger(contextId.toByteArray()).toString(16)

    /** Recursive walk of [root] - runs on the caller's IO context, cancellable per directory. */
    suspend fun scan(root: File): List<Entry> {
        val ctx = kotlinx.coroutines.currentCoroutineContext()
        val out = mutableListOf<Entry>()
        fun visit(f: File) {
            ctx.ensureActive()   // rotated/destroyed activity stops the walk at the next dir
            if (f.isDirectory) { f.listFiles()?.forEach { visit(it) }; return }
            out += Entry(f.absolutePath, f.length())
        }
        visit(root)
        return out
    }

    /**
     * Outermost DIRECTORY segment carrying [marker] = the origin dir. dropLast(1) skips the leaf's
     * own name (a file named like the marker is not a dir), firstOrNull picks the outermost in case
     * a page-chosen IndexedDB/Cache-API name repeats the marker deeper.
     */
    fun originSegment(path: String, marker: String): String? =
        path.split('/').dropLast(1).firstOrNull { it.contains(marker) }

    /**
     * Full dir path of that origin dir, derived from any file inside it. FIRST occurrence, not
     * last: an inner dir repeating the segment must not truncate the delete down to a subdir.
     */
    fun originDirPath(path: String, segment: String): String =
        path.substring(0, path.indexOf(segment) + segment.length)

    /**
     * `https+++example.com+8443^...` -> `https://example.com:8443`.
     * QuotaManager replaces `:` and `/` (file-illegal chars) with `+`
     * (SanitizationUtils.cpp MakeSanitizedOriginCString), origins carry no path - so after
     * `+++`->`://` a remaining `+` is a colon. file:// origins render imperfectly (ledgered).
     */
    fun prettyOrigin(segment: String): String =
        segment.substringBefore('^').replace("+++", "://").replace("+", ":")

    /** Byte sizes as KB/MB/GB - shared by both storage screens. */
    fun fmt(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
