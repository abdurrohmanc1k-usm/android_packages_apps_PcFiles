package org.lineageos.pcfiles.ui

import android.view.PointerIcon as AndroidPointerIcon
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Eject
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.lineageos.pcfiles.FilesDialog
import org.lineageos.pcfiles.FilesViewModel
import org.lineageos.pcfiles.MenuTarget
import org.lineageos.pcfiles.MtpDevice
import org.lineageos.pcfiles.R
import org.lineageos.pcfiles.core.Location
import org.lineageos.pcfiles.core.OfflineFolder
import org.lineageos.pcfiles.core.OfflinePlace
import org.lineageos.pcfiles.core.OfflineState
import org.lineageos.pcfiles.core.OfflineStatus
import org.lineageos.pcfiles.core.Paths
import org.lineageos.pcfiles.core.Place
import org.lineageos.pcfiles.core.PlaceKind
import org.lineageos.pcfiles.core.Places
import org.lineageos.pcfiles.core.ShareConnection
import org.lineageos.pcfiles.core.folderPath

private val PLACE_SHAPE = RoundedCornerShape(22.dp)

/** The tonal accent of each place's icon tile. */
private val PLACE_ACCENTS: Map<PlaceKind, Accent> = mapOf(
    PlaceKind.RECENT to Accent.TERTIARY,
    PlaceKind.HOME to Accent.PRIMARY,
    PlaceKind.TRASH to Accent.ERROR,
    PlaceKind.VOLUME to Accent.TERTIARY,
    PlaceKind.BOOKMARK to Accent.PRIMARY,
    PlaceKind.OFFLINE to Accent.TERTIARY,
)

/** The header over each section of the sidebar; the first one (places) has none after the title. */
private val SECTION_TITLES: List<Int> = listOf(
    R.string.sidebar_places, R.string.sidebar_devices, R.string.sidebar_bookmarks, R.string.sidebar_network,
    R.string.sidebar_offline,
)
private const val MIN_SIDEBAR = 160
private const val MAX_SIDEBAR = 420

/** The sidebar's sections: standard places, volumes, bookmarks. */
private val SECTIONS: List<Set<PlaceKind>> = listOf(
    setOf(
        PlaceKind.RECENT, PlaceKind.HOME, PlaceKind.DESKTOP, PlaceKind.DOCUMENTS, PlaceKind.DOWNLOADS,
        PlaceKind.PICTURES, PlaceKind.MUSIC, PlaceKind.VIDEOS, PlaceKind.TRASH,
    ),
    setOf(PlaceKind.VOLUME),
    setOf(PlaceKind.BOOKMARK),
    setOf(PlaceKind.SHARE),
    setOf(PlaceKind.OFFLINE),
)

/** The network section is always there: it holds the way to add a connection. */
private val NETWORK_SECTION = SECTIONS.indexOf(setOf(PlaceKind.SHARE))

/** Phones and cameras on USB (MTP) go under the volumes; the section shows when either is there. */
private val DEVICES_SECTION = SECTIONS.indexOf(setOf(PlaceKind.VOLUME))

@Composable
fun Sidebar(vm: FilesViewModel, width: Int) {
    val roots by vm.services.roots.collectAsState()
    val bookmarks by vm.services.settings.bookmarks.collectAsState()
    val shares by vm.services.shares.repository.connections.collectAsState()
    val mounted by vm.services.shares.mounted.collectAsState()
    val working by vm.services.shares.working.collectAsState()
    val mtpDevices by vm.services.mtpDevices.collectAsState()
    val offlineFolders by vm.services.offline.folders.collectAsState()
    val offlinePlaces = remember(roots, shares, offlineFolders) { offlinePlacesOf(vm, offlineFolders.items, shares) }
    val places = remember(roots, bookmarks, shares, offlinePlaces) { Places.build(roots, bookmarks, shares, offlinePlaces) }
    val alwaysShown = setOfNotNull(NETWORK_SECTION, DEVICES_SECTION.takeIf { mtpDevices.isNotEmpty() })
    val current = vm.currentTab?.location
    Column(
        Modifier.width(width.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainer)
            .verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 12.dp),
    ) {
        Row(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Filled.Folder, Accent.PRIMARY, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        SECTIONS.mapIndexed { index, kinds -> index to places.filter { it.kind in kinds } }
            .filter { it.second.isNotEmpty() || it.first in alwaysShown }.forEach { (index, section) ->
            Text(
                stringResource(SECTION_TITLES[index]),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 6.dp),
            )
            section.forEach { place -> PlaceRow(vm, place, place.location == current, mounted, working) }
            if (index == DEVICES_SECTION) mtpDevices.forEach { MtpDeviceRow(vm, it) }
            if (index == NETWORK_SECTION) AddShareRow(vm)
        }
    }
}

