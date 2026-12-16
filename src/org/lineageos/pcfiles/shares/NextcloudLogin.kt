package org.lineageos.pcfiles.shares

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import org.json.JSONObject
import org.lineageos.pcfiles.core.CloudServer
import org.lineageos.pcfiles.core.CloudServers
import org.lineageos.pcfiles.core.NextcloudPaths
import org.lineageos.pcfiles.core.ShareException
import org.lineageos.pcfiles.core.ShareFailure

/** Where the person signs in (a page of the server, opened in the browser) and the token that tells when they did. */
data class LoginFlowStart(val loginUrl: String, val pollUrl: String, val pollToken: String)

/** The account the server made for this app: its own login name and an app password the person can revoke. */
data class LoginFlowResult(val server: CloudServer, val loginName: String, val appPassword: String)

/**
 * Login flow v2 of Nextcloud and ownCloud: the app asks the server for a sign in page, the person signs in in the
 * browser (so the password never goes through this app) and the app collects an app password by polling.
 */
class NextcloudLogin(private val server: CloudServer) {
    /** Blocks. */
    fun start(): LoginFlowStart {
        val answer = post(server, NextcloudPaths.loginStartPath(server.webRoot), body = "")
        val json = JSONObject(answer.second)
        val poll = json.getJSONObject("poll")
        return LoginFlowStart(json.getString("login"), poll.getString("endpoint"), poll.getString("token"))
    }

    /** Blocks. Null while the person has not finished signing in. */
    fun poll(start: LoginFlowStart): LoginFlowResult? {
        val endpoint = CloudServers.parse(start.pollUrl) ?: throw ShareException(ShareFailure.UNSUPPORTED)
        val path = URI(start.pollUrl).rawPath
        val (status, text) = post(endpoint, path, body = "token=" + URLEncoder.encode(start.pollToken, "UTF-8"), isOptional = true)
        if (status == NOT_YET) return null
        val json = JSONObject(text)
        val granted = CloudServers.parse(json.getString("server")) ?: endpoint
        return LoginFlowResult(granted, json.getString("loginName"), json.getString("appPassword"))
    }

    private fun post(target: CloudServer, path: String, body: String, isOptional: Boolean = false): Pair<Int, String> {
        val none: String? = null
        val link = HttpLink(target.host, target.port, target.isSecure, none)
        val headers = mapOf("Content-Type" to "application/x-www-form-urlencoded", "OCS-APIRequest" to "true")
        link.request("POST", path, headers, body = body.toByteArray()).use { answer ->
            if (isOptional && answer.status == NOT_YET) return answer.status to ""
            if (answer.status == NOT_FOUND) throw ShareException(ShareFailure.UNSUPPORTED)
            if (answer.status !in OK) throw IOException("HTTP ${answer.status}")
            return answer.status to answer.readBytes().toString(Charsets.UTF_8)
        }
    }

    private companion object {
        const val NOT_YET = 404
        const val NOT_FOUND = 404
        val OK = 200..299
    }
}
