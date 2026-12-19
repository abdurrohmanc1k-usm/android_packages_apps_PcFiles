package org.lineageos.pcfiles.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lineageos.pcfiles.FilesViewModel
import org.lineageos.pcfiles.FocusTarget
import org.lineageos.pcfiles.PaneState
import org.lineageos.pcfiles.R
import org.lineageos.pcfiles.UiMessage
import org.lineageos.pcfiles.ViewSettings
import org.lineageos.pcfiles.core.Location
import org.lineageos.pcfiles.core.Shortcuts
import org.lineageos.pcfiles.core.TypeToSearch

@Composable
fun FilesScreen(vm: FilesViewModel) {
    val context = LocalContext.current
    val activity = context as Activity
    val view by vm.services.settings.view.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val contentFocus = remember { FocusRequester() }
    val header = remember { HeaderFocus(FocusRequester(), FocusRequester()) }
    val focusTargets = remember { mapOf(FocusTarget.CONTENT to contentFocus, FocusTarget.LOCATION to header.location, FocusTarget.SEARCH to header.search) }
    var sidebarWidth by remember { mutableIntStateOf(view.sidebarWidth) }

    LaunchedEffect(Unit) { for (action in vm.activityActions) action(activity) }
    LaunchedEffect(Unit) { for (message in vm.messages) snackbar.showSnackbar(textOf(context, message)) }
    LaunchedEffect(Unit) {
        vm.focusRequests.trySend(FocusTarget.CONTENT)
        for (target in vm.focusRequests) {
            withFrameNanos {}
            runCatching { focusTargets.getValue(target).requestFocus() }
        }
    }
    LaunchedEffect(view.sidebarWidth) { sidebarWidth = view.sidebarWidth }

    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer).onPreviewKeyEvent { handleKey(vm, it) }
            .tabDropTarget(vm, vm.tabDrops),
    ) {
        // Clear of the system bars: the top status bar of the two-bar layout covers a maximized or fullscreen
        // window. The context menu stays outside, its position is in window coordinates.
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            if (!vm.hasAccess) {
                AccessScreen(vm)
            } else {
                Row(Modifier.fillMaxSize()) {
                    if (view.sidebarVisible) {
                        Sidebar(vm, sidebarWidth)
                        SidebarHandle(vm, sidebarWidth) { sidebarWidth = it }
                    }
                    MainColumn(vm, view, header, contentFocus, Modifier.weight(1f))
                }
            }
        }
        ContextMenuHost(vm)
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing))
    }
    FilesDialogs(vm)
}

@Composable
private fun MainColumn(vm: FilesViewModel, view: ViewSettings, header: HeaderFocus, contentFocus: FocusRequester, modifier: Modifier) {
    Column(modifier.fillMaxSize().padding(top = 4.dp, end = 4.dp, bottom = 4.dp)) {
        TabBar(vm)
        HeaderBar(vm, view, header)
        val tab = vm.currentTab ?: return@Column
        val pane = vm.paneFor(tab.id)
        Column(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)) {
            if (pane.isLoading || pane.isSearching) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            if (tab.location == Location.Trash) TrashBar(vm, pane)
            FolderContent(vm, pane, view, contentFocus, Modifier.weight(1f))
            StatusBar(pane)
        }
    }
}

/** Above the trash: restore or delete what is selected, or empty it all. */
@Composable
private fun TrashBar(vm: FilesViewModel, pane: PaneState) {
    val selected = pane.selectedEntries
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.trash_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { vm.restore(selected) }, enabled = selected.isNotEmpty()) {
            Icon(Icons.Filled.Restore, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.action_restore))
        }
        TextButton(onClick = { vm.requestDelete(selected) }, enabled = selected.isNotEmpty()) {
            Icon(Icons.Filled.DeleteForever, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.action_delete))
        }
        FilledTonalButton(onClick = vm::requestEmptyTrash, enabled = pane.entries.isNotEmpty()) {
            Icon(Icons.Filled.DeleteSweep, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.action_empty_trash_short))
        }
    }
}

private fun textOf(context: android.content.Context, message: UiMessage): String {
    if (message.plural != 0) return context.resources.getQuantityString(message.plural, message.quantity, message.quantity)
    return context.getString(message.text, *message.args.toTypedArray())
}

/**
 * Shortcuts first (only window keys while a text field has the keyboard), then arrows over the items,
 * then a printable key starts a search with it.
 */
private fun handleKey(vm: FilesViewModel, event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val command = event.toChord()?.let { Shortcuts.commandFor(it, vm.isTyping) }
    if (command != null) {
        vm.run(command)
        return true
    }
    if (vm.isTyping || vm.menu != null) return false
    val nav = NAV_KEYS[event.key]?.takeIf { !event.isCtrlPressed && !event.isAltPressed }
    if (nav != null) {
        vm.moveFocus(nav, event.isShiftPressed, vm.gridColumns, vm.pageRows)
        return true
    }
    val codePoint = event.utf16CodePoint
    if (!TypeToSearch.startsSearch(codePoint, event.isCtrlPressed, event.isAltPressed)) return false
    vm.startSearch(vm.currentPane?.search.orEmpty() + String(Character.toChars(codePoint)))
    return true
}