@Composable
private fun PlaceRow(vm: FilesViewModel, place: Place, isCurrent: Boolean, mounted: Set<String>, working: Set<String>) {
    val interaction = remember { MutableInteractionSource() }
    val isHovered by interaction.collectIsHoveredAsState()
    var isDropHover by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val background = listOf(isCurrent to colors.secondaryContainer, isDropHover to colors.primaryContainer, isHovered to colors.surfaceContainerHighest)
        .firstOrNull { it.first }?.second ?: Color.Transparent
    val folder = place.location.folderPath
    val isTrash = place.location == Location.Trash
    Column(
        Modifier.fillMaxWidth().clip(PLACE_SHAPE).background(background)
            .hoverable(interaction)
            .clickable { vm.openPlace(place) }
            .otherButtons(
                onSecondary = { position -> vm.openMenu(MenuTarget.PlaceItem(place), position) },
                onMiddle = { vm.openPlace(place, newTab = true) },
            )
            .fileDropTarget(enabled = (folder != null && (place.share?.let { it.id in mounted } ?: true)) || isTrash, onHover = { isDropHover = it }) { uris ->
                folder?.let { vm.drop(uris, it) } ?: vm.dropToTrash(uris)
            }
            .padding(start = 8.dp, end = 4.dp),
    ) {
        Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(placeIcon(place), if (isCurrent) Accent.PRIMARY else PLACE_ACCENTS[place.kind] ?: Accent.NEUTRAL, size = 32.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                placeName(place),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            place.share?.let { share -> ShareState(vm, share, isMounted = share.id in mounted, isWorking = share.id in working) }
            place.root?.takeIf { place.isEjectable }?.let { root ->
                IconButton(onClick = { vm.eject(root) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Eject, contentDescription = stringResource(R.string.action_eject), modifier = Modifier.size(18.dp))
                }
            }
        }
        if (place.kind == PlaceKind.VOLUME) VolumeUsage(vm, place)
        place.offline?.let { OfflineStatusLine(vm, it) }
    }
}

/** The offline folders with a local copy to open: the folder's name, or its connection's for the whole account. */
private fun offlinePlacesOf(vm: FilesViewModel, folders: List<OfflineFolder>, shares: List<ShareConnection>): List<OfflinePlace> =
    folders.mapNotNull { folder ->
        val share = shares.firstOrNull { it.id == folder.connectionId } ?: return@mapNotNull null
        val local = vm.services.offline.localFolderOf(folder) ?: return@mapNotNull null
        OfflinePlace(folder, local, Paths.name(folder.remotePath).takeIf { folder.remotePath != "/" } ?: share.name)
    }

