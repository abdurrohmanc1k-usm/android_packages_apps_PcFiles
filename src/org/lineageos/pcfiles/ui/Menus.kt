package org.lineageos.pcfiles.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkRemove
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Eject
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.WebAsset
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.lineageos.pcfiles.FilesDialog
import org.lineageos.pcfiles.FilesViewModel
import org.lineageos.pcfiles.MenuTarget
import org.lineageos.pcfiles.R
import org.lineageos.pcfiles.ViewSettings
import org.lineageos.pcfiles.core.ClipMode
import org.lineageos.pcfiles.core.FileEntry
import org.lineageos.pcfiles.core.FileTypes
import org.lineageos.pcfiles.core.FilesCommand
import org.lineageos.pcfiles.core.Location
import org.lineageos.pcfiles.core.OfflineFolder
import org.lineageos.pcfiles.core.Place
import org.lineageos.pcfiles.core.PlaceKind
import org.lineageos.pcfiles.core.ShareConnection
import org.lineageos.pcfiles.core.ShareMounts
import org.lineageos.pcfiles.core.StorageRoots
import org.lineageos.pcfiles.core.SortField
import org.lineageos.pcfiles.core.ViewMode
import org.lineageos.pcfiles.core.folderPath

/** A menu row; [label] is already text (some carry an app's name). A null entry in a list is a divider. */
data class MenuEntry(
    val label: String,
    val icon: ImageVector? = null,
    val shortcut: String? = null,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val onClick: () -> Unit,
)

