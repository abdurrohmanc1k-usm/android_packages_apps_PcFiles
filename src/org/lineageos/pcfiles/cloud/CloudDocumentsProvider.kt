package org.lineageos.pcfiles.cloud

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import org.lineageos.pcfiles.R
import org.lineageos.pcfiles.core.FileTypes
import org.lineageos.pcfiles.core.Paths
import org.lineageos.pcfiles.core.RemoteItem
import org.lineageos.pcfiles.core.ShareConnection
import org.lineageos.pcfiles.core.ShareStore
import org.lineageos.pcfiles.core.StoreFiles
import org.lineageos.pcfiles.services
import org.lineageos.pcfiles.shares.ShareStores

/**
 * The cloud accounts (Nextcloud, ownCloud, Google Drive) as roots of the system's file pickers. A document id is
 * "<connection id>:<path on the server>". Files are downloaded to the app's cache when opened and uploaded when
 * the app that wrote them closes them. Not open to apps: the system's picker (MANAGE_DOCUMENTS) is the client.
 */
class CloudDocumentsProvider : DocumentsProvider() {
    private val stores = ConcurrentHashMap<String, ShareStore>()
    private val uploader by lazy { Handler(HandlerThread("pcfiles-cloud-upload").apply { start() }.looper) }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<String>?): Cursor {
        val cursor = MatrixCursor(projection ?: ROOT_COLUMNS)
        connections().forEach { connection ->
            cursor.newRow()
                .add(Root.COLUMN_ROOT_ID, connection.id)
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD)
                .add(Root.COLUMN_ICON, R.drawable.ic_launcher_foreground)
                .add(Root.COLUMN_TITLE, connection.name)
                .add(Root.COLUMN_SUMMARY, connection.user)
                .add(Root.COLUMN_DOCUMENT_ID, documentId(connection.id, "/"))
                .add(Root.COLUMN_MIME_TYPES, "*/*")
        }
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor = guarded {
        val (connection, path) = parse(documentId)
        val item = withStore(connection) { it.stat(path) } ?: throw FileNotFoundException(documentId)
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).also { addRow(it, connection.id, path, item) }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<String>?, sortOrder: String?): Cursor = guarded {
        val (connection, path) = parse(parentDocumentId)
        val items = withStore(connection) { it.list(path) }
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).also { cursor ->
            items.forEach { addRow(cursor, connection.id, Paths.child(path, it.name), it) }
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val (parentConnection, parentPath) = parse(parentDocumentId)
        val (connection, path) = parse(documentId)
        return parentConnection.id == connection.id && Paths.isInside(path, parentPath)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val (connection, path) = parse(documentId)
        val file = guarded { prepareFile(connection, path, mode) }
        val parsed = ParcelFileDescriptor.parseMode(mode)
        if (!isWriting(mode)) return ParcelFileDescriptor.open(file, parsed)
        return ParcelFileDescriptor.open(file, parsed, uploader) { error ->
            if (error == null) runCatching { withStore(connection) { it.write(path, file) } }
            file.delete()
        }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String = guarded {
        val (connection, parentPath) = parse(parentDocumentId)
        val path = Paths.child(parentPath, displayName)
        if (mimeType == Document.MIME_TYPE_DIR) withStore(connection) { it.makeDirectory(path) } else createEmptyFile(connection, path)
        documentId(connection.id, path)
    }

    override fun deleteDocument(documentId: String) = guarded {
        val (connection, path) = parse(documentId)
        withStore(connection) { store -> store.delete(path, store.stat(path)?.isDirectory == true) }
    }

    override fun renameDocument(documentId: String, displayName: String): String = guarded {
        val (connection, path) = parse(documentId)
        val target = Paths.child(Paths.parent(path) ?: "/", displayName)
        withStore(connection) { it.rename(path, target) }
        documentId(connection.id, target)
    }

    private fun createEmptyFile(connection: ShareConnection, path: String) {
        val empty = File.createTempFile("new", null, cacheFolder())
        try {
            withStore(connection) { it.write(path, empty) }
        } finally {
            empty.delete()
        }
    }

    /** The file an app reads or writes: the server's file downloaded to the cache, or an empty one for a new write. */
    private fun prepareFile(connection: ShareConnection, path: String, mode: String): File {
        val item = withStore(connection) { it.stat(path) }
        val file = File(cacheFolder(), "${connection.id}-${path.hashCode()}-${System.nanoTime()}")
        if (item != null && !isTruncating(mode)) withStore(connection) { StoreFiles.download(it, path, item.size, file) }
        return file
    }

    private fun addRow(cursor: MatrixCursor, connectionId: String, path: String, item: RemoteItem) {
        val flags = if (item.isDirectory) FLAGS_FOLDER else FLAGS_FILE
        cursor.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, documentId(connectionId, path))
            .add(Document.COLUMN_DISPLAY_NAME, item.name)
            .add(Document.COLUMN_SIZE, item.size)
            .add(Document.COLUMN_LAST_MODIFIED, item.modified)
            .add(Document.COLUMN_FLAGS, flags)
            .add(Document.COLUMN_MIME_TYPE, if (item.isDirectory) Document.MIME_TYPE_DIR else FileTypes.mimeFor(item.name))
    }

    private fun connections(): List<ShareConnection> =
        context!!.services.shares.repository.connections.value.filter { it.protocol.isCloud }

    private fun parse(documentId: String): Pair<ShareConnection, String> {
        val id = documentId.substringBefore(':')
        val connection = connections().firstOrNull { it.id == id } ?: throw FileNotFoundException(documentId)
        return connection to Paths.normalize(documentId.substringAfter(':', "/"))
    }

    private fun documentId(connectionId: String, path: String) = "$connectionId:$path"

    /** One open store per account; one that failed is dropped, and the next call opens a new one. */
    private fun <T> withStore(connection: ShareConnection, action: (ShareStore) -> T): T {
        val repository = context!!.services.shares.repository
        val store = stores.getOrPut(connection.id) { ShareStores.open(connection, repository.password(connection.id), repository) }
        try {
            return action(store)
        } catch (error: FileNotFoundException) {
            throw error
        } catch (error: IOException) {
            stores.remove(connection.id)?.close()
            throw error
        }
    }

    /** Binder carries a few kinds of exception; a failed server call goes to the app as an IllegalStateException. */
    private fun <T> guarded(action: () -> T): T {
        try {
            return action()
        } catch (error: FileNotFoundException) {
            throw error
        } catch (error: IOException) {
            throw IllegalStateException(error.message, error)
        }
    }

    private fun cacheFolder(): File = File(context!!.cacheDir, "cloud").apply {
        mkdirs()
        listFiles().orEmpty().filter { System.currentTimeMillis() - it.lastModified() > KEEP_MS }.forEach { it.delete() }
    }

    private fun isWriting(mode: String) = mode.any { it == 'w' }

    private fun isTruncating(mode: String) = mode.contains('t') || mode == "w"

    companion object {
        const val AUTHORITY = "org.lineageos.pcfiles.cloud"
        private const val KEEP_MS = 24 * 60 * 60 * 1000L
        private const val FLAGS_FILE = Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        private const val FLAGS_FOLDER = Document.FLAG_DIR_SUPPORTS_CREATE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID, Root.COLUMN_MIME_TYPES,
        )
        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS, Document.COLUMN_MIME_TYPE,
        )
    }
}
