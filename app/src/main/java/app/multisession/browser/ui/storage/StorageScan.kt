package app.multisession.browser.ui.storage

import kotlinx.coroutines.ensureActive
import java.io.File
import java.math.BigInteger
import kotlin.coroutines.coroutineContext

/**
 * v2.3.2-beta-5: shared disk-walk helpers for the storage screens.
 *
 * A session's Gecko data lives in origin directories named `origin^...geckoViewUserContextId=gvctx<hex>`
 * (OriginAttributes::CreateSuffix prefixes `^`, URLParams serialises key=value; QuotaManager appends
 * the suffix to the origin dir - dom/quota/PrincipalUtils.cpp). So: marker in path = this session's
 * file, and the last path segment carrying the marker IS the session's copy of that origin.
 */
object StorageScan {

    data class Entry(val path: String, val size: Long)

    /** Same derivation as GeckoView's StorageController.createSafeSessionContextId ("gvctx%x"). */
    fun gvctx(contextId: String): String = "gvctx" + BigInteger(contextId.toByteArray()).toString(16)

    /** Recursive walk of [root] - runs on the caller's IO context, cancellable per directory. */
    suspend fun scan(root: File): List<Entry> {
        val ctx = coroutineContext
        val out = mutableListOf<Entry>()
        fun visit(f: File) {
            ctx.ensureActive()   // rotated/destroyed activity stops the walk at the next dir
            if (f.isDirectory) { f.listFiles()?.forEach { visit(it) }; return }
            out += Entry(f.absolutePath, f.length())
        }
        visit(root)
        return out
    }

    /** Last path segment carrying [marker] = the origin dir for that session; null if none. */
    fun originSegment(path: String, marker: String): String? =
        path.split('/').lastOrNull { it.contains(marker) }

    /** Full dir path of that origin dir, derived from any file inside it. */
    fun originDirPath(path: String, segment: String): String =
        path.substring(0, path.lastIndexOf(segment) + segment.length)

    /** `https+++example.com^...` -> `https://example.com`. */
    fun prettyOrigin(segment: String): String =
        segment.substringBefore('^').replace("+++", "://").replace("+", "/")
}
