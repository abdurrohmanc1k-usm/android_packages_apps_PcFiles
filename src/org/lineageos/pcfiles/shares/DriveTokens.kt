package org.lineageos.pcfiles.shares

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AccountManagerCallback
import android.app.Activity
import android.content.Context
import java.io.IOException
import org.lineageos.pcfiles.R
import org.lineageos.pcfiles.core.ShareException
import org.lineageos.pcfiles.core.ShareFailure

/**
 * Google's access tokens for Drive, from the account manager's Google authenticator (Google Play services on the
 * GApps edition, microG on the other). The authenticator asks the person to allow Files once and then hands out
 * tokens by itself; no secret of ours is involved, Google checks the app's package name and signing key against
 * the OAuth client registered for it (README, "Google Drive").
 */
class DriveTokens(private val context: Context, private val account: String) {
    private val manager = AccountManager.get(context)
    private var cached: String? = null
    private var obtainedAt = 0L

    /** Blocks; not for the main thread. */
    @Synchronized
    fun token(): String {
        cached?.takeIf { System.currentTimeMillis() - obtainedAt < LIFETIME_MS }?.let { return it }
        val bundle = try {
            manager.getAuthToken(Account(account, GOOGLE), scopeOf(context), null, false, null, null).result
        } catch (error: Exception) {
            throw ShareException(ShareFailure.DENIED, cause = error)
        }
        // An intent means the person has not allowed Files yet: signing in again from the form does that.
        if (bundle.containsKey(AccountManager.KEY_INTENT)) throw ShareException(ShareFailure.DENIED)
        val token = bundle.getString(AccountManager.KEY_AUTHTOKEN) ?: throw IOException("No token")
        cached = token
        obtainedAt = System.currentTimeMillis()
        return token
    }

    /** The server said the token is no good: forget it here and in the account manager, so the next one is new. */
    @Synchronized
    fun invalidate() {
        cached?.let { manager.invalidateAuthToken(GOOGLE, it) }
        cached = null
    }

    companion object {
        const val GOOGLE = "com.google"
        /** Full Drive by default; a product overlay may set drive.file (only the files Files creates or opens). */
        fun scopeOf(context: Context) = "oauth2:" + context.getString(R.string.config_google_drive_scope)

        private const val LIFETIME_MS = 45 * 60 * 1000L

        /** Drive shows in the form only with a registered client (see [isAvailable]) and a Google authenticator on the system. */
        fun isAvailable(context: Context): Boolean =
            context.getString(R.string.config_google_client_id).isNotBlank() &&
                AccountManager.get(context).authenticatorTypes.any { it.type == GOOGLE }

        /**
         * Lets the person choose or add a Google account and allow Files to use Drive; [onResult] gets the account's
         * address, or null when they gave up. The system shows every screen.
         */
        fun signIn(activity: Activity, onResult: (String?) -> Unit) {
            val done = AccountManagerCallback<android.os.Bundle> { future ->
                onResult(runCatching { future.result.getString(AccountManager.KEY_ACCOUNT_NAME) }.getOrNull())
            }
            AccountManager.get(activity).getAuthTokenByFeatures(GOOGLE, scopeOf(activity), null, activity, null, null, done, null)
        }
    }
}
