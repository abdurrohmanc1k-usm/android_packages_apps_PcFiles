package org.lineageos.pcfiles

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Root
import android.util.Log

private const val TAG = "PcFiles"
private const val MTP_AUTHORITY = "com.android.mtp.documents"
private const val DOCUMENTS_UI = "com.android.documentsui"
private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_TITLE)

/** A phone or camera on USB: one root of the system's MTP documents provider, named after the device. */
data class MtpDevice(val rootUri: Uri, val name: String)

/**
 * Phones and cameras plugged in over USB (MTP and PTP): the roots of the system's MTP documents provider
 * (com.android.mtp), the same ones DocumentsUI lists. They are not folders, so a device opens in DocumentsUI.
 */
class MtpDevices(private val context: Context) {
    private val rootsUri = DocumentsContract.buildRootsUri(MTP_AUTHORITY)

    fun read(): List<MtpDevice> = runCatching {
        context.contentResolver.query(rootsUri, ROOT_COLUMNS, null, null, null)?.use { cursor ->
            generateSequence { cursor.takeIf { it.moveToNext() } }
                .map { MtpDevice(DocumentsContract.buildRootUri(MTP_AUTHORITY, it.getString(0)), it.getString(1).orEmpty()) }
                .toList()
        }.orEmpty()
    }.onFailure { Log.w(TAG, "MTP devices: ${it.message}") }.getOrDefault(emptyList())

    /**
     * The provider notifies its roots URI when a device comes or goes (DocumentsUI's ProvidersCache watches the
     * same URI). Without a handler the observer runs on a binder thread, so [onChanged] may query there.
     */
    fun watch(onChanged: () -> Unit) {
        context.contentResolver.registerContentObserver(rootsUri, true, object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = onChanged()
        })
    }

    /** The device's root in DocumentsUI, the way the provider itself opens a device that was just plugged in. */
    fun open(device: MtpDevice): Boolean = try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(device.rootUri, Root.MIME_TYPE_ITEM)
                .addCategory(Intent.CATEGORY_DEFAULT)
                .setPackage(DOCUMENTS_UI)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    } catch (error: ActivityNotFoundException) {
        Log.w(TAG, "Cannot open ${device.rootUri}", error)
        false
    }
}
