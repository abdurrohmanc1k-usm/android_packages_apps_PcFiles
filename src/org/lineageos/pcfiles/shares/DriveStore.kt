package org.lineageos.pcfiles.shares

import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject
import org.lineageos.pcfiles.core.DriveQueries
import org.lineageos.pcfiles.core.Paths
import org.lineageos.pcfiles.core.RemoteItem
import org.lineageos.pcfiles.core.ShareException
import org.lineageos.pcfiles.core.ShareFailure
import org.lineageos.pcfiles.core.ShareStore

/**
 * Google Drive v3 as a [ShareStore]: paths are walked name by name from "My Drive" (Drive allows two items with one
 * name; the first one found wins), reads are ranges of the file, writes are resumable uploads, and Delete moves
 * to Drive's trash. Google Docs, Sheets and Slides have no bytes to read and are not listed.
 */
class DriveStore private constructor(private val tokens: DriveTokens) : ShareStore {
    private val link = HttpLink(HOST, PORT, true) { "Bearer ${tokens.token()}" }
    private val ids = HashMap<String, String>().apply { put("/", DriveQueries.ROOT_ID) }

    @Synchronized
    override fun stat(path: String): RemoteItem? {
        val id = resolve(path) ?: return null
        if (path == "/") return RemoteItem("/", true, 0, 0)
        return toItem(getJson("$FILES/${encode(id)}", "fields=$FIELDS"))
    }

    @Synchronized
    override fun list(path: String): List<RemoteItem> {
        val parent = resolve(path) ?: throw FileNotFoundException(path)
        val items = LinkedHashMap<String, RemoteItem>()
        var page: String? = null
        do {
            val query = "q=${encode(DriveQueries.children(parent))}&fields=nextPageToken,files($FIELDS)&pageSize=$PAGE_SIZE" +
                page?.let { "&pageToken=${encode(it)}" }.orEmpty()
            val json = getJson(FILES, query)
            json.getJSONArray("files").objects().filterNot { DriveQueries.isNativeDocument(it.optString("mimeType")) }.forEach { file ->
                val item = toItem(file)
                if (item.name in items) return@forEach
                items[item.name] = item
                ids[Paths.child(path, item.name)] = file.getString("id")
            }
            page = json.optString("nextPageToken").takeIf { it.isNotEmpty() }
        } while (page != null)
        return items.values.toList()
    }

    @Synchronized
    override fun makeDirectory(path: String) {
        val parent = resolve(Paths.parent(path) ?: "/") ?: throw FileNotFoundException(path)
        val body = JSONObject().put("name", Paths.name(path)).put("mimeType", DriveQueries.FOLDER_MIME).put("parents", JSONArray().put(parent))
        ids[path] = sendJson("POST", FILES, body, query = "fields=id").getString("id")
    }

    @Synchronized
    override fun delete(path: String, isDirectory: Boolean) {
        val id = resolve(path) ?: throw FileNotFoundException(path)
        sendJson("PATCH", "$FILES/${encode(id)}", JSONObject().put("trashed", true), query = "fields=id")
        forget(path)
    }

    @Synchronized
    override fun rename(from: String, to: String) {
        val id = resolve(from) ?: throw FileNotFoundException(from)
        val oldParent = resolve(Paths.parent(from) ?: "/") ?: throw FileNotFoundException(from)
        val newParent = resolve(Paths.parent(to) ?: "/") ?: throw FileNotFoundException(to)
        if (resolve(to) != null) delete(to, isDirectory = false)
        val moved = "addParents=${encode(newParent)}&removeParents=${encode(oldParent)}&fields=id"
        sendJson("PATCH", "$FILES/${encode(id)}", JSONObject().put("name", Paths.name(to)), query = moved)
        forget(from)
    }

    @Synchronized
    override fun read(path: String, offset: Long, length: Int): ByteArray {
        val id = resolve(path) ?: throw FileNotFoundException(path)
        val range = mapOf("Range" to "bytes=$offset-${offset + length - 1}")
        send("GET", "$FILES/${encode(id)}", range, query = "alt=media").use { answer ->
            if (answer.status == RANGE_NOT_SATISFIABLE) return ByteArray(0)
            check(answer, path)
            if (answer.status != PARTIAL) answer.body.skipFully(offset)
            return answer.body.readNBytesCompat(length)
        }
    }

