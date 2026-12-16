package org.lineageos.pcfiles.core

/**
 * The kinds of network share. SMB and NFS are mounted by the kernel (pc-sharesd); the others are served by this
 * app through FUSE (see [FuseServer]), which pc-sharesd mounts. [defaultPort] is used while the port is 0.
 */
enum class ShareProtocol(
    val defaultPort: Int,
    val isKernelMount: Boolean,
    val hasDomain: Boolean = false,
    val isCloud: Boolean = false,
) {
    SMB(445, isKernelMount = true, hasDomain = true),
    NFS(2049, isKernelMount = true),
    SFTP(22, isKernelMount = false),
    FTP(21, isKernelMount = false),
    FTPS(21, isKernelMount = false),
    WEBDAV(80, isKernelMount = false),
    WEBDAVS(443, isKernelMount = false),

    /** Nextcloud and ownCloud: WebDAV under remote.php/dav, signed in from the browser (login flow v2). */
    NEXTCLOUD(80, isKernelMount = false, isCloud = true),
    NEXTCLOUDS(443, isKernelMount = false, isCloud = true),

    /** Google Drive: its REST API, signed in with the account of the system (see CloudAccounts). */
    GDRIVE(443, isKernelMount = false, isCloud = true),

    /** OneDrive (Microsoft Graph) and Dropbox: REST stores, signed in from the browser with OAuth and PKCE. */
    ONEDRIVE(443, isKernelMount = false, isCloud = true),
    DROPBOX(443, isKernelMount = false, isCloud = true),
    ;

    /** NFS has no logins (the server trusts the machine); the others may be asked as a guest. */
    val hasLogin: Boolean get() = this != NFS

    /** Nextcloud signs in from the browser; the app password it returns is saved like any password. */
    val isBrowserLogin: Boolean get() = this == NEXTCLOUD || this == NEXTCLOUDS

    /** Google Drive has no password: the system's account gives the access token. */
    val isGoogle: Boolean get() = this == GDRIVE

    /** OneDrive and Dropbox keep the refresh token the browser sign in returned where a password would be. */
    val isOAuth: Boolean get() = this == ONEDRIVE || this == DROPBOX

    /** The account of the system (Google) or of the browser sign in (OAuth): no user or password typed here. */
    val isAccountLogin: Boolean get() = isGoogle || isOAuth

    val hasPassword: Boolean get() = hasLogin && !isGoogle

    /** The one server of a cloud service, so the form asks no address. */
    val fixedHost: String? get() = when (this) {
        GDRIVE -> "www.googleapis.com"
        ONEDRIVE -> "graph.microsoft.com"
        DROPBOX -> "api.dropboxapi.com"
        else -> null
    }
}

/**
 * A saved connection. The password is not here: it lives encrypted in the vault. [path] is the share (SMB: "share"
 * or "share/folder"), the export (NFS: "/srv/files") or the folder to start in (the others, "/" when empty).
 * [port] 0 means the protocol's default. [domain] is the SMB domain, and for Nextcloud the folder the site lives in
 * on its server ("/cloud" for https://example.org/cloud, empty at the root). Google Drive keeps the account's
 * address in [user].
 */
data class ShareConnection(
    val id: String,
    val protocol: ShareProtocol,
    val name: String,
    val host: String,
    val port: Int = 0,
    val path: String = "",
    val user: String = "",
    val domain: String = "",
    val isGuest: Boolean = false,
    val autoConnect: Boolean = false,
) {
    val effectivePort: Int get() = port.takeIf { it > 0 } ?: protocol.defaultPort

    /** The folder's name under ~/mnt: the connection's name without what a file name cannot hold. */
    val mountName: String get() = ShareNames.mountName(name)
}

object ShareNames {
    private const val MAX_LENGTH = 100
    private val FORBIDDEN = Regex("[/\\p{Cntrl}]")

    /** The name the connection gets as a folder: no "/", no control characters, no leading dots, 100 characters. */
    fun mountName(name: String): String =
        FORBIDDEN.replace(name, "_").trim().trimStart('.').take(MAX_LENGTH).trim()

    fun isFree(name: String, connections: List<ShareConnection>, except: String? = null): Boolean =
        connections.none { it.id != except && it.mountName.equals(ShareNames.mountName(name), ignoreCase = true) }
}

