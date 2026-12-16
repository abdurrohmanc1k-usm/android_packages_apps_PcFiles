package org.lineageos.pcfiles.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lineageos.pcfiles.FilesViewModel
import org.lineageos.pcfiles.R
import org.lineageos.pcfiles.core.ShareProtocol

/** The steps of one connection kind: a console page to open and an address to copy, when the steps need them. */
private class Guide(val steps: List<Int>, val consoleUrl: String? = null, val address: String? = null)

private val GOOGLE = Guide(
    listOf(R.string.howto_gdrive_1, R.string.howto_gdrive_2, R.string.howto_gdrive_3, R.string.howto_gdrive_4, R.string.howto_gdrive_5, R.string.howto_gdrive_6),
    consoleUrl = "https://console.cloud.google.com/",
)
private val ONEDRIVE = Guide(
    listOf(R.string.howto_onedrive_1, R.string.howto_onedrive_2, R.string.howto_onedrive_3, R.string.howto_onedrive_4, R.string.howto_onedrive_5, R.string.howto_onedrive_6),
    consoleUrl = "https://entra.microsoft.com/#view/Microsoft_AAD_RegisteredApps/ApplicationsListBlade",
    address = "http://localhost",
)
private val DROPBOX = Guide(
    listOf(R.string.howto_dropbox_1, R.string.howto_dropbox_2, R.string.howto_dropbox_3, R.string.howto_dropbox_4, R.string.howto_dropbox_5),
    consoleUrl = "https://www.dropbox.com/developers/apps",
    address = "http://localhost:53682/",
)
private val NEXTCLOUD = Guide(listOf(R.string.howto_nextcloud_1, R.string.howto_nextcloud_2, R.string.howto_nextcloud_3, R.string.howto_nextcloud_4))
private val WEBDAV = Guide(listOf(R.string.howto_webdav_1, R.string.howto_webdav_2, R.string.howto_webdav_3))
private val SMB = Guide(listOf(R.string.howto_smb_1, R.string.howto_smb_2, R.string.howto_smb_3))
private val NFS = Guide(listOf(R.string.howto_nfs_1, R.string.howto_nfs_2, R.string.howto_nfs_3))
private val SFTP = Guide(listOf(R.string.howto_sftp_1, R.string.howto_sftp_2, R.string.howto_sftp_3))
private val FTP = Guide(listOf(R.string.howto_ftp_1, R.string.howto_ftp_2, R.string.howto_ftp_3))

private val GUIDES: Map<ShareProtocol, Guide> = mapOf(
    ShareProtocol.GOOGLEDRIVE to GOOGLE,
    ShareProtocol.ONEDRIVE to ONEDRIVE,
    ShareProtocol.DROPBOX to DROPBOX,
    ShareProtocol.NEXTCLOUD to NEXTCLOUD,
    ShareProtocol.NEXTCLOUDS to NEXTCLOUD,
    ShareProtocol.WEBDAV to WEBDAV,
    ShareProtocol.WEBDAVS to WEBDAV,
    ShareProtocol.SMB to SMB,
    ShareProtocol.NFS to NFS,
    ShareProtocol.SFTP to SFTP,
    ShareProtocol.FTP to FTP,
    ShareProtocol.FTPS to FTP,
)

fun hasHowTo(protocol: ShareProtocol): Boolean = protocol in GUIDES

/** "How to connect": numbered steps for the kind of connection, with a button to the console and one to copy the address. */
@Composable
fun HowToDialog(vm: FilesViewModel, protocol: ShareProtocol, onDismiss: () -> Unit) {
    val guide = GUIDES[protocol] ?: return
    val context = LocalContext.current
    DialogFrame(
        icon = Icons.Filled.Cloud,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.howto_title)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                guide.steps.forEachIndexed { index, step -> Text("${index + 1}. " + stringResource(step)) }
                guide.consoleUrl?.let { url -> TextButton(onClick = { vm.openUrl(url) }) { Text(stringResource(R.string.action_open_console)) } }
                guide.address?.let { address ->
                    Text(address)
                    TextButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("", address))
                    }) { Text(stringResource(R.string.action_copy_address)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}