@Composable
fun MenuRows(entries: List<MenuEntry?>, onDone: () -> Unit) {
    entries.dropWhile { it == null }.forEach { entry ->
        if (entry == null) return@forEach HorizontalDivider(Modifier.padding(vertical = 4.dp, horizontal = 12.dp))
        DropdownMenuItem(
            modifier = Modifier.padding(horizontal = 6.dp).clip(RoundedCornerShape(10.dp)),
            text = { Text(entry.label) },
            onClick = {
                onDone()
                entry.onClick()
            },
            enabled = entry.enabled,
            leadingIcon = (entry.icon ?: Icons.Filled.Check.takeIf { entry.checked == true })?.let { icon ->
                { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) }
            },
            trailingIcon = entry.shortcut?.let { keys ->
                { Text(keys, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            },
        )
    }
}

/** The open context menu, at the click. */
@Composable
fun ContextMenuHost(vm: FilesViewModel) {
    val request = vm.menu ?: return
    val entries = menuEntries(vm, request.target)
    Box(Modifier.offset { request.position }) {
        DropdownMenu(
            expanded = true,
            onDismissRequest = { vm.menu = null },
            shape = MENU_SHAPE,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            MenuRows(entries) { vm.menu = null }
        }
    }
}

/** The entries of each kind of context menu. */
private val MENUS: Map<Class<out MenuTarget>, @Composable (FilesViewModel, MenuTarget) -> List<MenuEntry?>> = mapOf(
    MenuTarget.Items::class.java to { vm, _ -> itemEntries(vm, vm.currentPane?.selectedEntries.orEmpty()) },
    MenuTarget.Background::class.java to { vm, _ -> backgroundEntries(vm) },
    MenuTarget.PlaceItem::class.java to { vm, target -> placeEntries(vm, (target as MenuTarget.PlaceItem).place) },
    MenuTarget.Tab::class.java to { vm, target -> tabEntries(vm, (target as MenuTarget.Tab).id) },
    MenuTarget.Folder::class.java to { vm, target -> folderEntries(vm, (target as MenuTarget.Folder).path) },
)

@Composable
private fun menuEntries(vm: FilesViewModel, target: MenuTarget): List<MenuEntry?> = MENUS.getValue(target.javaClass)(vm, target)

@Composable
private fun itemEntries(vm: FilesViewModel, entries: List<FileEntry>): List<MenuEntry?> {
    if (entries.isEmpty()) return emptyList()
    if (vm.currentTab?.location == Location.Trash) return trashItemEntries(vm, entries)
    val context = LocalContext.current
    val single = entries.singleOrNull()
    val singleFile = single?.takeIf { !it.isDirectory }
    val singleFolder = single?.takeIf { it.isDirectory }
    val folders = entries.filter { it.isDirectory }
    val files = entries.filterNot { it.isDirectory }
    val defaultApp = singleFile?.let { vm.services.launcher.defaultApp(it) }
    val isBookmarked = singleFolder?.let { vm.services.settings.bookmarks.value.has(it.path) } == true
    return listOf(
        MenuEntry(defaultApp?.let { context.getString(R.string.action_open_with_app, it.label) } ?: context.getString(R.string.action_open),
            Icons.Filled.FolderOpen.takeIf { singleFolder != null }, "Enter") { vm.openEntries(entries) },
        singleFile?.let { file -> MenuEntry(context.getString(R.string.action_open_with)) { vm.requestOpenWith(file) } },
        MenuEntry(context.getString(R.string.action_open_in_new_tab), Icons.Filled.Tab, "Ctrl+Enter") {
            vm.openEntries(folders, inNewTabs = true)
        }.takeIf { folders.isNotEmpty() },
        singleFolder?.let { MenuEntry(context.getString(R.string.action_open_in_new_window), Icons.Filled.WebAsset) { vm.newWindow(it.path) } },
        null,
        MenuEntry(context.getString(R.string.action_cut), Icons.Filled.ContentCut, "Ctrl+X") { vm.copyEntries(entries, ClipMode.CUT) },
        MenuEntry(context.getString(R.string.action_copy), Icons.Filled.ContentCopy, "Ctrl+C") { vm.copyEntries(entries, ClipMode.COPY) },
        MenuEntry(context.getString(R.string.action_copy_path), Icons.Filled.Link, "Ctrl+Shift+C") { vm.copyPaths(entries.map { it.path }) },
        singleFolder?.takeIf { vm.services.clipboard.value != null }?.let { folder ->
            MenuEntry(context.getString(R.string.action_paste_into), Icons.Filled.ContentPaste) { vm.paste(folder.path) }
        },
        null,
        single?.let { MenuEntry(context.getString(R.string.action_rename), Icons.Filled.DriveFileRenameOutline, "F2") { vm.requestRename(it) } },
        MenuEntry(context.getString(R.string.action_compress), Icons.Filled.Archive) { vm.requestCompress(entries) },
        MenuEntry(context.getString(R.string.action_extract), Icons.Filled.Unarchive) { vm.extract(files) }
            .takeIf { files.isNotEmpty() && files.all { FileTypes.isExtractable(it.name) } },
        MenuEntry(context.getString(R.string.action_share), Icons.Filled.Share) { vm.share(files) }.takeIf { folders.isEmpty() },
        singleFolder?.let { folder ->
            MenuEntry(
                context.getString(if (isBookmarked) R.string.action_remove_bookmark else R.string.action_add_bookmark),
                if (isBookmarked) Icons.Filled.BookmarkRemove else Icons.Filled.BookmarkAdd,
                "Ctrl+D",
            ) { vm.toggleBookmark(folder.path) }
        },
        singleFolder?.takeIf { vm.canKeepOffline(it.path) }?.let { folder -> offlineEntry(vm, folder.path) },
        null,
        MenuEntry(context.getString(R.string.action_trash), Icons.Filled.Delete, "Delete") { vm.trash(entries.map { it.path }) },
        MenuEntry(context.getString(R.string.action_delete_forever), Icons.Filled.DeleteForever, "Shift+Delete") { vm.requestDelete(entries) },
        null,
        MenuEntry(context.getString(R.string.action_properties), Icons.Filled.Info, "Ctrl+I") { vm.showProperties(entries) },
    )
}

@Composable
private fun trashItemEntries(vm: FilesViewModel, entries: List<FileEntry>): List<MenuEntry?> {
    val context = LocalContext.current
    return listOf(
        MenuEntry(context.getString(R.string.action_restore), Icons.Filled.Restore) { vm.restore(entries) },
        MenuEntry(context.getString(R.string.action_delete_forever), Icons.Filled.DeleteForever, "Delete") { vm.requestDelete(entries) },
        null,
        MenuEntry(context.getString(R.string.action_properties), Icons.Filled.Info) { vm.showProperties(entries) },
    )
}

@Composable
private fun backgroundEntries(vm: FilesViewModel): List<MenuEntry?> {
    val context = LocalContext.current
    val location = vm.currentTab?.location ?: return emptyList()
    val view = vm.services.settings.view.value
    val folder = location.folderPath
    val trashEntries = listOf(
        MenuEntry(context.getString(R.string.action_empty_trash), Icons.Filled.DeleteSweep) { vm.requestEmptyTrash() },
        null,
    ).takeIf { location == Location.Trash }.orEmpty()
    val folderEntries = folder?.let {
        listOf(
            MenuEntry(context.getString(R.string.action_new_folder), Icons.Filled.CreateNewFolder, "Ctrl+Shift+N") {
                vm.run(FilesCommand.NEW_FOLDER)
            },
            MenuEntry(context.getString(R.string.action_paste), Icons.Filled.ContentPaste, "Ctrl+V", enabled = vm.canPaste()) { vm.paste(folder) },
            null,
        )
    }.orEmpty()
    return trashEntries + folderEntries + listOf(
        MenuEntry(context.getString(R.string.action_select_all), Icons.Filled.SelectAll, "Ctrl+A") { vm.run(FilesCommand.SELECT_ALL) },
        MenuEntry(context.getString(R.string.action_show_hidden), shortcut = "Ctrl+H", checked = view.showHidden) {
            vm.run(FilesCommand.SHOW_HIDDEN)
        },
        MenuEntry(context.getString(R.string.action_reload), Icons.Filled.Refresh, "F5") { vm.run(FilesCommand.RELOAD) },
        null,
        folder?.let { MenuEntry(context.getString(R.string.action_open_in_new_window), Icons.Filled.WebAsset, "Ctrl+N") { vm.newWindow(it) } },
        folder?.let { MenuEntry(context.getString(R.string.action_properties), Icons.Filled.Info, "Ctrl+I") { vm.showFolderProperties(it) } },
    )
}

@Composable
private fun placeEntries(vm: FilesViewModel, place: Place): List<MenuEntry?> {
    val context = LocalContext.current
    val folder = place.location.folderPath
    val open = listOf(
        MenuEntry(context.getString(R.string.action_open), Icons.Filled.FolderOpen) { vm.openPlace(place) },
        MenuEntry(context.getString(R.string.action_open_in_new_tab), Icons.Filled.Tab) { vm.openPlace(place, newTab = true) },
        folder?.takeIf { place.share == null }?.let { MenuEntry(context.getString(R.string.action_open_in_new_window), Icons.Filled.WebAsset) { vm.newWindow(it) } },
    )
    val bookmark = listOf(
        null,
        MenuEntry(context.getString(R.string.action_rename_bookmark), Icons.Filled.Edit) {
            vm.dialog = FilesDialog.RenameBookmark(folder.orEmpty(), place.label.orEmpty())
        },
        MenuEntry(context.getString(R.string.action_remove_bookmark), Icons.Filled.BookmarkRemove) { folder?.let(vm::toggleBookmark) },
    ).takeIf { place.kind == PlaceKind.BOOKMARK }.orEmpty()
    val share = place.share?.let { shareEntries(vm, it) }.orEmpty()
    val offline = place.offline?.let { offlineFolderEntries(vm, it) }.orEmpty()
    val eject = listOfNotNull(
        place.root?.takeIf { place.isEjectable }?.let { root -> MenuEntry(context.getString(R.string.action_eject), Icons.Filled.Eject) { vm.eject(root) } },
    )
    val trash = listOf(
        null,
        MenuEntry(context.getString(R.string.action_empty_trash), Icons.Filled.DeleteSweep) { vm.requestEmptyTrash() },
    ).takeIf { place.kind == PlaceKind.TRASH }.orEmpty()
    val properties = listOfNotNull(
        folder?.let { MenuEntry(context.getString(R.string.action_properties), Icons.Filled.Info) { vm.showFolderProperties(it) } },
    )
    return open + bookmark + share + offline + eject + trash + listOf(null) + properties.takeIf { place.share == null }.orEmpty()
}

/** Keep a folder of a connection on this device, or stop keeping it. */
@Composable
private fun offlineEntry(vm: FilesViewModel, path: String): MenuEntry {
    val context = LocalContext.current
    val isOffline = vm.isOffline(path)
    return MenuEntry(
        context.getString(if (isOffline) R.string.action_stop_offline else R.string.action_keep_offline),
        Icons.Filled.CloudDone,
    ) { vm.toggleOffline(path) }
}

/** Sync now, the charger rule and stopping, for an offline folder of the sidebar. */
@Composable
private fun offlineFolderEntries(vm: FilesViewModel, folder: OfflineFolder): List<MenuEntry?> {
    val context = LocalContext.current
    return listOf(
        null,
        MenuEntry(context.getString(R.string.action_sync_now), Icons.Filled.Refresh) { vm.syncOffline(folder) },
        MenuEntry(context.getString(R.string.action_offline_charging), checked = folder.onlyWhileCharging) {
            vm.setOfflineWhileCharging(folder, !folder.onlyWhileCharging)
        },
        MenuEntry(context.getString(R.string.action_stop_offline), Icons.Filled.CloudOff) { vm.stopOffline(folder) },
    )
}

/** Connect or disconnect, edit and forget a saved share. */
@Composable
private fun shareEntries(vm: FilesViewModel, share: ShareConnection): List<MenuEntry?> {
    val context = LocalContext.current
    val isMounted = share.id in vm.services.shares.mounted.value
    val toggle = if (isMounted) {
        MenuEntry(context.getString(R.string.action_disconnect), Icons.Filled.LinkOff) { vm.disconnectShare(share) }
    } else {
        MenuEntry(context.getString(R.string.action_connect), Icons.Filled.Link) { vm.connectShare(share) }
    }
    val root = StorageRoots.primary(vm.roots)?.path?.let { ShareMounts.pathFor(it, share) }
    val keep = root?.takeIf { isMounted && vm.canKeepOffline(it) }?.let { offlineEntry(vm, it) }
    return listOf(
        null,
        toggle,
        keep,
        MenuEntry(context.getString(R.string.action_edit_connection), Icons.Filled.Edit) { vm.dialog = FilesDialog.ShareEditor(share, share) },
        MenuEntry(context.getString(R.string.action_forget_connection), Icons.Filled.Delete) { vm.requestForgetShare(share) },
    )
}

@Composable
private fun folderEntries(vm: FilesViewModel, path: String): List<MenuEntry?> {
    val context = LocalContext.current
    val isBookmarked = vm.services.settings.bookmarks.value.has(path)
    return listOf(
        MenuEntry(context.getString(R.string.action_open_in_new_tab), Icons.Filled.Tab) { vm.openTab(Location.Folder(path)) },
        MenuEntry(context.getString(R.string.action_open_in_new_window), Icons.Filled.WebAsset) { vm.newWindow(path) },
        MenuEntry(context.getString(R.string.action_copy_path), Icons.Filled.Link) { vm.copyPaths(listOf(path)) },
        MenuEntry(context.getString(R.string.action_paste_into), Icons.Filled.ContentPaste, enabled = vm.services.clipboard.value != null) {
            vm.paste(path)
        },
        MenuEntry(context.getString(if (isBookmarked) R.string.action_remove_bookmark else R.string.action_add_bookmark)) { vm.toggleBookmark(path) },
        null,
        MenuEntry(context.getString(R.string.action_properties), Icons.Filled.Info) {
            vm.showFolderProperties(path)
        },
    )
}

@Composable
private fun tabEntries(vm: FilesViewModel, id: Long): List<MenuEntry?> {
    val context = LocalContext.current
    return listOf(
        MenuEntry(context.getString(R.string.action_new_tab), Icons.Filled.Tab, "Ctrl+T") { vm.run(FilesCommand.NEW_TAB) },
        MenuEntry(context.getString(R.string.action_reopen_tab), shortcut = "Ctrl+Shift+T", enabled = vm.tabs.closed.isNotEmpty()) {
            vm.run(FilesCommand.REOPEN_TAB)
        },
        MenuEntry(context.getString(R.string.action_move_tab_to_window), Icons.Filled.WebAsset, enabled = vm.tabs.tabs.size > 1) {
            vm.detachTab(id)
        },
        null,
        MenuEntry(context.getString(R.string.action_close_other_tabs), enabled = vm.tabs.tabs.size > 1) { vm.closeOtherTabs(id) },
        MenuEntry(context.getString(R.string.action_close_tab), shortcut = "Ctrl+W") { vm.closeTab(id) },
    )
}

/** Sorting, zoom and hidden files. */
@Composable
fun viewMenuEntries(vm: FilesViewModel, view: ViewSettings): List<MenuEntry?> {
    val context = LocalContext.current
    val sorts = listOf(SortField.NAME, SortField.SIZE, SortField.TYPE, SortField.MODIFIED).map { field ->
        MenuEntry(context.getString(COLUMN_NAMES.getValue(field)), checked = view.sort.field == field) { vm.setSortField(field) }
    }
    return sorts + listOf(
        MenuEntry(context.getString(R.string.action_sort_reversed), checked = view.sort.descending) { vm.setSortDescending(!view.sort.descending) },
        null,
        MenuEntry(context.getString(R.string.action_list_view), shortcut = "Ctrl+1", checked = view.viewMode == ViewMode.LIST) {
            vm.setViewMode(ViewMode.LIST)
        },
        MenuEntry(context.getString(R.string.action_grid_view), shortcut = "Ctrl+2", checked = view.viewMode == ViewMode.GRID) {
            vm.setViewMode(ViewMode.GRID)
        },
        MenuEntry(context.getString(R.string.action_zoom_in), Icons.Filled.ZoomIn, "Ctrl++") { vm.run(FilesCommand.ZOOM_IN) },
        MenuEntry(context.getString(R.string.action_zoom_out), Icons.Filled.ZoomOut, "Ctrl+-") { vm.run(FilesCommand.ZOOM_OUT) },
        MenuEntry(context.getString(R.string.action_zoom_reset), shortcut = "Ctrl+0") { vm.run(FilesCommand.ZOOM_RESET) },
        null,
        MenuEntry(context.getString(R.string.action_show_hidden), shortcut = "Ctrl+H", checked = view.showHidden) {
            vm.run(FilesCommand.SHOW_HIDDEN)
        },
    )
}

/** Windows, tabs, undo and help. */
@Composable
fun mainMenuEntries(vm: FilesViewModel): List<MenuEntry?> {
    val context = LocalContext.current
    val folder = vm.currentFolder
    val isBookmarked = folder?.let { vm.services.settings.bookmarks.value.has(it) } == true
    return listOf(
        MenuEntry(context.getString(R.string.action_new_window), Icons.AutoMirrored.Filled.OpenInNew, "Ctrl+N") { vm.run(FilesCommand.NEW_WINDOW) },
        MenuEntry(context.getString(R.string.action_new_tab), Icons.Filled.Tab, "Ctrl+T") { vm.run(FilesCommand.NEW_TAB) },
        MenuEntry(context.getString(R.string.action_new_folder), Icons.Filled.CreateNewFolder, "Ctrl+Shift+N", enabled = folder != null) {
            vm.run(FilesCommand.NEW_FOLDER)
        },
        null,
        MenuEntry(context.getString(R.string.action_undo), Icons.AutoMirrored.Filled.Undo, "Ctrl+Z",
            enabled = vm.services.undo.value.steps.isNotEmpty()) { vm.run(FilesCommand.UNDO) },
        folder?.let {
            MenuEntry(
                context.getString(if (isBookmarked) R.string.action_remove_bookmark else R.string.action_add_bookmark),
                if (isBookmarked) Icons.Filled.BookmarkRemove else Icons.Filled.BookmarkAdd,
                "Ctrl+D",
            ) { vm.toggleBookmark(it) }
        },
        MenuEntry(context.getString(R.string.action_sidebar), shortcut = "F9", checked = vm.services.settings.view.value.sidebarVisible) {
            vm.run(FilesCommand.TOGGLE_SIDEBAR)
        },
        null,
        MenuEntry(context.getString(R.string.action_shortcuts), Icons.Filled.Keyboard) {
            vm.dialog = FilesDialog.Shortcuts
        },
    )
}
