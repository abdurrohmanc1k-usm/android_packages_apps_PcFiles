package org.lineageos.pcfiles.shares

import org.lineageos.pcfiles.core.NextcloudPaths
import org.lineageos.pcfiles.core.ShareConnection
import org.lineageos.pcfiles.core.ShareProtocol
import org.lineageos.pcfiles.core.ShareStore

/**
 * A Nextcloud or ownCloud account is WebDAV at remote.php/dav/files/<user>: the same store as any WebDAV server,
 * opened on that folder with the app password the login flow gave.
 */
object NextcloudStore {
    fun open(connection: ShareConnection, password: String): ShareStore {
        val isSecure = connection.protocol == ShareProtocol.NEXTCLOUDS
        val dav = connection.copy(
            protocol = if (isSecure) ShareProtocol.WEBDAVS else ShareProtocol.WEBDAV,
            path = NextcloudPaths.davPath(connection.domain, connection.user, connection.path),
            isGuest = false,
        )
        return WebDavStore.open(dav, password)
    }
}