object ShareMounts {
    const val FOLDER = "mnt"

    /** Where apps see the share: the user's storage, folder mnt. */
    fun pathFor(storageRoot: String, connection: ShareConnection): String =
        Paths.child(Paths.child(storageRoot, FOLDER), connection.mountName)

    fun isShareFolder(path: String, storageRoot: String): Boolean =
        Paths.parent(path) == Paths.child(storageRoot, FOLDER)

    /** The share's folder a path is in (~/mnt/<name>), or null for a path outside every share. */
    fun shareFolderOf(path: String, storageRoot: String): String? {
        val shares = Paths.child(storageRoot, FOLDER)
        if (path == shares || !Paths.isInside(path, shares)) return null
        val name = path.removePrefix("$shares/").substringBefore('/')
        return Paths.child(shares, name)
    }
}

/** The saved connections: one line each, tab separated and percent-coded (no password). */
object ShareStorage {
    private const val FIELDS = 10

    fun encode(items: List<ShareConnection>): String = items.joinToString("\n") { c ->
        listOf(
            c.id, c.protocol.name, c.name, c.host, c.port.toString(), c.path, c.user, c.domain,
            if (c.isGuest) "1" else "0", if (c.autoConnect) "1" else "0",
        ).joinToString("\t", transform = PercentCoding::encode)
    }

    fun parse(text: String): List<ShareConnection> = text.lines().filter { it.isNotBlank() }.mapNotNull(::parseLine)

    private fun parseLine(line: String): ShareConnection? {
        val parts = line.split('\t').map { PercentCoding.decode(it) ?: return null }
        if (parts.size < FIELDS) return null
        val protocol = ShareProtocol.entries.firstOrNull { it.name == parts[1] } ?: return null
        return ShareConnection(
            id = parts[0], protocol = protocol, name = parts[2], host = parts[3], port = parts[4].toIntOrNull() ?: 0,
            path = parts[5], user = parts[6], domain = parts[7], isGuest = parts[8] == "1", autoConnect = parts[9] == "1",
        )
    }
}

/** What the person typed in the connection form, checked before it is saved. */
enum class ShareProblem { NO_NAME, NAME_TAKEN, NO_HOST, BAD_PORT, NO_PATH, NO_USER, NO_ACCOUNT, NOT_SIGNED_IN }

object ShareRules {
    private val HOST = Regex("[A-Za-z0-9._:\\-\\[\\]]+")
    private const val MAX_PORT = 65535

    fun check(connection: ShareConnection, others: List<ShareConnection>): ShareProblem? {
        val rules: List<Pair<Boolean, ShareProblem>> = listOf(
            connection.mountName.isEmpty() to ShareProblem.NO_NAME,
            !ShareNames.isFree(connection.name, others, connection.id) to ShareProblem.NAME_TAKEN,
            !HOST.matches(connection.host.trim()) to ShareProblem.NO_HOST,
            (connection.port !in 0..MAX_PORT) to ShareProblem.BAD_PORT,
            (connection.protocol.isKernelMount && connection.path.isBlank()) to ShareProblem.NO_PATH,
            (connection.protocol.hasLogin && !connection.protocol.isAccountLogin && !connection.isGuest && connection.user.isBlank() &&
                connection.protocol != ShareProtocol.SMB) to ShareProblem.NO_USER,
            (connection.protocol.isGoogle && connection.user.isBlank()) to ShareProblem.NO_ACCOUNT,
            (connection.protocol.isOAuth && connection.user.isBlank()) to ShareProblem.NOT_SIGNED_IN,
        )
        return rules.firstOrNull { it.first }?.second
    }
}

/** Why a mount did not happen; the screen has one text for each. */
enum class ShareFailure { DENIED, UNREACHABLE, NOT_FOUND, UNSUPPORTED, BUSY, HOST_KEY_CHANGED, FAILED }

sealed interface ShareResult {
    data object Mounted : ShareResult

    data class Failed(val failure: ShareFailure) : ShareResult
}

/**
 * The login Windows people type: "DOMAIN\user" (or "DOMAIN/user") carries the domain, which the kernel wants apart
 * (mount.cifs splits it, a mount from pc-sharesd does not). "user@domain.local" goes as it is: the server reads it.
 */
