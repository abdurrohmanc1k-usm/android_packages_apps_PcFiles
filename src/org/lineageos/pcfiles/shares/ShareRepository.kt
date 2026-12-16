package org.lineageos.pcfiles.shares

import android.content.Context
import android.provider.DocumentsContract
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.lineageos.pcfiles.cloud.CloudDocumentsProvider
import org.lineageos.pcfiles.core.ShareConnection
import org.lineageos.pcfiles.core.ShareStorage

/** The saved connections (preferences, no passwords), their encrypted passwords and the host keys of SFTP servers. */
class ShareRepository(val context: Context) {
    private val prefs = context.getSharedPreferences("shares", Context.MODE_PRIVATE)
    private val vault = ShareVault(prefs)

    private val _connections = MutableStateFlow(ShareStorage.parse(prefs.getString(KEY_CONNECTIONS, "").orEmpty()))
    val connections: StateFlow<List<ShareConnection>> = _connections.asStateFlow()

    fun newId(): String = UUID.randomUUID().toString()

    /** Adds or replaces a connection; a null [password] keeps the saved one. Saving trusts the server's key again. */
    fun save(connection: ShareConnection, password: String?) {
        val before = _connections.value.firstOrNull { it.id == connection.id }
        forgetHostKey(connection.id)
        _connections.update { list -> if (before == null) list + connection else list.map { if (it.id == connection.id) connection else it } }
        write()
        if (password != null) seal(connection.id, password)
    }

    fun remove(id: String) {
        _connections.update { list -> list.filterNot { it.id == id } }
        write()
        vault.remove(id)
        forgetHostKey(id)
    }

    fun password(id: String): String = vault.open(id)

    fun hasPassword(id: String): Boolean = vault.has(id)

    private fun seal(id: String, password: String) = if (password.isEmpty()) vault.remove(id) else vault.seal(id, password)

    private fun write() {
        prefs.edit().putString(KEY_CONNECTIONS, ShareStorage.encode(_connections.value)).apply()
        // The file pickers list the cloud accounts: tell them the roots changed.
        context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(CloudDocumentsProvider.AUTHORITY), null)
    }

    /** The key (base64) an SFTP server showed the first time; later connections must show the same. */
    fun hostKey(id: String): String? = prefs.getString("hostkey.$id", null)

    fun saveHostKey(id: String, key: String) = prefs.edit().putString("hostkey.$id", key).apply()

    fun forgetHostKey(id: String) = prefs.edit().remove("hostkey.$id").apply()

    private companion object {
        const val KEY_CONNECTIONS = "connections"
    }
}
