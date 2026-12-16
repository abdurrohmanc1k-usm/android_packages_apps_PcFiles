package org.lineageos.pcfiles.shares

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.json.JSONObject
import org.lineageos.pcfiles.R
import org.lineageos.pcfiles.core.ShareException
import org.lineageos.pcfiles.core.ShareFailure
import org.lineageos.pcfiles.core.ShareProtocol

private const val LOOPBACK_PORT = 53682

/**
 * The services that sign in with OAuth 2 and PKCE in the browser. There is no secret: the client id comes from the
 * product overlay (empty hides the service), the browser comes back to http://localhost:[REDIRECT_PORT]/ and the
 * refresh token it returns is kept where a password would be.
 */
enum class OAuthProvider(
    val protocol: ShareProtocol,
    val authorizeUrl: String,
    val tokenUrl: String,
    private val authorizeExtras: Map<String, String>,
    val scope: String?,
    val redirect: String = "http://localhost:$LOOPBACK_PORT/",
    val needsSecret: Boolean = false,
) {
    ONEDRIVE(
        ShareProtocol.ONEDRIVE,
        "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
        "https://login.microsoftonline.com/common/oauth2/v2.0/token",
        mapOf("response_mode" to "query"),
        "Files.ReadWrite offline_access User.Read",
    ),
    GOOGLE(
        ShareProtocol.GOOGLEDRIVE,
        "https://accounts.google.com/o/oauth2/v2/auth",
        "https://oauth2.googleapis.com/token",
        mapOf("access_type" to "offline", "prompt" to "consent"),
        "https://www.googleapis.com/auth/drive",
        redirect = "http://127.0.0.1:$LOOPBACK_PORT/",
        needsSecret = true,
    ),
    DROPBOX(
        ShareProtocol.DROPBOX,
        "https://www.dropbox.com/oauth2/authorize",
        "https://api.dropboxapi.com/oauth2/token",
        mapOf("token_access_type" to "offline"),
        null,
    ),
    ;

    fun authorizationUrl(clientId: String, challenge: String, state: String): String {
        val query = linkedMapOf(
            "client_id" to clientId, "response_type" to "code", "redirect_uri" to redirect,
            "code_challenge" to challenge, "code_challenge_method" to "S256", "state" to state,
        ).apply { scope?.let { put("scope", it) }; putAll(authorizeExtras) }
        return authorizeUrl + "?" + form(query)
    }

    companion object {
        const val REDIRECT_PORT = LOOPBACK_PORT

        fun of(protocol: ShareProtocol): OAuthProvider? = entries.firstOrNull { it.protocol == protocol }

        /** The refresh token and the client secret share the vault entry of the connection. */
        fun pack(refreshToken: String, secret: String) = refreshToken + "\n" + secret

        fun refreshOf(packed: String) = packed.substringBefore('\n')

        fun secretOf(packed: String) = packed.substringAfter('\n', "")

        fun form(values: Map<String, String>): String =
            values.entries.joinToString("&") { (name, value) -> "${enc(name)}=${enc(value)}" }

        fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
    }
}

/** The account that signed in: how to show it, and the token that opens it again. */
data class OAuthResult(val account: String, val refreshToken: String)

/** The sign in: opens the browser, waits for it to come back to localhost, and trades the code for tokens. */
class OAuthLogin(private val provider: OAuthProvider, private val clientId: String, private val secret: String) {
    /** Blocks; call it off the main thread. [openBrowser] gets the page to show. */
    fun run(openBrowser: (String) -> Unit): OAuthResult {
        val verifier = randomText(VERIFIER_BYTES)
        val state = randomText(STATE_BYTES)
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val code = ServerSocket(OAuthProvider.REDIRECT_PORT, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = WAIT_MS
            openBrowser(provider.authorizationUrl(clientId, challenge, state))
            waitForCode(server, state)
        }
        val answer = TokenEndpoint.post(
            provider.tokenUrl,
            mapOf(
                "grant_type" to "authorization_code", "code" to code, "redirect_uri" to provider.redirect,
                "client_id" to clientId, "code_verifier" to verifier,
            ) + secretField(secret),
        )
        val refresh = answer.optString("refresh_token").takeIf { it.isNotEmpty() } ?: throw ShareException(ShareFailure.DENIED)
        val access = answer.getString("access_token")
        return OAuthResult(account(access), refresh)
    }