/** What an offline folder is doing: waiting, syncing, when it last synced, and the conflicts kept as two copies. */
@Composable
private fun OfflineStatusLine(vm: FilesViewModel, folder: OfflineFolder) {
    val statuses by vm.services.offline.status.collectAsState()
    val status = statuses[folder.id] ?: OfflineStatus()
    val context = LocalContext.current
    val text = when (status.state) {
        OfflineState.WAITING -> context.getString(R.string.offline_waiting)
        OfflineState.SYNCING -> context.getString(R.string.offline_syncing)
        OfflineState.FAILED -> context.getString(R.string.offline_failed)
        OfflineState.UP_TO_DATE -> context.getString(
            R.string.offline_synced,
            DateUtils.getRelativeTimeSpanString(status.lastSyncAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
        )
    }
    val conflicts = if (status.conflicts > 0) context.resources.getQuantityString(R.plurals.offline_conflicts, status.conflicts, status.conflicts) else ""
    Text(
        listOf(text, conflicts).filter { it.isNotEmpty() }.joinToString(". "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 44.dp, end = 12.dp, bottom = 8.dp),
    )
}

/** A share's state: a spinner while it connects or disconnects, a button to disconnect when it is connected. */
@Composable
private fun ShareState(vm: FilesViewModel, share: ShareConnection, isMounted: Boolean, isWorking: Boolean) {
    if (isWorking) return CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    if (!isMounted) return
    IconButton(onClick = { vm.disconnectShare(share) }, modifier = Modifier.size(32.dp)) {
        Icon(Icons.Filled.LinkOff, contentDescription = stringResource(R.string.action_disconnect), modifier = Modifier.size(18.dp))
    }
}

/** A phone or camera on USB: a click (or a middle click) opens it in DocumentsUI. */
@Composable
private fun MtpDeviceRow(vm: FilesViewModel, device: MtpDevice) {
    val interaction = remember { MutableInteractionSource() }
    val isHovered by interaction.collectIsHoveredAsState()
    val background = MaterialTheme.colorScheme.surfaceContainerHighest.takeIf { isHovered } ?: Color.Transparent
    Row(
        Modifier.fillMaxWidth().clip(PLACE_SHAPE).background(background)
            .hoverable(interaction)
            .clickable { vm.openMtpDevice(device) }
            .otherButtons(onMiddle = { vm.openMtpDevice(device) })
            .padding(start = 8.dp, end = 4.dp).height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(MTP_DEVICE_ICON, Accent.TERTIARY, size = 32.dp)
        Spacer(Modifier.width(12.dp))
        Text(device.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** "Connect to server": opens the connection form. */
@Composable
private fun AddShareRow(vm: FilesViewModel) {
    Row(
        Modifier.fillMaxWidth().clip(PLACE_SHAPE).clickable { vm.dialog = FilesDialog.ShareEditor(null, null) }.padding(start = 8.dp, end = 4.dp).height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(Icons.Filled.Add, Accent.NEUTRAL, size = 32.dp)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.action_connect_to_server), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** How full a volume is, as a thin bar under its name. */
@Composable
private fun VolumeUsage(vm: FilesViewModel, place: Place) {
    val path = place.location.folderPath ?: return
    val space = remember(path) { vm.services.storage.space(path) } ?: return
    if (space.total <= 0) return
    LinearProgressIndicator(
        progress = { 1f - space.free.toFloat() / space.total },
        modifier = Modifier.fillMaxWidth().padding(start = 44.dp, end = 12.dp, bottom = 10.dp).height(6.dp).clip(PILL_SHAPE),
        color = Accent.PRIMARY.colors().strong,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    )
}

/** Dragging the sidebar's edge resizes it; the width is saved when the drag ends. */
@Composable
fun SidebarHandle(vm: FilesViewModel, width: Int, onWidth: (Int) -> Unit) {
    val density = LocalDensity.current
    var dragged by remember { mutableFloatStateOf(width.toFloat()) }
    val state = rememberDraggableState { delta ->
        dragged = (dragged + with(density) { delta.toDp().value }).coerceIn(MIN_SIDEBAR.toFloat(), MAX_SIDEBAR.toFloat())
        onWidth(dragged.toInt())
    }
    Box(
        Modifier.width(6.dp).fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .pointerHoverIcon(PointerIcon(AndroidPointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW))
            .draggable(
                state,
                Orientation.Horizontal,
                onDragStarted = { dragged = width.toFloat() },
                onDragStopped = { vm.setSidebarWidth(dragged.toInt()) },
            ),
    )
}
