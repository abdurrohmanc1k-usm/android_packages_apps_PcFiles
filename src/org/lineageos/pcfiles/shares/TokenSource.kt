package org.lineageos.pcfiles.shares

/** Where a REST store gets its access token: the system's Google account or the OAuth refresh token. */
interface TokenSource {
    /** Blocks. */
    fun token(): String

    /** The server said the token is no good: the next one is new. */
    fun invalidate()
}
