package website.sung.mangossh.session

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract

/** Signals that a Storage Access Framework document could not be read or created. */
class LocalDocumentException(cause: Throwable? = null) : Exception(cause)

/** Opening the approved SAF target for writing failed; never exposes provider text to the UI. */
internal class LocalDocumentWriteException(cause: Throwable? = null) : Exception(cause)

/** One child of a Storage Access Framework directory. */
internal data class LocalDocument(
    val documentUri: Uri,
    val name: String,
    val mimeType: String,
    val isDirectory: Boolean,
    val sizeBytes: Long?,
    val modifiedEpochMillis: Long? = null,
)

/** One local file discovered while enumerating a picked directory tree. */
internal data class LocalTreeEntry(
    val relativePath: String,
    val documentUri: Uri,
    val sizeBytes: Long?,
    val modifiedEpochMillis: Long? = null,
)

/**
 * Result of enumerating a picked local directory before uploading it.
 *
 * [directories] lists parents before children so the remote tree can be created
 * in order. [truncated] means the walk hit its entry or depth cap.
 */
internal data class LocalTreeWalk(
    val name: String,
    val directories: List<String>,
    val files: List<LocalTreeEntry>,
    val totalBytes: Long,
    val truncated: Boolean = false,
) {
    /** Unknown provider sizes must not be presented as a complete byte total. */
    val knownTotalBytes: Long? get() = totalBytes.takeIf { files.all { file -> file.sizeBytes != null && file.sizeBytes >= 0 } }
}

/**
 * Directory-tree operations over the Storage Access Framework.
 *
 * A directory transfer needs to create nested documents and enumerate a picked
 * tree, which the single-document contracts used elsewhere cannot express. Only
 * framework `DocumentsContract` calls are used, so no extra dependency is
 * needed. Document names and paths are user data: they are never logged.
 *
 * Every function blocks on a content provider and must be called off the main
 * dispatcher.
 */
internal object LocalDocumentTree {

    /** Remembers only the directories used by this transfer. File lookups always query the provider. */
    class Targets(
        private val resolver: ContentResolver,
        private val treeUri: Uri,
        private val control: TransferControl? = null,
    ) {
        private val directories = mutableMapOf<Pair<Uri, String>, Uri>()

        /** Reuses a matching directory and retains the provider's actual URI. */
        fun directory(parent: Uri, name: String): Uri = directories.getOrPut(parent to name) {
            val existing = findChild(resolver, treeUri, parent, name, control)
            if (existing == null) createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
            else existing.also { if (!it.isDirectory) throw LocalDocumentException() }.documentUri
        }

        /** Queries without creating, so conflict decisions describe the user's original files. */
        fun findFile(parent: Uri, name: String): Uri? = findChild(resolver, treeUri, parent, name, control)
            ?.also { if (it.isDirectory) throw LocalDocumentException() }
            ?.documentUri

        /** Only used after staging and approval; never reuses an unexpectedly created target. */
        fun createFile(parent: Uri, name: String, mimeType: String): Uri {
            if (findChild(resolver, treeUri, parent, name, control) != null) throw SourceChangedException()
            return createDocument(resolver, parent, mimeType, name)
        }
    }

    /** Returns the document that a tree URI granted by the picker points at. */
    fun rootOf(treeUri: Uri): Uri = try {
        DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
    } catch (error: IllegalArgumentException) {
        throw LocalDocumentException(error)
    }

    /** A provider query has its own deadline and is also cancelled with its parent transfer. */
    fun <T> queryDocument(resolver: ContentResolver, uri: Uri, columns: Array<String>,
        parent: TransferControl? = null, read: (android.database.Cursor) -> T): T = BlockingOperation(15_000).use { operation ->
        parent?.ownLocal(operation)
        val signal = android.os.CancellationSignal()
        val cancellation = java.io.Closeable { signal.cancel() }
        try {
            operation.ownLocal(cancellation)
            operation.localIo {
                val cursor = resolver.query(uri, columns, null, null, null, signal) ?: throw LocalDocumentException()
                operation.ownLocal(cursor)
                try { read(cursor) } finally { operation.releaseLocal(cursor) }
            }
        } finally {
            try { operation.releaseLocal(cancellation) } finally { parent?.releaseLocal(operation) }
        }
    }

