package org.lineageos.pcfiles.cloud

import android.app.Application
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.lineageos.pcfiles.core.CancelToken
import org.lineageos.pcfiles.core.OfflineFolder
import org.lineageos.pcfiles.core.OfflineFolders
import org.lineageos.pcfiles.core.OfflinePaths
import org.lineageos.pcfiles.core.OfflineState
import org.lineageos.pcfiles.core.OfflineStatus
import org.lineageos.pcfiles.core.OfflineSyncer
import org.lineageos.pcfiles.core.ShareConnection
import org.lineageos.pcfiles.core.SyncIndexStorage
import org.lineageos.pcfiles.shares.ShareManager
import org.lineageos.pcfiles.shares.ShareStores

/**
 * Folders of a connection kept on this device: the list and each one's state (preferences), the sync itself
 * ([OfflineSyncer], which [OfflineWorker] runs from WorkManager) and its schedule. A folder of a share lands in
 * Cloud/<connection>/<folder> of the user's storage; the sync reads the server itself, without the share mounted.
 */
class OfflineManager(
    private val app: Application,
    private val shares: ShareManager,
    private val storageRoot: () -> String?,
    private val onSynced: (localFolder: String) -> Unit,
) {
    private val prefs = app.getSharedPreferences("offline", Application.MODE_PRIVATE)
    private val work = lazy { WorkManager.getInstance(app) }

    private val _folders = MutableStateFlow(OfflineFolders.parse(prefs.getString(KEY_FOLDERS, "").orEmpty()))
    val folders: StateFlow<OfflineFolders> = _folders.asStateFlow()

    private val _status = MutableStateFlow(readStatuses())
    val status: StateFlow<Map<String, OfflineStatus>> = _status.asStateFlow()

    private val running = MutableStateFlow<Set<String>>(emptySet())

    /** Starts keeping [remotePath] of [connection] offline and schedules its sync. */
    fun add(connection: ShareConnection, remotePath: String, onlyWhileCharging: Boolean) {
        val folder = OfflineFolder(UUID.randomUUID().toString(), connection.id, remotePath, onlyWhileCharging)
        if (_folders.value.has(connection.id, remotePath)) return
        _folders.update { it.add(folder) }
        saveFolders()
        schedule(folder)
        syncNow(folder.id)
    }

    /** The local copy stays where it is: it is an ordinary folder from now on. */
    fun remove(id: String) {
        work.value.cancelUniqueWork(periodicName(id))
        work.value.cancelUniqueWork(nowName(id))
        _folders.update { it.remove(id) }
        _status.update { it - id }
        prefs.edit().remove(KEY_STATUS + id).apply()
        indexFile(id).delete()
        saveFolders()
    }

    fun removeConnection(connectionId: String) {
        _folders.value.items.filter { it.connectionId == connectionId }.forEach { remove(it.id) }
    }

    fun setOnlyWhileCharging(id: String, value: Boolean) {
        _folders.update { it.setOnlyWhileCharging(id, value) }
        saveFolders()
        _folders.value.items.firstOrNull { it.id == id }?.let(::schedule)
    }

    fun syncNow(id: String) {
        val request = OneTimeWorkRequest.Builder(OfflineWorker::class.java)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(Data.Builder().putString(OfflineWorker.KEY_ID, id).build())
            .build()
        work.value.enqueueUniqueWork(nowName(id), ExistingWorkPolicy.REPLACE, request)
    }

    /** The local folder of an offline folder, or null while the storage is not known. */
    fun localFolderOf(folder: OfflineFolder): String? {
        val root = storageRoot() ?: return null
        val connection = shares.repository.connections.value.firstOrNull { it.id == folder.connectionId } ?: return null
        return OfflinePaths.localFolder(root, connection, folder.remotePath)
    }

    /** Blocks; the worker's job. Returns false when it stopped before finishing and should run again. */
    fun runSync(id: String, cancel: CancelToken): Boolean {
        val folder = _folders.value.items.firstOrNull { it.id == id } ?: return true
        val connection = shares.repository.connections.value.firstOrNull { it.id == folder.connectionId } ?: return true
        val local = localFolderOf(folder) ?: return false
        if (!running.compareAndSet(running.value, running.value + id)) return false
        setStatus(id) { it.copy(state = OfflineState.SYNCING) }
        try {
            val store = ShareStores.open(connection, shares.repository.password(connection.id), shares.repository)
            val outcome = store.use { opened ->
                val index = SyncIndexStorage.parse(indexFile(id).takeIf { it.exists() }?.readText().orEmpty())
                OfflineSyncer(opened, File(local), folder.remotePath, ::conflictLabel).run(index, cancel)
            }
            indexFile(id).apply { parentFile?.mkdirs() }.writeText(SyncIndexStorage.encode(outcome.index))
            setStatus(id) {
                OfflineStatus(
                    if (outcome.failures == 0) OfflineState.UP_TO_DATE else OfflineState.FAILED,
                    System.currentTimeMillis(), it.conflicts + outcome.conflicts, outcome.failures,
                )
            }
            onSynced(local)
            return !outcome.isCancelled
        } catch (_: IOException) {
            setStatus(id) { it.copy(state = OfflineState.FAILED) }
            return true
        } finally {
            running.update { it - id }
        }
    }

    private fun schedule(folder: OfflineFolder) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresCharging(folder.onlyWhileCharging)
            .build()
        val request = PeriodicWorkRequest.Builder(OfflineWorker::class.java, PERIOD_HOURS, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setInputData(Data.Builder().putString(OfflineWorker.KEY_ID, folder.id).build())
            .build()
        work.value.enqueueUniquePeriodicWork(periodicName(folder.id), ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private fun setStatus(id: String, change: (OfflineStatus) -> OfflineStatus) {
        val next = change(_status.value[id] ?: OfflineStatus())
        _status.update { it + (id to next) }
        prefs.edit().putString(KEY_STATUS + id, listOf(next.state.name, next.lastSyncAt, next.conflicts, next.failures).joinToString(" ")).apply()
    }

    private fun readStatuses(): Map<String, OfflineStatus> = OfflineFolders.parse(prefs.getString(KEY_FOLDERS, "").orEmpty()).items.associate { folder ->
        val parts = prefs.getString(KEY_STATUS + folder.id, null)?.split(' ').orEmpty()
        folder.id to OfflineStatus(
            // A sync that was running when the app died is waiting for the next run.
            parts.getOrNull(0)?.let { name -> OfflineState.entries.firstOrNull { it.name == name } }?.takeIf { it != OfflineState.SYNCING }
                ?: OfflineState.WAITING,
            parts.getOrNull(1)?.toLongOrNull() ?: 0L, parts.getOrNull(2)?.toIntOrNull() ?: 0, parts.getOrNull(3)?.toIntOrNull() ?: 0,
        )
    }

    private fun saveFolders() = prefs.edit().putString(KEY_FOLDERS, _folders.value.encode()).apply()

    private fun indexFile(id: String) = File(app.filesDir, "offline/$id.index")

    private fun conflictLabel(): String = SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).format(Date())

    private fun periodicName(id: String) = "offline-$id"

    private fun nowName(id: String) = "offline-now-$id"

    private companion object {
        const val KEY_FOLDERS = "folders"
        const val KEY_STATUS = "status."
        const val PERIOD_HOURS = 6L
    }
}
