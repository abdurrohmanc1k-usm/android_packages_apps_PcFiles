package org.lineageos.pcfiles.core

import java.net.URI

/** Where a Nextcloud or ownCloud server is: the answer of its login flow names it as one URL. */
data class CloudServer(val host: String, val port: Int, val isSecure: Boolean, val webRoot: String)

object CloudServers {
    private const val HTTPS_PORT = 443
    private const val HTTP_PORT = 80

    /** "https://example.org:8443/cloud/" is host example.org, port 8443, secure, web root "/cloud". Null when it is no http(s) URL. */
    fun parse(url: String): CloudServer? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val isSecure = uri.scheme.equals("https", ignoreCase = true)
        if (!isSecure && !uri.scheme.equals("http", ignoreCase = true)) return null
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
        val port = uri.port.takeIf { it > 0 } ?: if (isSecure) HTTPS_PORT else HTTP_PORT
        return CloudServer(host, port, isSecure, normalizeWebRoot(uri.rawPath.orEmpty()))
    }

    /** "/cloud" for "cloud/", "cloud" or "/cloud//"; empty for the root. */
    fun normalizeWebRoot(path: String): String {
        val trimmed = path.trim().trim('/')
        return if (trimmed.isEmpty()) "" else "/$trimmed"
    }
}

object NextcloudPaths {
    /** The WebDAV folder of a user's files, then [folder] inside it, as a path from the server's root without a leading slash. */
    fun davPath(webRoot: String, user: String, folder: String): String {
        val root = CloudServers.normalizeWebRoot(webRoot)
        val inside = folder.trim().trim('/')
        return "$root/remote.php/dav/files/${user.trim()}${if (inside.isEmpty()) "" else "/$inside"}".trimStart('/')
    }

    /** The URL that starts the login flow (a POST). */
    fun loginStartPath(webRoot: String): String = "${CloudServers.normalizeWebRoot(webRoot)}/index.php/login/v2"
}

/** What Google Drive's REST API wants, built here so the store only sends it. */
object DriveQueries {
    const val FOLDER_MIME = "application/vnd.google-apps.folder"
    private const val NATIVE_PREFIX = "application/vnd.google-apps."
    const val ROOT_ID = "root"

    /** Google Docs, Sheets and Slides have no bytes to read; only an export (not offered yet) gives them. */
    fun isNativeDocument(mimeType: String): Boolean = mimeType.startsWith(NATIVE_PREFIX) && mimeType != FOLDER_MIME

    /** A value inside single quotes of the "q" parameter: backslash and quote escaped. */
    fun quote(value: String): String = "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"

    fun children(parentId: String): String = "${quote(parentId)} in parents and trashed = false"

    fun named(parentId: String, name: String): String = "${children(parentId)} and name = ${quote(name)}"

    /** RFC 3339 time of Drive ("2026-12-16T10:15:30.123Z") as epoch milliseconds; 0 when it cannot be read. */
    fun parseTime(text: String): Long = runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrDefault(0L)
}