    /** Returns the display name of [documentUri], or null when the provider omits it. */
    fun displayName(resolver: ContentResolver, documentUri: Uri): String? = runCatching {
        queryDocument(resolver, documentUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)) {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    /** Lists the children of a directory document inside [treeUri]. */
    fun listChildren(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocumentUri: Uri,
        maxEntries: Int = MAX_TRANSFER_TREE_ENTRIES + 1,
        control: TransferControl? = null,
    ): List<LocalDocument> = queryChildren(resolver, treeUri, parentDocumentUri, control) { cursor, operation ->
        buildList {
            while (size < maxEntries && cursor.moveToNext()) {
                if (!operation.shouldContinue()) throw java.io.InterruptedIOException()
                add(cursor.readChild(treeUri))
            }
        }
    }

    /** Accepts arbitrarily large targets while retaining only the requested document. */
    private fun findChild(
        resolver: ContentResolver,
        treeUri: Uri,
        parent: Uri,
        name: String,
        control: TransferControl?,
    ): LocalDocument? = queryChildren(resolver, treeUri, parent, control, name) { cursor, operation ->
        var match: LocalDocument? = null
        while (cursor.moveToNext()) {
            if (!operation.shouldContinue()) throw java.io.InterruptedIOException()
            if (cursor.getString(1) == name) {
                val child = cursor.readChild(treeUri)
                if (match != null && match.documentUri != child.documentUri) throw SourceChangedException()
                match = child
            }
            operation.progressed()
        }
        // A cloud provider can return a partial listing while it is loading more children.
        val extras = cursor.extras
        if (extras.getBoolean(DocumentsContract.EXTRA_LOADING) || extras.getString(DocumentsContract.EXTRA_ERROR) != null) {
            throw LocalDocumentException()
        }
        match
    }

    private fun android.database.Cursor.readChild(treeUri: Uri): LocalDocument {
        val documentId = getString(0) ?: throw LocalDocumentException()
        val name = getString(1) ?: throw LocalDocumentException()
        val mimeType = getString(2).orEmpty()
        return LocalDocument(
            documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId),
            name = name,
            mimeType = mimeType,
            isDirectory = mimeType == DocumentsContract.Document.MIME_TYPE_DIR,
            sizeBytes = if (isNull(3)) null else getLong(3),
            modifiedEpochMillis = if (isNull(4)) null else getLong(4).takeIf { it > 0 },
        )
    }

    private fun <T> queryChildren(
        resolver: ContentResolver,
        treeUri: Uri,
        parent: Uri,
        control: TransferControl?,
        name: String? = null,
        read: (android.database.Cursor, TransferControl) -> T,
    ): T {
        if (control == null) return BlockingOperation(15_000).use { queryChildren(resolver, treeUri, parent, it, name, read) }
        if (!control.shouldContinue()) throw java.io.InterruptedIOException()
        val cancellation = android.os.CancellationSignal()
        val cancelQuery = java.io.Closeable { cancellation.cancel() }
        control.ownLocal(cancelQuery)
        try {
            val childrenUri = try {
                DocumentsContract.buildChildDocumentsUriUsingTree(
                    treeUri,
                    DocumentsContract.getDocumentId(parent),
                )
            } catch (error: IllegalArgumentException) {
                throw LocalDocumentException(error)
            }
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            val cursor = try {
                if (name == null) resolver.query(childrenUri, projection, null, null, null, cancellation)
                else try {
                    resolver.query(childrenUri, projection, "${DocumentsContract.Document.COLUMN_DISPLAY_NAME} = ?",
                        arrayOf(name), null, cancellation)
                } catch (_: UnsupportedOperationException) {
                    resolver.query(childrenUri, projection, null, null, null, cancellation)
                } catch (_: IllegalArgumentException) {
                    resolver.query(childrenUri, projection, null, null, null, cancellation)
                }
            } catch (error: Exception) {
                if (!control.shouldContinue() || error is android.os.OperationCanceledException) {
                    throw java.io.InterruptedIOException()
                }
                throw LocalDocumentException(error)
            } ?: throw LocalDocumentException()
            return cursor.use { read(it, control) }
        } finally {
            control.releaseLocal(cancelQuery)
        }
    }

