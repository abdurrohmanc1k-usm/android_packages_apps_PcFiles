package org.lineageos.pcfiles.cloud

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lineageos.pcfiles.core.CloudServer
import org.lineageos.pcfiles.shares.LoginFlowResult
import org.lineageos.pcfiles.shares.OAuthLogin
import org.lineageos.pcfiles.shares.OAuthProvider
import org.lineageos.pcfiles.shares.NextcloudLogin

sealed interface CloudLoginState {
    data object Idle : CloudLoginState

    /** The browser is open; the person is signing in. */
    data object Waiting : CloudLoginState

    /** [user] is the login name or account address, [password] the app password or refresh token. */
    data class Done(val user: String, val password: String) : CloudLoginState

    data object Failed : CloudLoginState
}

/**
 * The sign in of a Nextcloud or ownCloud account: opens the server's login page with [openBrowser] and waits for
 * the person to finish there. The form reads [state] and takes the user and the app password from [CloudLoginState.Done].
 */
class CloudLogin(private val scope: CoroutineScope, private val openBrowser: (String) -> Unit) {
    var state by mutableStateOf<CloudLoginState>(CloudLoginState.Idle)
        private set
    private var job: Job? = null

    fun start(server: CloudServer) {
        cancel()
        state = CloudLoginState.Waiting
        job = scope.launch {
            state = withContext(Dispatchers.IO) { runFlow(server) }
        }
    }

    /** OneDrive and Dropbox: the same wait, with the browser coming back to localhost. */
    fun start(context: Context, provider: OAuthProvider) {
        cancel()
        state = CloudLoginState.Waiting
        job = scope.launch {
            state = withContext(Dispatchers.IO) {
                try {
                    OAuthLogin(context, provider).run(openBrowser).let { CloudLoginState.Done(it.account, it.refreshToken) }
                } catch (_: Exception) {
                    CloudLoginState.Failed
                }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        state = CloudLoginState.Idle
    }

    fun reset() {
        state = CloudLoginState.Idle
    }

    private suspend fun runFlow(server: CloudServer): CloudLoginState {
        val flow = NextcloudLogin(server)
        val start = try {
            flow.start()
        } catch (_: Exception) {
            return CloudLoginState.Failed
        }
        openBrowser(start.loginUrl)
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline) {
            delay(POLL_MS)
            val result = try {
                flow.poll(start)
            } catch (_: Exception) {
                return CloudLoginState.Failed
            }
            if (result != null) return CloudLoginState.Done(result.loginName, result.appPassword)
        }
        return CloudLoginState.Failed
    }

    private companion object {
        const val POLL_MS = 2_000L
        const val TIMEOUT_MS = 10 * 60 * 1000L
    }
}
