package org.lineageos.pcfiles.core

/**
 * A storage volume the user can browse: the primary one is the user's own (/storage/emulated/<user>),
 * the others are SD cards, USB drives and other partitions. [id] is the volume id (eject), [uuid] the
 * file system uuid (document ids of other apps). [isDiskMount]: a partition Disks mounted (DiskMounts),
 * which Disks also ejects.
 */
data class StorageRoot(
    val path: String,
    val label: String,
    val isPrimary: Boolean,
    val isRemovable: Boolean,
    val id: String? = null,
    val uuid: String? = null,
    val isDiskMount: Boolean = false,
)

object StorageRoots {
    fun rootFor(path: String, roots: List<StorageRoot>): StorageRoot? =
        roots.filter { Paths.isInside(path, it.path) }.maxByOrNull { it.path.length }

    fun primary(roots: List<StorageRoot>): StorageRoot? = roots.firstOrNull { it.isPrimary }
}

enum class PlaceKind { RECENT, HOME, DESKTOP, DOCUMENTS, DOWNLOADS, PICTURES, MUSIC, VIDEOS, TRASH, VOLUME, BOOKMARK, SHARE, OFFLINE }

/** A sidebar entry. [label] is set for volumes and bookmarks; the other kinds have a fixed text. */
data class Place(
    val kind: PlaceKind,
    val location: Location,
    val label: String? = null,
    val isEjectable: Boolean = false,
    val root: StorageRoot? = null,
    val share: ShareConnection? = null,
    val offline: OfflineFolder? = null,
)

/** An offline folder as the sidebar lists it: its local copy and the name shown. */
data class OfflinePlace(val folder: OfflineFolder, val localPath: String, val label: String)

object Places {
    /** The standard folders of the user's storage (Android's names: Download, Movies; the desktop's Desktop). */
    private val STANDARD_FOLDERS = listOf(
        PlaceKind.DESKTOP to "Desktop",
        PlaceKind.DOCUMENTS to "Documents",
        PlaceKind.DOWNLOADS to "Download",
        PlaceKind.PICTURES to "Pictures",
        PlaceKind.MUSIC to "Music",
        PlaceKind.VIDEOS to "Movies",
    )

    fun build(
        roots: List<StorageRoot>,
        bookmarks: Bookmarks,
        shares: List<ShareConnection> = emptyList(),
        offline: List<OfflinePlace> = emptyList(),
    ): List<Place> {
        val home = StorageRoots.primary(roots)
        val homePlaces = home?.let { buildHomePlaces(it) }.orEmpty()
        val volumes = roots.filterNot { it.isPrimary }.map { root ->
            Place(PlaceKind.VOLUME, Location.Folder(root.path), root.label, isEjectable = root.isRemovable, root = root)
        }
        val marks = bookmarks.items.map { Place(PlaceKind.BOOKMARK, Location.Folder(it.path), it.label) }
        val network = home?.let { buildSharePlaces(it, shares) }.orEmpty()
        return listOf(Place(PlaceKind.RECENT, Location.Recent)) + homePlaces +
            Place(PlaceKind.TRASH, Location.Trash) + volumes + marks + network + offlinePlaces(offline)
    }

    private fun offlinePlaces(offline: List<OfflinePlace>): List<Place> =
        offline.map { Place(PlaceKind.OFFLINE, Location.Folder(it.localPath), it.label, offline = it.folder) }

    /** A saved share is a folder under the user's storage once it is mounted (see [ShareMounts]). */
    private fun buildSharePlaces(home: StorageRoot, shares: List<ShareConnection>): List<Place> = shares.map { share ->
        Place(PlaceKind.SHARE, Location.Folder(ShareMounts.pathFor(home.path, share)), share.name, share = share)
    }

    private fun buildHomePlaces(home: StorageRoot): List<Place> =
        listOf(Place(PlaceKind.HOME, Location.Folder(home.path), root = home)) +
            STANDARD_FOLDERS.map { (kind, name) -> Place(kind, Location.Folder(Paths.child(home.path, name))) }
}
