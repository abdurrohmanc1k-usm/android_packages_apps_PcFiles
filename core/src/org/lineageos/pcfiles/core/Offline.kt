package org.lineageos.pcfiles.core

/**
 * A folder of a connection kept on this device. [remotePath] is the folder on the server ("/" or "/Photos");
 * [onlyWhileCharging] adds the charger to the network rule (unmetered) the sync always has.
 */
data class OfflineFolder(
    val id: String,
    val connectionId: String,
    val remotePath: String,
    val onlyWhileCharging: Boolean = false,
)

data class OfflineFolders(val items: List<OfflineFolder>) {
    fun find(connectionId: String, remotePath: String): OfflineFolder? =
        items.firstOrNull { it.connectionId == connectionId && it.remotePath == remotePath }

    fun has(connectionId: String, remotePath: String): Boolean = find(connectionId, remotePath) != null

    fun add(folder: OfflineFolder): OfflineFolders =
        if (has(folder.connectionId, folder.remotePath)) this else OfflineFolders(items + folder)

    fun remove(id: String): OfflineFolders = OfflineFolders(items.filterNot { it.id == id })

    fun removeConnection(connectionId: String): OfflineFolders = OfflineFolders(items.filterNot { it.connectionId == connectionId })

    fun setOnlyWhileCharging(id: String, value: Boolean): OfflineFolders =
        OfflineFolders(items.map { if (it.id == id) it.copy(onlyWhileCharging = value) else it })

    fun encode(): String = items.joinToString("\n") { folder ->
        listOf(folder.id, folder.connectionId, folder.remotePath, if (folder.onlyWhileCharging) "1" else "0")
            .joinToString("\t", transform = PercentCoding::encode)
    }

    companion object {
        val EMPTY = OfflineFolders(emptyList())
        private const val FIELDS = 4

        fun parse(text: String): OfflineFolders = OfflineFolders(
            text.lines().filter { it.isNotBlank() }.mapNotNull { line ->
                val parts = line.split('\t').map { PercentCoding.decode(it) ?: return@mapNotNull null }
                parts.takeIf { it.size >= FIELDS }?.let { OfflineFolder(it[0], it[1], it[2], it[3] == "1") }
            },
        )
    }
}

/** Where the local copy of a connection's folder lives: Cloud/<connection>/<folder> in the user's storage. */
object OfflinePaths {
    const val FOLDER = "Cloud"

    fun localFolder(storageRoot: String, connection: ShareConnection, remotePath: String): String {
        val inside = remotePath.trim('/')
        val base = Paths.child(Paths.child(storageRoot, FOLDER), connection.mountName)
        return if (inside.isEmpty()) base else Paths.normalize("$base/$inside")
    }

    /** The folder on the server a path under ~/mnt/<connection> names ("/" for the share's own folder). */
    fun remoteOf(path: String, shareFolder: String): String = Paths.normalize("/" + path.removePrefix(shareFolder))
}

/** What the sidebar says about an offline folder. */
enum class OfflineState { WAITING, SYNCING, UP_TO_DATE, FAILED }

data class OfflineStatus(
    val state: OfflineState = OfflineState.WAITING,
    val lastSyncAt: Long = 0L,
    val conflicts: Int = 0,
    val failures: Int = 0,
)

/** What a file looked like on both sides when they last matched: a side that differs now has changed. */
data class SyncStamp(val remoteModified: Long, val remoteSize: Long, val localModified: Long, val localSize: Long)

/** The last synced state of one folder, by path relative to it ("a/b.txt"). */
object SyncIndexStorage {
    private const val FIELDS = 5

    fun encode(index: Map<String, SyncStamp>): String = index.entries.joinToString("\n") { (path, stamp) ->
        listOf(path, stamp.remoteModified.toString(), stamp.remoteSize.toString(), stamp.localModified.toString(), stamp.localSize.toString())
            .joinToString("\t", transform = PercentCoding::encode)
    }

    fun parse(text: String): Map<String, SyncStamp> = text.lines().filter { it.isNotBlank() }.mapNotNull { line ->
        val parts = line.split('\t').map { PercentCoding.decode(it) ?: return@mapNotNull null }
        val numbers = parts.drop(1).map { it.toLongOrNull() ?: return@mapNotNull null }
        if (parts.size < FIELDS) return@mapNotNull null
        parts[0] to SyncStamp(numbers[0], numbers[1], numbers[2], numbers[3])
    }.toMap()
}

data class LocalFile(val isDirectory: Boolean, val size: Long, val modified: Long)

