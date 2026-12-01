package nl.tippie.phpserver.core.server

import java.io.File

/** What a request for "/" will find in the document root. */
data class DocumentRootStatus(
    val path: String,
    val exists: Boolean,
    val readable: Boolean,
    /** The index file a web server will serve for "/", or null (→ 404 at the site root). */
    val index: String?,
    val entryCount: Int,
) {
    val missingIndex: Boolean get() = exists && readable && index == null
}

object DocumentRoots {
    /** Same order as DirectoryIndex / index / index-file.names in the generated configs. */
    val INDEX_NAMES = listOf("index.php", "index.html", "index.htm")

    fun inspect(path: String): DocumentRootStatus {
        val root = File(path)
        val entries = root.list()
        return DocumentRootStatus(
            path = path,
            exists = root.isDirectory,
            readable = entries != null,
            index = INDEX_NAMES.firstOrNull { File(root, it).isFile },
            entryCount = entries?.size ?: 0,
        )
    }

    /**
     * Creates a missing document root (with the starter page, like a server start
     * would). Returns false when it cannot be created, e.g. shared storage without
     * "All files access". Existing folders are never modified.
     */
    fun ensureExists(path: String): Boolean {
        val root = File(path)
        if (root.isDirectory) return true
        if (!root.mkdirs()) return false
        runCatching { DefaultSite.write(root) }
        return true
    }

    /**
     * Writes the starter index.php. Refuses when any index file already exists:
     * user files are never overwritten.
     */
    fun createStarterPage(path: String): Result<File> = runCatching {
        val root = File(path)
        check(root.isDirectory || root.mkdirs()) { "Cannot create $path" }
        INDEX_NAMES.firstOrNull { File(root, it).exists() }?.let { error("$it already exists") }
        DefaultSite.write(root)
        File(root, "index.php")
    }
}