object SmbLogins {
    private val DOMAIN_SEPARATOR = Regex("[\\\\/]")

    /** The user and the domain: a domain written in the user field wins over the domain field. */
    fun split(user: String, domain: String): Pair<String, String> {
        val parts = user.split(DOMAIN_SEPARATOR, limit = 2)
        return parts.takeIf { it.size == 2 }?.let { (typedDomain, name) -> name to typedDomain } ?: (user to domain)
    }
}

/** The line protocol of pc-sharesd (README, "Protocol"). Values are percent-coded UTF-8. */
object ShareDaemon {
    private val CODES: Map<String, ShareFailure> = mapOf(
        "denied" to ShareFailure.DENIED,
        "unreachable" to ShareFailure.UNREACHABLE,
        "not_found" to ShareFailure.NOT_FOUND,
        "unsupported" to ShareFailure.UNSUPPORTED,
        "busy" to ShareFailure.BUSY,
        "mounted" to ShareFailure.BUSY,
    )

    /** "\\server\share", "//server/share" or "smb://server/share" as copied from Windows or a browser: the server part. */
    private val SMB_SERVER_PREFIX = Regex("^(?:smb:)?//[^/]*", RegexOption.IGNORE_CASE)

    /** SMB: "share/folder" without slashes around it (Windows' backslashes too); NFS: the export, with its leading slash. */
    private val SHARE_PATHS: Map<ShareProtocol, (String) -> String> = mapOf(
        ShareProtocol.SMB to { path -> SMB_SERVER_PREFIX.replace(path.trim().replace('\\', '/'), "").trim('/') },
        ShareProtocol.NFS to { path -> "/" + path.trim().trimStart('/') },
    )

    private val KINDS: Map<ShareProtocol, String> = mapOf(
        ShareProtocol.SMB to "cifs",
        ShareProtocol.NFS to "nfs",
    )

    /** [ip] is the host's numeric address: the service never resolves names. */
    fun buildMount(connection: ShareConnection, ip: String, password: String, isReadOnly: Boolean = false): String {
        val fields = linkedMapOf(
            "proto" to (KINDS[connection.protocol] ?: "fuse"),
            "name" to connection.mountName,
            "ro" to if (isReadOnly) "1" else "0",
        )
        if (connection.protocol.isKernelMount) {
            fields["host"] = ip
            fields["share"] = SHARE_PATHS.getValue(connection.protocol)(connection.path)
            if (connection.port > 0) fields["port"] = connection.port.toString()
            fields["guest"] = if (connection.isGuest) "1" else "0"
            val (user, domain) = SmbLogins.split(connection.user, connection.domain)
            fields["user"] = user
            fields["domain"] = domain
            fields["pass"] = password
        }
        return line("MOUNT", fields)
    }

    fun buildUnmount(connection: ShareConnection, force: Boolean = false): String =
        line("UNMOUNT", mapOf("name" to connection.mountName, "force" to if (force) "1" else "0"))

    fun buildList(): String = "LIST\n"

    private fun line(word: String, fields: Map<String, String>): String =
        word + fields.entries.joinToString("") { (key, value) -> " $key=${PercentCoding.encode(value)}" } + "\n"

    /** "OK ..." or "ERR code=..."; null for a line that is neither. */
    fun parseReply(line: String): ShareResult? {
        val words = line.trim().split(' ')
        val fields = words.drop(1).associate { it.substringBefore('=') to it.substringAfter('=', "") }
        if (words.first() == "OK") return ShareResult.Mounted
        if (words.first() != "ERR") return null
        return ShareResult.Failed(CODES[fields["code"]] ?: ShareFailure.FAILED)
    }

    /** The names a LIST reply holds ("SHARE name=x kind=cifs" lines). */
    fun parseList(lines: List<String>): Map<String, String> = lines.filter { it.startsWith("SHARE ") }.associate { line ->
        val fields = line.split(' ').drop(1).associate { it.substringBefore('=') to it.substringAfter('=', "") }
        PercentCoding.decode(fields["name"].orEmpty()).orEmpty() to fields["kind"].orEmpty()
    }
}
