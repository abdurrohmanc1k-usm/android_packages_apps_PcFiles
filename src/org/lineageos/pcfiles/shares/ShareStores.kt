package org.lineageos.pcfiles.shares

import org.lineageos.pcfiles.core.ShareConnection
import org.lineageos.pcfiles.core.ShareProtocol
import org.lineageos.pcfiles.core.ShareStore

/** Opens the store of each protocol Files serves itself (the kernel mounts SMB and NFS). */
object ShareStores {
    private val FACTORIES: Map<ShareProtocol, (ShareConnection, String, ShareRepository) -> ShareStore> = mapOf(
        ShareProtocol.SFTP to { connection, password, repository -> SftpStore.open(connection, password, repository) },
        ShareProtocol.FTP to { connection, password, _ -> FtpStore.open(connection, password) },
        ShareProtocol.FTPS to { connection, password, _ -> FtpStore.open(connection, password) },
        ShareProtocol.WEBDAV to { connection, password, _ -> WebDavStore.open(connection, password) },
        ShareProtocol.WEBDAVS to { connection, password, _ -> WebDavStore.open(connection, password) },
        ShareProtocol.NEXTCLOUD to { connection, password, _ -> NextcloudStore.open(connection, password) },
        ShareProtocol.NEXTCLOUDS to { connection, password, _ -> NextcloudStore.open(connection, password) },
        ShareProtocol.ONEDRIVE to { connection, password, repository -> OneDriveStore.open(oauthTokens(OAuthProvider.ONEDRIVE, connection, password, repository)) },
        ShareProtocol.DROPBOX to { connection, password, repository -> DropboxStore.open(oauthTokens(OAuthProvider.DROPBOX, connection, password, repository)) },
        ShareProtocol.GOOGLEDRIVE to { connection, password, repository -> DriveStore.open(oauthTokens(OAuthProvider.GOOGLE, connection, password, repository)) },
    )

    /** The saved password holds the refresh token and the client secret; the client id is the connection's [ShareConnection.domain]. */
    private fun oauthTokens(provider: OAuthProvider, connection: ShareConnection, packed: String, repository: ShareRepository): OAuthTokens {
        val secret = OAuthProvider.secretOf(packed)
        val clientId = connection.domain
        return OAuthTokens(provider, clientId, secret, OAuthProvider.refreshOf(packed)) { repository.save(connection, OAuthProvider.pack(it, secret)) }
    }

    fun open(connection: ShareConnection, password: String, repository: ShareRepository): ShareStore =
        FACTORIES.getValue(connection.protocol)(connection, password, repository)
}