    private fun waitForCode(server: ServerSocket, state: String): String {
        try {
            server.accept().use { socket ->
                val request = socket.getInputStream().bufferedReader().readLine().orEmpty()
                val params = request.substringAfter('?', "").substringBefore(' ').split('&').filter { it.contains('=') }
                    .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                val code = params["code"]?.takeIf { params["state"] == state }
                val page = if (code != null) DONE_PAGE else FAILED_PAGE
                socket.getOutputStream().write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n" + page).toByteArray(),
                )
                return code ?: throw ShareException(ShareFailure.DENIED)
            }
        } catch (_: SocketTimeoutException) {
            throw ShareException(ShareFailure.UNREACHABLE)
        }
    }

    /** The address the account is known by, so the person sees which one signed in. */
    private fun account(access: String): String = when (provider) {
        OAuthProvider.ONEDRIVE -> TokenEndpoint.get("https://graph.microsoft.com/v1.0/me", access).let {
            it.optString("mail").ifEmpty { it.optString("userPrincipalName") }
        }
        OAuthProvider.GOOGLE -> TokenEndpoint.get("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)", access)
            .optJSONObject("user")?.optString("emailAddress").orEmpty()
        OAuthProvider.DROPBOX -> TokenEndpoint.postJson("https://api.dropboxapi.com/2/users/get_current_account", access).optString("email")
    }.ifEmpty { provider.protocol.name.lowercase() }

    private fun randomText(bytes: Int): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

    private companion object {
        const val VERIFIER_BYTES = 48
        const val STATE_BYTES = 16
        const val WAIT_MS = 10 * 60 * 1000
        const val DONE_PAGE = "<html><body><p>Signed in. You can close this window and go back to Files.</p></body></html>"
        const val FAILED_PAGE = "<html><body><p>The sign in did not finish. Go back to Files and try again.</p></body></html>"
    }
}

/** Access tokens from the refresh token; a service that sends a new refresh token has it saved through [onRotated]. */
class OAuthTokens(
    private val provider: OAuthProvider,
    private val clientId: String,
    private val secret: String,
    private var refreshToken: String,
    private val onRotated: (String) -> Unit,
) : TokenSource {
    private var cached: String? = null
    private var obtainedAt = 0L

    /** Blocks. */
    @Synchronized
    override fun token(): String {
        cached?.takeIf { System.currentTimeMillis() - obtainedAt < LIFETIME_MS }?.let { return it }
        val answer = TokenEndpoint.post(
            provider.tokenUrl,
            mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to clientId) + secretField(secret),
        )
        answer.optString("refresh_token").takeIf { it.isNotEmpty() && it != refreshToken }?.let {
            refreshToken = it
            onRotated(it)
        }
        return answer.getString("access_token").also {
            cached = it
            obtainedAt = System.currentTimeMillis()
        }
    }

    @Synchronized
    override fun invalidate() {
        cached = null
    }

    private companion object {
        const val LIFETIME_MS = 45 * 60 * 1000L
    }
}

/** Google's desktop clients send their secret, which is not a secret; the others send none. */
private fun secretField(secret: String): Map<String, String> = if (secret.isBlank()) emptyMap() else mapOf("client_secret" to secret)

/** The few plain HTTPS calls of the sign in; the stores talk through [HttpLink]. */
internal object TokenEndpoint {
    fun post(url: String, values: Map<String, String>): JSONObject = call(url, null, "application/x-www-form-urlencoded", OAuthProvider.form(values), "POST")

    fun get(url: String, token: String): JSONObject = call(url, token, null, null, "GET")

    fun postJson(url: String, token: String): JSONObject = call(url, token, null, "", "POST")

    private fun call(url: String, token: String?, type: String?, body: String?, method: String): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                connection.doOutput = true
                type?.let { connection.setRequestProperty("Content-Type", it) }
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            if (status in AUTH_FAILED) throw ShareException(ShareFailure.DENIED)
            if (status !in 200..299) throw IOException("HTTP $status")
            return JSONObject(connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    private const val TIMEOUT_MS = 20_000
    private val AUTH_FAILED = setOf(400, 401, 403)
}
