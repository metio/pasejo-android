// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject

/**
 * The list of store files as a JSON array in a file of the app's private
 * storage. It holds no secrets: document URIs and labels. The main thread
 * and the worker both read it, so every access holds the instance's lock.
 */
class JsonStoreFileList(private val file: File) : StoreFileList {
    private var cached: List<StoreFile>? = null

    @Synchronized
    override fun all(): List<StoreFile> = cached ?: load().also { cached = it }

    @Synchronized
    override fun add(file: StoreFile) = write(all().filter { it.id != file.id } + file)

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
            StoreFile(entry.getString("id"), entry.getString("uri"), entry.getString("label"))
        }
    }

    private fun write(files: List<StoreFile>) {
        val array = JSONArray()
        files.forEach { array.put(JSONObject().put("id", it.id).put("uri", it.uri).put("label", it.label)) }
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(array.toString())
        check(temporary.renameTo(file)) { "cannot replace ${file.name}" }
        cached = files
    }
}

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
}
