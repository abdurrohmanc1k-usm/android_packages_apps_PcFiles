package org.lineageos.pcfiles.shares

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.lineageos.pcfiles.core.ShareFailure
import org.lineageos.pcfiles.core.ShareException

/** An HTTP answer: the status, the headers (names in lower case) and the body, read as it is used. */
class HttpAnswer(val status: Int, val headers: Map<String, String>, private val socket: Socket, val body: InputStream) : Closeable {
    override fun close() = socket.close()

    fun readBytes(): ByteArray = body.readBytes()
}

/**
 * HTTP/1.1 over a plain or TLS socket, one request per connection. WebDAV needs methods (PROPFIND, MKCOL, MOVE)
 * that HttpURLConnection refuses, and bodies that stream from a file.
 */
class HttpLink(
    private val host: String,
    private val port: Int,
    private val isSecure: Boolean,
    private val authorization: () -> String?,
) {
    constructor(host: String, port: Int, isSecure: Boolean, authorization: String?) : this(host, port, isSecure, { authorization })

    fun request(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        stream: InputStream? = null,
        streamLength: Long = 0,
        query: String? = null,
    ): HttpAnswer {
        val socket = open()
        try {
            val length = body?.size?.toLong() ?: streamLength
            val out = socket.getOutputStream()
            out.write(buildHead(method, path, query, headers, if (body != null || stream != null) length else null).toByteArray(Charsets.UTF_8))
            body?.let { out.write(it) }
            stream?.copyTo(out)
            out.flush()
            return readAnswer(socket)
        } catch (error: IOException) {
            socket.close()
            throw error
        }
    }

    /** [query] is already encoded (the caller knows its parts); the path is encoded here. */
    private fun buildHead(method: String, path: String, query: String?, headers: Map<String, String>, length: Long?): String = buildString {
        append("$method ${encodePath(path)}${query?.let { "?$it" }.orEmpty()} HTTP/1.1\r\n")
        append("Host: $host${if (port == defaultPort()) "" else ":$port"}\r\n")
        append("User-Agent: PcFiles\r\nConnection: close\r\n")
        authorization()?.let { append("Authorization: $it\r\n") }
        length?.let { append("Content-Length: $it\r\n") }
        headers.forEach { (name, value) -> append("$name: $value\r\n") }
        append("\r\n")
    }

    /** The URL of a path on this server (the destination of a MOVE). */
    fun absoluteUrl(path: String): String =
        "${if (isSecure) "https" else "http"}://$host${if (port == defaultPort()) "" else ":$port"}${encodePath(path)}"

    private fun defaultPort() = if (isSecure) HTTPS_PORT else HTTP_PORT

    private fun open(): Socket {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            plain.soTimeout = TIMEOUT_MS
        } catch (error: IOException) {
            plain.close()
            throw ShareException(ShareFailure.UNREACHABLE, cause = error)
        }
        if (!isSecure) return plain
        val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, port, true) as SSLSocket
        try {
            tls.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) throw IOException("Wrong host")
        } catch (error: IOException) {
            tls.close()
            throw ShareException(ShareFailure.DENIED, cause = error)
        }
        return tls
    }

    private fun readAnswer(socket: Socket): HttpAnswer {
        val input = socket.getInputStream().buffered()
        val status = readLine(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Not an HTTP answer")
        val headers = generateSequence { readLine(input).takeIf { it.isNotEmpty() } }
            .associate { it.substringBefore(':').lowercase(Locale.ROOT) to it.substringAfter(':').trim() }
        val body = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> ChunkedInput(input)
            headers["content-length"] != null -> LimitedInput(input, headers.getValue("content-length").toLong())
            else -> input
        }
        return HttpAnswer(status, headers, socket, body)
    }

    private fun readLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0 || byte == '\n'.code) break
            if (byte != '\r'.code) line.write(byte)
        }
        return line.toString(Charsets.UTF_8.name())
    }

    private fun encodePath(path: String): String = path.split('/').joinToString("/") { part ->
        java.net.URLEncoder.encode(part, "UTF-8").replace("+", "%20").replace("%3A", ":")
    }

    /** The body of a chunked answer. */
    private inner class ChunkedInput(private val source: InputStream) : InputStream() {
        private var left = 0L
        private var isDone = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (isDone) return -1
            if (left == 0L) {
                left = readLine(source).substringBefore(';').trim().toLongOrNull(CHUNK_RADIX) ?: return -1.also { isDone = true }
                if (left == 0L) {
                    isDone = true
                    return -1
                }
            }
            val count = source.read(buffer, offset, minOf(length.toLong(), left).toInt())
            if (count < 0) return -1.also { isDone = true }
            left -= count
            if (left == 0L) readLine(source)
            return count
        }
    }

    private class LimitedInput(private val source: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else source.read().also { if (it >= 0) left-- }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (left <= 0) return -1
            val count = source.read(buffer, offset, minOf(length.toLong(), left).toInt())
            if (count > 0) left -= count
            return count
        }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000
        const val HTTP_PORT = 80
        const val HTTPS_PORT = 443
        const val CHUNK_RADIX = 16
    }
}
