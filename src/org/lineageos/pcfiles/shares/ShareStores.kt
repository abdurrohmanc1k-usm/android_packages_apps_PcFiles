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
        ShareProtocol.GDRIVE to { connection, _, repository -> DriveStore.open(DriveTokens(repository.context, connection.user)) },
    )

    fun open(connection: ShareConnection, password: String, repository: ShareRepository): ShareStore =
        FACTORIES.getValue(connection.protocol)(connection, password, repository)
}
