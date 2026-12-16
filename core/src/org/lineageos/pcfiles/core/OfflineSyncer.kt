package org.lineageos.pcfiles.core

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** What a sync left: the new index to save, and how it went. */
data class SyncOutcome(
    val index: Map<String, SyncStamp>,
    val transferred: Int,
    val conflicts: Int,
    val failures: Int,
    val isCancelled: Boolean,
)

/**
 * Syncs one offline folder: [remoteRoot] on the server ([store]) with [localRoot] on this device. Files that
 * changed on one side go to the other; files that changed on both stay as two copies (the local one is renamed,
 * see [OfflineConflicts]) and both go to the server. A file deleted on the server is deleted here when it was not
 * changed here; a file deleted here comes back (nothing is removed from the server by a sync).
 */
class OfflineSyncer(
    private val store: ShareStore,
    private val localRoot: File,
    private val remoteRoot: String,
    private val conflictLabel: () -> String,
) {
    fun run(index: Map<String, SyncStamp>, cancel: CancelToken, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): SyncOutcome {
        localRoot.mkdirs()
        val remote = scanRemote(cancel)
        val steps = SyncPlanner.plan(remote, scanLocal(), index)
        val run = Run(remote, index.toMutableMap())
        try {
            steps.forEachIndexed { position, step ->
                cancel.check()
                onProgress(position, steps.size)
                run.apply(step)
            }
        } catch (_: CancelledException) {
            return run.outcome(isCancelled = true)
        }
        onProgress(steps.size, steps.size)
        return run.outcome(isCancelled = false)
    }

    private inner class Run(val remote: Map<String, RemoteItem>, val index: MutableMap<String, SyncStamp>) {
        var transferred = 0
        var conflicts = 0
        var failures = 0

        fun outcome(isCancelled: Boolean) = SyncOutcome(index.toMap(), transferred, conflicts, failures, isCancelled)

        fun apply(step: SyncStep) {
            try {
                ACTIONS.getValue(step.javaClass)(this, step)
            } catch (error: IOException) {
                failures++
            }
        }

        fun makeLocalDirectory(path: String) {
            if (!localFile(path).let { it.isDirectory || it.mkdirs() }) throw IOException("Cannot create $path")
            index[path] = stampOf(path)
        }

        fun makeRemoteDirectory(path: String) {
            makeRemoteDirectories(path)
            index[path] = stampOf(path)
        }

        fun download(path: String) {
            val item = remote.getValue(path)
            downloadTo(item, path)
            transferred++
        }

        private fun downloadTo(item: RemoteItem, path: String) {
            val target = localFile(path)
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, PART_PREFIX + target.name)
            try {
                StoreFiles.download(store, remotePath(path), item.size, part)
                part.setLastModified(item.modified.takeIf { it > 0 } ?: System.currentTimeMillis())
                if (target.exists() && !target.delete()) throw IOException("Cannot replace $path")
                if (!part.renameTo(target)) throw IOException("Cannot write $path")
            } finally {
                part.delete()
            }
            index[path] = SyncStamp(item.modified, item.size, target.lastModified(), target.length())
        }

        fun upload(path: String) {
            val file = localFile(path)
            parentOf(path)?.let(::makeRemoteDirectories)
            store.write(remotePath(path), file)
            index[path] = stampOf(path, file)
            transferred++
        }

        fun adopt(path: String) {
            index[path] = stampOf(path)
        }

        fun deleteLocal(path: String) {
            val file = localFile(path)
            val isEmptyFolder = file.isDirectory && file.list().orEmpty().isEmpty()
            if (file.isFile && !file.delete()) throw IOException("Cannot delete $path")
            if (isEmptyFolder && !file.delete()) throw IOException("Cannot delete $path")
            if (file.exists()) return
            index.remove(path)
        }

        fun keepBoth(path: String) {
            val file = localFile(path)
            val siblings = file.parentFile?.list().orEmpty().toSet() + remote.keys.filter { parentOf(it) == parentOf(path) }.map { it.substringAfterLast('/') }
            val copyName = OfflineConflicts.copyName(file.name, conflictLabel(), siblings)
            val copyPath = listOfNotNull(parentOf(path), copyName).joinToString("/")
            if (!file.renameTo(localFile(copyPath))) throw IOException("Cannot rename $path")
            index.remove(path)
            conflicts++
            val item = remote.getValue(path)
            if (item.isDirectory) makeLocalDirectory(path) else downloadTo(item, path)
            upload(copyPath)
        }

        private fun stampOf(path: String, file: File = localFile(path)): SyncStamp {
            val item = runCatching { store.stat(remotePath(path)) }.getOrNull()
            return SyncStamp(item?.modified ?: 0L, item?.size ?: 0L, file.lastModified(), file.length())
        }

        /** The folders above [path] on the server, made when missing. */
        private fun makeRemoteDirectories(path: String) {
            val parts = path.split('/').filter { it.isNotEmpty() }
            parts.indices.map { parts.take(it + 1).joinToString("/") }.forEach { folder ->
                if (store.stat(remotePath(folder)) == null) store.makeDirectory(remotePath(folder))
            }
        }
    }

    private fun localFile(path: String) = File(localRoot, path)

    private fun remotePath(path: String) = Paths.normalize("$remoteRoot/$path")

    private fun parentOf(path: String): String? = path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }

    private fun scanRemote(cancel: CancelToken): Map<String, RemoteItem> {
        val found = linkedMapOf<String, RemoteItem>()
        val pending = ArrayDeque<String>().apply { add("") }
        while (pending.isNotEmpty()) {
            cancel.check()
            val folder = pending.removeFirst()
            val items = try {
                store.list(remotePath(folder))
            } catch (error: FileNotFoundException) {
                if (folder.isEmpty()) throw error else continue
            }
            items.filterNot { it.name.startsWith(PART_PREFIX) }.forEach { item ->
                val path = if (folder.isEmpty()) item.name else "$folder/${item.name}"
                found[path] = item
                if (item.isDirectory) pending.add(path)
            }
        }
        return found
    }

    private fun scanLocal(): Map<String, LocalFile> {
        val found = linkedMapOf<String, LocalFile>()
        fun walk(dir: File, prefix: String) {
            dir.listFiles().orEmpty().filterNot { it.name.startsWith(PART_PREFIX) || it.isSymlink() }.forEach { file ->
                val path = prefix + file.name
                found[path] = LocalFile(file.isDirectory, if (file.isDirectory) 0L else file.length(), file.lastModified())
                if (file.isDirectory) walk(file, "$path/")
            }
        }
        walk(localRoot, "")
        return found
    }

    private companion object {
        const val PART_PREFIX = ".pcfiles-part-"

        val ACTIONS: Map<Class<out SyncStep>, (Run, SyncStep) -> Unit> = mapOf(
            SyncStep.MakeLocalDirectory::class.java to { run, step -> run.makeLocalDirectory(step.path) },
            SyncStep.MakeRemoteDirectory::class.java to { run, step -> run.makeRemoteDirectory(step.path) },
            SyncStep.Download::class.java to { run, step -> run.download(step.path) },
            SyncStep.Upload::class.java to { run, step -> run.upload(step.path) },
            SyncStep.Adopt::class.java to { run, step -> run.adopt(step.path) },
            SyncStep.DeleteLocal::class.java to { run, step -> run.deleteLocal(step.path) },
            SyncStep.KeepBoth::class.java to { run, step -> run.keepBoth(step.path) },
        )
    }
}

/** Whole-file transfers on a [ShareStore], the way an app (not the kernel) needs them. */
object StoreFiles {
    private const val PIECE = 1024 * 1024

    /** Reads [path] ([size] bytes, as listed) into [target] in pieces. */
    fun download(store: ShareStore, path: String, size: Long, target: File) {
        target.outputStream().use { out ->
            var offset = 0L
            while (offset < size) {
                val piece = store.read(path, offset, minOf(PIECE.toLong(), size - offset).toInt())
                if (piece.isEmpty()) throw IOException("Short read of $path")
                out.write(piece)
                offset += piece.size
            }
        }
    }
}