/** One thing a sync does; [path] is relative to the folder. */
sealed interface SyncStep {
    val path: String

    data class MakeLocalDirectory(override val path: String) : SyncStep

    data class MakeRemoteDirectory(override val path: String) : SyncStep

    data class Download(override val path: String) : SyncStep

    data class Upload(override val path: String) : SyncStep

    /** Both sides already hold the same file: only remember it. */
    data class Adopt(override val path: String) : SyncStep

    data class DeleteLocal(override val path: String) : SyncStep

    /** Both sides changed: the local file is renamed (and uploaded), the server's file comes down under the name. */
    data class KeepBoth(override val path: String) : SyncStep
}

/** Decides what a sync does, from both sides and what the last sync left. Nothing here touches a disk or a server. */
object SyncPlanner {
    fun plan(remote: Map<String, RemoteItem>, local: Map<String, LocalFile>, index: Map<String, SyncStamp>): List<SyncStep> =
        (remote.keys + local.keys).sorted().mapNotNull { path -> stepFor(path, remote[path], local[path], index[path]) }.sortedWith(ORDER)

    /** Folders are made before what goes in them, and removed after it; transfers are in between. */
    private val ORDER: Comparator<SyncStep> = compareBy<SyncStep> { phaseOf(it) }.thenBy { step -> depthOf(step) * directionOf(step) }

    private fun phaseOf(step: SyncStep): Int = when (step) {
        is SyncStep.MakeLocalDirectory, is SyncStep.MakeRemoteDirectory -> 0
        is SyncStep.Download, is SyncStep.Upload, is SyncStep.Adopt, is SyncStep.KeepBoth -> 1
        is SyncStep.DeleteLocal -> 2
    }

    /** Deletions go deepest first, makes shallowest first. */
    private fun directionOf(step: SyncStep): Int = if (step is SyncStep.DeleteLocal) -1 else 1

    private fun depthOf(step: SyncStep): Int = step.path.count { it == '/' }

    private fun stepFor(path: String, remote: RemoteItem?, local: LocalFile?, stamp: SyncStamp?): SyncStep? = when {
        remote != null && local == null -> if (remote.isDirectory) SyncStep.MakeLocalDirectory(path) else SyncStep.Download(path)
        remote == null && local != null -> localOnly(path, local, stamp)
        remote != null && local != null -> both(path, remote, local, stamp)
        else -> null
    }

    private fun localOnly(path: String, local: LocalFile, stamp: SyncStamp?): SyncStep = when {
        stamp == null -> if (local.isDirectory) SyncStep.MakeRemoteDirectory(path) else SyncStep.Upload(path)
        local.isDirectory -> SyncStep.DeleteLocal(path)
        isLocalChanged(local, stamp) -> SyncStep.Upload(path)
        else -> SyncStep.DeleteLocal(path)
    }

    private fun both(path: String, remote: RemoteItem, local: LocalFile, stamp: SyncStamp?): SyncStep? = when {
        remote.isDirectory != local.isDirectory -> SyncStep.KeepBoth(path)
        remote.isDirectory -> SyncStep.Adopt(path).takeIf { stamp == null }
        stamp == null -> if (remote.size == local.size) SyncStep.Adopt(path) else SyncStep.KeepBoth(path)
        else -> bothFiles(path, isRemoteChanged(remote, stamp), isLocalChanged(local, stamp))
    }

    private fun bothFiles(path: String, isRemoteChanged: Boolean, isLocalChanged: Boolean): SyncStep? = when {
        isRemoteChanged && isLocalChanged -> SyncStep.KeepBoth(path)
        isRemoteChanged -> SyncStep.Download(path)
        isLocalChanged -> SyncStep.Upload(path)
        else -> null
    }

    private fun isRemoteChanged(remote: RemoteItem, stamp: SyncStamp) = remote.modified != stamp.remoteModified || remote.size != stamp.remoteSize

    private fun isLocalChanged(local: LocalFile, stamp: SyncStamp) = local.modified != stamp.localModified || local.size != stamp.localSize
}

object OfflineConflicts {
    /** "report.txt" becomes "report (conflict 2026-12-16 10-15).txt"; a taken name gets " 2", " 3" and so on. */
    fun copyName(name: String, label: String, taken: Set<String>): String {
        val (base, extension) = Paths.splitExtension(name)
        val suffix = if (extension.isEmpty()) "" else ".$extension"
        val first = "$base (conflict $label)$suffix"
        if (first !in taken) return first
        return generateSequence(2) { it + 1 }.map { "$base (conflict $label $it)$suffix" }.first { it !in taken }
    }
}
