// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject

/**
 * The list of store files as a JSON array in a file of the app's private
 * storage. It holds no secrets: document URIs, labels and names. The main thread
 * and the worker both read it, so every access holds the instance's lock.
 */
class JsonStoreFileList(private val file: File) : StoreFileList {
    private var cached: List<StoreFile>? = null

    @Synchronized
    override fun all(): List<StoreFile> = cached ?: load().also { cached = it }

    @Synchronized
    override fun add(file: StoreFile) = write(all().filter { it.id != file.id } + file)

    @Synchronized
    override fun remove(id: String) = write(all().filter { it.id != id })

    @Synchronized
    override fun clear() {
        this.file.delete()
        cached = emptyList()
    }

    private fun load(): List<StoreFile> {
        if (!file.exists()) return emptyList()
        val array = JSONArray(file.readText())
        return (0 until array.length()).map { index ->
            val entry = array.getJSONObject(index)
            val label = entry.getString("label")
            StoreFile(entry.getString("id"), entry.getString("uri"), label, entry.optString("name", label))
        }
    }

    private fun write(files: List<StoreFile>) {
        val array = JSONArray()
        files.forEach { array.put(JSONObject().put("id", it.id).put("uri", it.uri).put("label", it.label).put("name", it.name)) }
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(array.toString())
        check(temporary.renameTo(file)) { "cannot replace ${file.name}" }
        cached = files
    }
}

/** The provider of a document does not support deleting it, or refused the delete. */
class DocumentNotDeletedException(cause: Throwable? = null) : Exception(cause)

/** Reading and keeping the documents the person chose through the system's file picker. */
object Documents {
    /**
     * Keeps the access the picker granted across restarts: reading and
     * writing, or reading alone where the provider grants no writing.
     */
    fun keep(resolver: ContentResolver, uri: Uri) {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(uri, read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {
            resolver.takePersistableUriPermission(uri, read)
        }
    }

    /** The document's display name, or the last segment of its URI. */
    fun name(resolver: ContentResolver, uri: Uri): String =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()

    fun read(resolver: ContentResolver, uri: String): ByteArray =
        resolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() } ?: throw FileNotFoundException(uri)

    /**
     * Replaces the document's content in one stream opened with "wt", which
     * truncates it. Providers offer no atomic replace, so a sync app may see
     * a partial file while it is written.
     */
    fun write(resolver: ContentResolver, uri: String, bytes: ByteArray) =
        resolver.openOutputStream(Uri.parse(uri), "wt")?.use { it.write(bytes) } ?: throw FileNotFoundException(uri)

    /**
     * Deletes the document when its provider says it supports deleting it
     * and the delete succeeds; otherwise fails with
     * [DocumentNotDeletedException].
     */
    fun delete(resolver: ContentResolver, uri: String) {
        val document = Uri.parse(uri)
        val flags = resolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        } ?: 0
        if (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE == 0) throw DocumentNotDeletedException()
        val deleted = try {
            DocumentsContract.deleteDocument(resolver, document)
        } catch (error: Exception) {
            throw DocumentNotDeletedException(error)
        }
        if (!deleted) throw DocumentNotDeletedException()
    }

    /** Gives up the access [keep] took; a document whose access is gone already needs nothing. */
    fun release(resolver: ContentResolver, uri: String) {
        val held = resolver.persistedUriPermissions.firstOrNull { it.uri.toString() == uri } ?: return
        var flags = 0
        if (held.isReadPermission) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (held.isWritePermission) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        resolver.releasePersistableUriPermission(held.uri, flags)
    }
}

/** The store files' documents through the system's content resolver. */
class ResolverDocuments(private val resolver: ContentResolver) : StoreDocuments {
    override fun read(uri: String) = Documents.read(resolver, uri)
    override fun write(uri: String, bytes: ByteArray) = Documents.write(resolver, uri, bytes)
    override fun release(uri: String) = Documents.release(resolver, uri)
    override fun delete(uri: String) = Documents.delete(resolver, uri)
}
