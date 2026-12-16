package org.lineageos.pcfiles.shares

import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
import org.json.JSONObject
import org.lineageos.pcfiles.core.DriveQueries
import org.lineageos.pcfiles.core.Paths
import org.lineageos.pcfiles.core.RemoteItem
import org.lineageos.pcfiles.core.ShareException
import org.lineageos.pcfiles.core.ShareFailure
import org.lineageos.pcfiles.core.ShareStore

/**
 * OneDrive (Microsoft Graph v1.0) as a [ShareStore]. Graph addresses items by path ("root:/a/b:"), so no ids are
 * kept. Reads follow Graph's redirect to the download address and take a range; small files upload in one request
 * and big ones through an upload session in chunks; Delete goes to the OneDrive recycle bin.
 */
class OneDriveStore private constructor(private val tokens: OAuthTokens) : ShareStore {
    private val link = HttpLink(HOST, 443, true) { "Bearer ${tokens.token()}" }

    @Synchronized
    override fun stat(path: String): RemoteItem? {
        val answer = request("GET", item(path), query = "select=name,size,folder,lastModifiedDateTime")
        answer.use {
            if (it.status == NOT_FOUND) return null
            check(it, path)
            return toItem(json(it))
        }
    }

    @Synchronized
    override fun list(path: String): List<RemoteItem> {
        val items = ArrayList<RemoteItem>()
        var target: Pair<String, String?>? = children(path) to "\$top=$PAGE&select=name,size,folder,lastModifiedDateTime"
        while (target != null) {
            val page = request("GET", target.first, query = target.second).use {
                if (it.status == NOT_FOUND) throw FileNotFoundException(path)
                check(it, path)
                json(it)
            }
            val values = page.getJSONArray("value")
            (0 until values.length()).forEach { items += toItem(values.getJSONObject(it)) }
            target = page.optString("@odata.nextLink").takeIf { it.isNotEmpty() }?.let { URI(it).let { uri -> uri.path to uri.rawQuery } }
        }
        return items
    }

    @Synchronized
    override fun makeDirectory(path: String) {
        val body = JSONObject().put("name", Paths.name(path)).put("folder", JSONObject()).put("@microsoft.graph.conflictBehavior", "fail")
        sendJson("POST", children(Paths.parent(path) ?: "/"), body, path)
    }

    @Synchronized
    override fun delete(path: String, isDirectory: Boolean) {
        request("DELETE", item(path)).use { check(it, path) }
    }

    @Synchronized
    override fun rename(from: String, to: String) {
        if (stat(to) != null) delete(to, isDirectory = false)
        val parent = Paths.parent(to) ?: "/"
        val reference = JSONObject().put("path", if (parent == "/") "/drive/root" else "/drive/root:$parent")
        val body = JSONObject().put("name", Paths.name(to)).put("parentReference", reference)
        sendJson("PATCH", item(from), body, from)
    }

    @Synchronized
    override fun read(path: String, offset: Long, length: Int): ByteArray {
        val range = mapOf("Range" to "bytes=$offset-${offset + length - 1}")
        var answer = request("GET", "${item(path)}:/content".takeIf { path != "/" } ?: item(path), range)
        if (answer.status in REDIRECTS) {
            // The download address is on another host and takes no Authorization header.
            val target = URI(answer.headers["location"] ?: throw IOException("No download address"))
            answer.close()
            answer = HttpLink(target.host, if (target.port > 0) target.port else 443, true, null as String?)
                .request("GET", target.path, range, query = target.rawQuery)
        }
        answer.use {
            if (it.status == RANGE_NOT_SATISFIABLE) return ByteArray(0)
            check(it, path)
            if (it.status != PARTIAL) it.body.skipFully(offset)
            return it.body.readNBytesCompat(length)
        }
    }

    @Synchronized
    override fun write(path: String, source: File) {
        if (source.length() <= SMALL) return uploadSmall(path, source)
        val session = sendJson("POST", "${item(path)}:/createUploadSession", JSONObject(), path).getString("uploadUrl")
        val target = URI(session)
        val upload = HttpLink(target.host, if (target.port > 0) target.port else 443, true, null as String?)
        FileInputStream(source).use { input ->
            var sent = 0L
            val total = source.length()
            while (sent < total) {
                val chunk = input.readNBytesCompat(CHUNK)
                if (chunk.isEmpty()) break
                val headers = mapOf("Content-Range" to "bytes $sent-${sent + chunk.size - 1}/$total")
                upload.request("PUT", target.path, headers, chunk, query = target.rawQuery).use { check(it, path) }
                sent += chunk.size
            }
        }
    }

    override fun close() = Unit

    private fun uploadSmall(path: String, source: File) {
        FileInputStream(source).use { input ->
            val headers = mapOf("Content-Type" to "application/octet-stream")
            request("PUT", "${item(path)}:/content", headers, stream = input, length = source.length()).use { check(it, path) }
        }
    }

    private fun item(path: String): String {
        val clean = Paths.normalize(path)
        return if (clean == "/") "$ROOT/root" else "$ROOT/root:$clean"
    }

    private fun children(path: String): String = if (Paths.normalize(path) == "/") "$ROOT/root/children" else "${item(path)}:/children"

    /** One try again after a 401: the token had run out. */
    private fun request(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        query: String? = null,
        stream: java.io.InputStream? = null,
        length: Long = 0,
    ): HttpAnswer {
        val first = link.request(method, path, headers, body, stream, length, query)
        if (first.status != UNAUTHORIZED || stream != null) return first
        first.close()
        tokens.invalidate()
        return link.request(method, path, headers, body, stream, length, query)
    }

    private fun sendJson(method: String, path: String, body: JSONObject, name: String): JSONObject =
        request(method, path, mapOf("Content-Type" to "application/json"), body.toString().toByteArray()).use {
            check(it, name)
            json(it)
        }

    private fun json(answer: HttpAnswer): JSONObject {
        val bytes = answer.readBytes()
        return if (bytes.isEmpty()) JSONObject() else JSONObject(bytes.toString(Charsets.UTF_8))
    }

    private fun check(answer: HttpAnswer, path: String) {
        if (answer.status in 200..299) return
        throw when (answer.status) {
            NOT_FOUND -> FileNotFoundException(path)
            UNAUTHORIZED, FORBIDDEN -> ShareException(ShareFailure.DENIED)
            else -> IOException("HTTP ${answer.status}")
        }
    }

    private fun toItem(file: JSONObject) = RemoteItem(
        file.optString("name", "/"), file.has("folder"), file.optLong("size"),
        DriveQueries.parseTime(file.optString("lastModifiedDateTime")),
    )

    companion object {
        private const val HOST = "graph.microsoft.com"
        private const val ROOT = "/v1.0/me/drive"
        private const val PAGE = 200
        private const val SMALL = 4L * 1024 * 1024
        private const val CHUNK = 10 * 327_680
        private const val PARTIAL = 206
        private const val RANGE_NOT_SATISFIABLE = 416
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val NOT_FOUND = 404
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** Checks the sign in before the share is mounted. */
        fun open(tokens: OAuthTokens): OneDriveStore = OneDriveStore(tokens).also { it.stat("/") }
    }
}
