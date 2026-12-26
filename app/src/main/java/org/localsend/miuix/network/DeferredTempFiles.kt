package org.localsend.miuix.network

import java.io.File
import java.io.IOException
import java.util.UUID

/** Deferred SAF uploads are staged in durable app-private storage, never in the user tree or evictable cache. */
internal class DeferredStagingStore(
    appFilesDirectory: File,
) {
    val directory: File = File(appFilesDirectory, DIRECTORY_NAME)
    private var startupSweepAttempted = false

    fun create(): File {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create private transfer staging directory")
        }
        repeat(CREATE_ATTEMPTS) {
            val candidate = File(directory, DeferredTempNames.of())
            if (candidate.createNewFile()) return candidate
        }
        throw IOException("Cannot allocate private transfer staging file")
    }

    fun owns(file: File): Boolean {
        val stagingPath = runCatching { directory.canonicalFile }.getOrNull() ?: return false
        val filePath = runCatching { file.canonicalFile }.getOrNull() ?: return false
        return filePath.parentFile == stagingPath && DeferredTempNames.isTempFile(file.name)
    }

    fun delete(file: File): Boolean = owns(file) && file.delete()

    /** Clean files left by a previous process at most once; later server restarts may have live commits. */
    @Synchronized
    fun sweep(): Int {
        if (startupSweepAttempted) return 0
        startupSweepAttempted = true
        if (!directory.isDirectory) return 0
        return TempFileSweeper().sweep(FileSweepNode(directory))
    }

    private class FileSweepNode(
        private val file: File,
    ) : SweepNode {
        override val name: String get() = file.name

        override val isDirectory: Boolean get() = file.isDirectory

        override fun children(): List<SweepNode> = file.listFiles()?.map(::FileSweepNode) ?: emptyList()

        override fun delete(): Boolean = file.delete()
    }

    companion object {
        const val DIRECTORY_NAME = "localsend-transfer-staging"
        private const val CREATE_ATTEMPTS = 4
    }
}

/** App-generated staged names contain only a local marker and UUID v4, never a peer-provided name. */
internal object DeferredTempNames {
    const val MARKER = ".localsend-miuix-tmp-"

    fun of(): String = "$MARKER${UUID.randomUUID()}"

    fun isTempFile(name: String?): Boolean {
        if (name == null || !name.startsWith(MARKER)) return false
        val token = name.substring(MARKER.length)
        val uuid = runCatching { UUID.fromString(token) }.getOrNull() ?: return false
        return uuid.toString() == token && uuid.version() == 4 && uuid.variant() == 2
    }
}

/** Directory traversal abstraction used to verify that cleanup stays within its private staging root. */
internal interface SweepNode {
    val name: String?
    val isDirectory: Boolean

    fun children(): List<SweepNode>

    fun delete(): Boolean
}

/** Bounded cleanup for app-generated staged files; it never deletes directories or the root. */
internal class TempFileSweeper(
    private val maxDepth: Int = DEFAULT_MAX_DEPTH,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    fun sweep(root: SweepNode): Int {
        var visited = 0
        var removed = 0
        val queue = java.util.ArrayDeque<Pair<SweepNode, Int>>()
        queue.add(root to 0)
        while (queue.isNotEmpty() && visited < maxEntries) {
            val (dir, depth) = queue.poll() ?: continue
            val children = runCatching { dir.children() }.getOrDefault(emptyList())
            for (child in children) {
                if (visited >= maxEntries) break
                visited++
                if (child.isDirectory) {
                    if (depth + 1 < maxDepth) queue.add(child to depth + 1)
                } else if (DeferredTempNames.isTempFile(child.name)) {
                    if (runCatching { child.delete() }.getOrDefault(false)) removed++
                }
            }
        }
        return removed
    }

    companion object {
        const val DEFAULT_MAX_DEPTH = 4
        const val DEFAULT_MAX_ENTRIES = 500
    }
}

/** Copy must succeed before the private staged file is removed. */
internal fun commitStagedCopy(
    copyToFinal: () -> Boolean,
    deleteStaged: () -> Unit,
): Boolean {
    if (!runCatching(copyToFinal).getOrDefault(false)) return false
    runCatching(deleteStaged)
    return true
}

/** Deletion is restricted to the URI owned by this transfer; logical-name matches are never targets. */
internal fun <T : Any> deleteOwnedUri(
    ownedUri: T?,
    delete: (T) -> Boolean,
): Boolean = ownedUri?.let { runCatching { delete(it) }.getOrDefault(false) } ?: false
