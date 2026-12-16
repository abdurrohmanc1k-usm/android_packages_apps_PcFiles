package org.lineageos.pcfiles.shares

import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import org.json.JSONObject
import org.lineageos.pcfiles.core.DriveQueries
import org.lineageos.pcfiles.core.Paths
import org.lineageos.pcfiles.core.RemoteItem
import org.lineageos.pcfiles.core.ShareException
import org.lineageos.pcfiles.core.ShareFailure
import org.lineageos.pcfiles.core.ShareStore

/**
 * Dropbox API v2 as a [ShareStore]. Paths are Dropbox's own ("" is the root); reads take a range, small files
 * upload in one request and big ones through an upload session in chunks, and Delete goes to Dropbox's deleted files.
 */
class DropboxStore private constructor(private val tokens: OAuthTokens) : ShareStore {
    private val api = HttpLink(API_HOST, 443, true) { "Bearer ${tokens.token()}" }
    private val content = HttpLink(CONTENT_HOST, 443, true) { "Bearer ${tokens.token()}" }

    @Synchronized
    override fun stat(path: String): RemoteItem? {
        if (Paths.normalize(path) == "/") return RemoteItem("/", true, 0, 0)
        val answer = rpc("/2/files/get_metadata", JSONObject().put("path", dropboxPath(path)))
        answer.use {
            if (it.status == CONFLICT) return null
            check(it, path)
            return toItem(json(it))
        }
    }

    @Synchronized
    override fun list(path: String): List<RemoteItem> {
        val items = ArrayList<RemoteItem>()
        var endpoint = "/2/files/list_folder"
        var body = JSONObject().put("path", dropboxPath(path)).put("limit", PAGE)
        do {
            val page = rpc(endpoint, body).use {
                if (it.status == CONFLICT) throw FileNotFoundException(path)
                check(it, path)
                json(it)
            }
            val entries = page.getJSONArray("entries")
            (0 until entries.length()).forEach { items += toItem(entries.getJSONObject(it)) }
            endpoint = "/2/files/list_folder/continue"
            body = JSONObject().put("cursor", page.optString("cursor"))
        } while (page.optBoolean("has_more"))
        return items
    }

    @Synchronized
    override fun makeDirectory(path: String) {
        rpc("/2/files/create_folder_v2", JSONObject().put("path", dropboxPath(path))).use { check(it, path) }
    }

    @Synchronized
    override fun delete(path: String, isDirectory: Boolean) {
        rpc("/2/files/delete_v2", JSONObject().put("path", dropboxPath(path))).use { check(it, path) }
    }

    @Synchronized
    override fun rename(from: String, to: String) {
        if (stat(to) != null) delete(to, isDirectory = false)
        rpc("/2/files/move_v2", JSONObject().put("from_path", dropboxPath(from)).put("to_path", dropboxPath(to))).use { check(it, from) }
    }

    @Synchronized
    override fun read(path: String, offset: Long, length: Int): ByteArray {
        val headers = mapOf("Dropbox-API-Arg" to arg(JSONObject().put("path", dropboxPath(path))), "Range" to "bytes=$offset-${offset + length - 1}", "Content-Type" to "application/octet-stream")
        send(content, "/2/files/download", headers, ByteArray(0)).use {
            if (it.status == RANGE_NOT_SATISFIABLE) return ByteArray(0)
            check(it, path)
            if (it.status != PARTIAL) it.body.skipFully(offset)
            return it.body.readNBytesCompat(length)
        }
    }

    @Synchronized
    override fun write(path: String, source: File) {
        val commit = JSONObject().put("path", dropboxPath(path)).put("mode", "overwrite").put("mute", true)
        FileInputStream(source).use { input ->
            val first = input.readNBytesCompat(CHUNK)
            if (first.size < CHUNK) {
                upload("/2/files/upload", commit, first, path)
                return
            }
            val session = upload("/2/files/upload_session/start", JSONObject().put("close", false), first, path)
            var offset = first.size.toLong()
            val id = session.getString("session_id")
            while (true) {
                val chunk = input.readNBytesCompat(CHUNK)
                val cursor = JSONObject().put("session_id", id).put("offset", offset)
                if (chunk.size < CHUNK) {
                    upload("/2/files/upload_session/finish", JSONObject().put("cursor", cursor).put("commit", commit), chunk, path)
                    return
                }
                upload("/2/files/upload_session/append_v2", JSONObject().put("cursor", cursor), chunk, path)
                offset += chunk.size
            }
        }
    }

    override fun close() = Unit

    private fun upload(endpoint: String, arg: JSONObject, bytes: ByteArray, path: String): JSONObject {
        val headers = mapOf("Dropbox-API-Arg" to arg(arg), "Content-Type" to "application/octet-stream")
        return send(content, endpoint, headers, bytes).use {
            check(it, path)
            json(it)
        }
    }

    private fun rpc(endpoint: String, body: JSONObject): HttpAnswer =
        send(api, endpoint, mapOf("Content-Type" to "application/json"), body.toString().toByteArray())

    /** One try again after a 401: the token had run out. */
    private fun send(link: HttpLink, endpoint: String, headers: Map<String, String>, body: ByteArray): HttpAnswer {
        val first = link.request("POST", endpoint, headers, body)
        if (first.status != UNAUTHORIZED) return first
        first.close()
        tokens.invalidate()
        return link.request("POST", endpoint, headers, body)
    }

    private fun dropboxPath(path: String): String = Paths.normalize(path).takeIf { it != "/" }.orEmpty()

    /** Header values are ASCII: other characters go as \\uXXXX. */
    private fun arg(value: JSONObject): String = buildString {
        value.toString().forEach { if (it.code < ASCII_LIMIT) append(it) else append("\\u%04x".format(it.code)) }
    }

    private fun json(answer: HttpAnswer): JSONObject {
        val bytes = answer.readBytes()
        return if (bytes.isEmpty()) JSONObject() else JSONObject(bytes.toString(Charsets.UTF_8))
    }

    private fun check(answer: HttpAnswer, path: String) {
        if (answer.status in 200..299) return
        throw when (answer.status) {
            CONFLICT -> FileNotFoundException(path)
            UNAUTHORIZED, FORBIDDEN -> ShareException(ShareFailure.DENIED)
            else -> IOException("HTTP ${answer.status}")
        }
    }

    private fun toItem(entry: JSONObject) = RemoteItem(
        entry.getString("name"), entry.optString(".tag") == "folder", entry.optLong("size"),
        DriveQueries.parseTime(entry.optString("server_modified")),
    )

    companion object {
        private const val API_HOST = "api.dropboxapi.com"
        private const val CONTENT_HOST = "content.dropboxapi.com"
        private const val PAGE = 2000
        private const val CHUNK = 8 * 1024 * 1024
        private const val ASCII_LIMIT = 0x7f
        private const val PARTIAL = 206
        private const val RANGE_NOT_SATISFIABLE = 416
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val CONFLICT = 409

        /** Checks the sign in before the share is mounted. */
        fun open(tokens: OAuthTokens): DropboxStore = DropboxStore(tokens).also {
            it.send(it.api, "/2/users/get_current_account", emptyMap(), ByteArray(0)).use { answer -> it.check(answer, "/") }
        }
    }
}