    @Synchronized
    override fun write(path: String, source: File) {
        val existing = resolve(path)
        val parent = resolve(Paths.parent(path) ?: "/") ?: throw FileNotFoundException(path)
        val session = startUpload(existing, Paths.name(path), parent, source.length())
        FileInputStream(source).use { input ->
            val target = URI(session)
            val headers = mapOf("Content-Type" to "application/octet-stream")
            link.request("PUT", target.rawPath, headers, stream = input, streamLength = source.length(), query = target.rawQuery).use { answer ->
                check(answer, path)
                ids[path] = JSONObject(answer.readBytes().toString(Charsets.UTF_8)).getString("id")
            }
        }
    }

    override fun close() = Unit

    /** Opens a resumable upload; the answer's Location is where the bytes go. */
    private fun startUpload(existing: String?, name: String, parent: String, size: Long): String {
        val metadata = JSONObject().apply {
            if (existing == null) put("name", name).put("parents", JSONArray().put(parent))
        }
        val headers = JSON_HEADERS + mapOf("X-Upload-Content-Length" to size.toString())
        val method = if (existing == null) "POST" else "PATCH"
        val path = UPLOAD + (existing?.let { "/${encode(it)}" }.orEmpty())
        request(method, path, headers, metadata.toString().toByteArray(), "uploadType=resumable&fields=id").use { answer ->
            check(answer, name)
            return answer.headers["location"] ?: throw IOException("No upload address")
        }
    }

    /** The id of [path], from what was seen before or by asking for the name in its folder; null when it is not there. */
    private fun resolve(path: String): String? {
        val clean = Paths.normalize(path)
        ids[clean]?.let { return it }
        val parent = resolve(Paths.parent(clean) ?: return null) ?: return null
        val query = "q=${encode(DriveQueries.named(parent, Paths.name(clean)))}&fields=files(id,mimeType)&pageSize=10"
        val found = getJson(FILES, query).getJSONArray("files").objects()
            .firstOrNull { !DriveQueries.isNativeDocument(it.optString("mimeType")) } ?: return null
        return found.getString("id").also { ids[clean] = it }
    }

    private fun forget(path: String) {
        ids.keys.removeAll { Paths.isInside(it, path) }
    }

    private fun getJson(path: String, query: String): JSONObject = send("GET", path, emptyMap(), query = query).use { answer ->
        check(answer, path)
        JSONObject(answer.readBytes().toString(Charsets.UTF_8))
    }

    private fun sendJson(method: String, path: String, body: JSONObject, query: String): JSONObject =
        request(method, path, JSON_HEADERS, body.toString().toByteArray(), query).use { answer ->
            check(answer, path)
            JSONObject(answer.readBytes().toString(Charsets.UTF_8))
        }

    private fun send(method: String, path: String, headers: Map<String, String>, query: String): HttpAnswer =
        request(method, path, headers, null, query)

    /** One try again after a 401: the token had run out, and the account manager gives a new one. */
    private fun request(method: String, path: String, headers: Map<String, String>, body: ByteArray?, query: String): HttpAnswer {
        val first = link.request(method, path, headers, body, query = query)
        if (first.status != UNAUTHORIZED) return first
        first.close()
        tokens.invalidate()
        return link.request(method, path, headers, body, query = query)
    }

    private fun check(answer: HttpAnswer, path: String) {
        if (answer.status in OK) return
        throw when (answer.status) {
            NOT_FOUND -> FileNotFoundException(path)
            UNAUTHORIZED, FORBIDDEN -> ShareException(ShareFailure.DENIED)
            else -> IOException("HTTP ${answer.status}")
        }
    }

    private fun toItem(file: JSONObject): RemoteItem {
        val isFolder = file.optString("mimeType") == DriveQueries.FOLDER_MIME
        return RemoteItem(
            file.getString("name"), isFolder, file.optString("size").toLongOrNull() ?: 0L,
            DriveQueries.parseTime(file.optString("modifiedTime")),
        )
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        private const val HOST = "www.googleapis.com"
        private const val PORT = 443
        private const val FILES = "/drive/v3/files"
        private const val UPLOAD = "/upload/drive/v3/files"
        private const val FIELDS = "id,name,mimeType,size,modifiedTime"
        private const val PAGE_SIZE = 1000
        private const val PARTIAL = 206
        private const val RANGE_NOT_SATISFIABLE = 416
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val NOT_FOUND = 404
        private val OK = 200..299
        private val JSON_HEADERS = mapOf("Content-Type" to "application/json; charset=UTF-8")

        /** Checks the sign in before the share is mounted. */
        fun open(tokens: DriveTokens): DriveStore = DriveStore(tokens).also { store -> store.getJson("$FILES/${DriveQueries.ROOT_ID}", "fields=id") }
    }
}