    /**
     * Returns the directory named [name] under [parentDocumentUri], creating it
     * when it is missing.
     *
     * An existing directory is reused rather than duplicated, so re-running a
     * folder download merges into the tree the user already has instead of
     * producing `name (1)` copies.
     */
    fun createDirectory(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocumentUri: Uri,
        name: String,
    ): Uri {
        listChildren(resolver, treeUri, parentDocumentUri)
            .firstOrNull { it.isDirectory && it.name == name }
            ?.let { return it.documentUri }
        return createDocument(
            resolver = resolver,
            parentDocumentUri = parentDocumentUri,
            mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
            name = name,
        )
    }

    /**
     * Returns a writable document named [name] under [parentDocumentUri].
     *
     * An existing file of the same name is reused so a retried transfer
     * overwrites it instead of accumulating renamed copies.
     */
    fun createFile(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocumentUri: Uri,
        mimeType: String,
        name: String,
    ): Uri {
        listChildren(resolver, treeUri, parentDocumentUri)
            .firstOrNull { !it.isDirectory && it.name == name }
            ?.let { return it.documentUri }
        return createDocument(
            resolver = resolver,
            parentDocumentUri = parentDocumentUri,
            mimeType = mimeType,
            name = name,
        )
    }

    /**
     * Enumerates the tree under [treeUri] breadth-first for a folder upload.
     *
     * The walk stops at [maxEntries] and [maxDepth] and reports that as
     * truncation rather than uploading a partial tree silently.
     */
    fun walk(
        resolver: ContentResolver,
        treeUri: Uri,
        maxEntries: Int,
        maxDepth: Int,
        parentControl: TransferControl? = null,
    ): LocalTreeWalk = BlockingOperation(60_000).use { control ->
        parentControl?.ownLocal(control)
        try { scan(resolver, treeUri, maxEntries, maxDepth, control) }
        finally { parentControl?.releaseLocal(control) }
    }

    private fun scan(resolver: ContentResolver, treeUri: Uri, maxEntries: Int, maxDepth: Int, control: TransferControl): LocalTreeWalk {
        val root = rootOf(treeUri)
        val directories = mutableListOf<String>()
        val files = mutableListOf<LocalTreeEntry>()
        var totalBytes = 0L
        var truncated = false
        val pending = ArrayDeque<Triple<Uri, String, Int>>()
        pending.addLast(Triple(root, "", 0))
        var visited = 0
        traversal@ while (pending.isNotEmpty()) {
            if (!control.shouldContinue()) throw java.io.InterruptedIOException()
            val (documentUri, prefix, depth) = pending.removeFirst()
            for (child in listChildren(resolver, treeUri, documentUri, maxEntries - visited + 1, control)) {
                if (++visited > maxEntries) { truncated = true; break@traversal }
                // Validate before joining, so a provider name containing a slash cannot
                // masquerade as several individually valid manifest components.
                if (runCatching { RemoteFilePaths.requireSafeRemoteName(child.name) }.isFailure)
                    throw RemoteOperationException(RemoteOperationFailure.INVALID_NAME)
                val relative = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDirectory) {
                    if (depth + 1 > maxDepth) {
                        truncated = true
                        break@traversal
                    }
                    directories += relative
                    pending.addLast(Triple(child.documentUri, relative, depth + 1))
                } else {
                    if (files.size >= maxEntries) {
                        truncated = true
                        break@traversal
                    }
                    files += LocalTreeEntry(
                        relativePath = relative,
                        documentUri = child.documentUri,
                        sizeBytes = child.sizeBytes,
                        modifiedEpochMillis = child.modifiedEpochMillis,
                    )
                    totalBytes += child.sizeBytes ?: 0L
                }
            }
        }
        return LocalTreeWalk(
            name = displayName(resolver, root).orEmpty(),
            directories = directories,
            files = files,
            totalBytes = totalBytes,
            truncated = truncated,
        )
    }

    private fun createDocument(
        resolver: ContentResolver,
        parentDocumentUri: Uri,
        mimeType: String,
        name: String,
    ): Uri = try {
        DocumentsContract.createDocument(resolver, parentDocumentUri, mimeType, name)
            ?: throw LocalDocumentException()
    } catch (error: LocalDocumentException) {
        throw error
    } catch (error: Exception) {
        throw LocalDocumentException(error)
    }
}
