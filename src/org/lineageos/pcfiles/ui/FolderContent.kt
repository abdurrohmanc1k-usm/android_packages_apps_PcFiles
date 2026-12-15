package org.lineageos.pcfiles.ui

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.lineageos.pcfiles.FilesViewModel
import org.lineageos.pcfiles.MenuTarget
import org.lineageos.pcfiles.PaneState
import org.lineageos.pcfiles.ViewSettings
import org.lineageos.pcfiles.core.Box as ItemBox
import org.lineageos.pcfiles.core.DragSelect
import org.lineageos.pcfiles.core.FileEntry
import org.lineageos.pcfiles.core.Location
import org.lineageos.pcfiles.core.RubberBand
import org.lineageos.pcfiles.core.Selection
import org.lineageos.pcfiles.core.ViewMode
import org.lineageos.pcfiles.core.folderPath

private val ITEM_VIEWS: Map<ViewMode, @Composable (FilesViewModel, PaneState, ItemLook, ItemGestureHandlers, (ItemLayout) -> Unit) -> Unit> =
    mapOf(
        ViewMode.LIST to { vm, pane, look, handlers, register -> FileListView(vm, pane, look, handlers, register) },
        ViewMode.GRID to { vm, pane, look, handlers, register -> FileGridView(vm, pane, look, handlers, register) },
    )

/** What a list or grid knows about its items on screen, for hit tests and the selection rectangle. */
interface ItemLayout {
    /** Where the item area is in the window; gesture positions are relative to it. */
    val originInRoot: Offset

    fun indexAt(position: Offset): Int?

    fun visibleBoxes(): Map<Int, ItemBox>

    suspend fun reveal(index: Int)

    /** Scrolls by [delta] pixels (a touch drag select at the edge). */
    suspend fun scrollBy(delta: Float)
}

/** Everything the list and the grid draw an item with. */
class ItemLook(
    val selection: Selection,
    val isCut: (String) -> Boolean,
    val iconSize: Int,
    val showPreviews: Boolean,
    val onDropInto: (FileEntry, List<Uri>) -> Unit,
)

@Composable
fun FolderContent(vm: FilesViewModel, pane: PaneState, view: ViewSettings, focus: FocusRequester, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val androidView = LocalView.current
    val colors = MaterialTheme.colorScheme
    val clipboard by vm.services.clipboard.collectAsState()
    var origin by remember { mutableStateOf(Offset.Zero) }
    var band by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    var bandBase by remember { mutableStateOf(Selection.NONE) }
    var rangeBase by remember { mutableStateOf(Selection.NONE) }
    val haptics = LocalHapticFeedback.current
    var pressedWasSelected by remember { mutableStateOf(false) }
    var isDropHover by remember { mutableStateOf(false) }
    val layoutHolder = remember { arrayOfNulls<ItemLayout>(1) }
    val entries = pane.entries

    fun pathAt(index: Int?): String? = index?.let { entries.getOrNull(it)?.path }

    fun openMenuAt(index: Int?, position: Offset) {
        focus.requestFocus()
        val path = pathAt(index)
        if (path != null && !pane.selection.isSelected(path)) vm.click(path, ctrl = false, shift = false)
        if (path == null) vm.clearSelection()
        val target = path?.let { MenuTarget.Items } ?: MenuTarget.Background
        val area = layoutHolder[0]?.originInRoot ?: origin
        vm.openMenu(target, IntOffset((area.x + position.x).toInt(), (area.y + position.y).toInt()))
    }

    // Touch (DocumentsUI's model): a tap opens, or toggles in selection mode; a long press selects and starts it.
    fun onTap(index: Int?) {
        focus.requestFocus()
        val entry = index?.let { entries.getOrNull(it) } ?: return vm.clearSelection()
        if (pane.selection.isSelectionMode) return vm.setSelection(pane.selection.touchToggle(entry.path))
        vm.openEntries(listOf(entry))
    }

    // Empty space opens its menu (#283); selected items are dragged, or their menu opens when the finger lifts.
    fun onHold(index: Int?, position: Offset): Hold {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val path = pathAt(index) ?: return Hold.DONE.also { openMenuAt(null, position) }
        focus.requestFocus()
        if (pane.selection.isSelected(path)) return Hold.DRAG_ITEMS
        rangeBase = pane.selection.touchHold(path)
        vm.setSelection(rangeBase)
        return Hold.SELECT_RANGE
    }

    val handlers = ItemGestureHandlers(
        onPress = { index, mods ->
            focus.requestFocus()
            val path = pathAt(index)
            pressedWasSelected = path != null && pane.selection.isSelected(path)
            if (path == null) return@ItemGestureHandlers
            if (mods.ctrl || mods.shift || !pressedWasSelected) vm.click(path, mods.ctrl, mods.shift)
        },
        onClick = { index, mods ->
            val path = pathAt(index)
            if (path == null && !mods.ctrl) vm.clearSelection()
            if (path != null && pressedWasSelected && !mods.ctrl && !mods.shift) vm.click(path, ctrl = false, shift = false)
        },
        onDoubleClick = { index -> entries.getOrNull(index)?.let { vm.openEntries(listOf(it)) } },
        onMiddleClick = { index ->
            entries.getOrNull(index ?: -1)?.takeIf { it.isDirectory }?.let { vm.openTab(Location.Folder(it.path), select = false) }
        },
        onSecondaryClick = ::openMenuAt,
        onDragItem = { index ->
            val path = pathAt(index)
            if (path != null && !pane.selection.isSelected(path)) vm.click(path, ctrl = false, shift = false)
            val dragged = pane.selectedEntries
            val label = dragged.singleOrNull()?.name ?: formatItems(context, dragged.size)
            startFileDrag(androidView, dragged, label, DragColors(colors.primaryContainer.toArgb(), colors.onPrimaryContainer.toArgb()), vm)
        },
        onBand = { start, end, mods ->
            if (band == null) bandBase = pane.selection
            band = start to end
            val rect = ItemBox.spanning(start.x, start.y, end.x, end.y)
            val boxes = layoutHolder[0]?.visibleBoxes().orEmpty().mapNotNull { (i, box) -> pathAt(i)?.let { it to box } }.toMap()
            vm.setSelection(RubberBand.apply(bandBase, RubberBand.hits(rect, boxes), additive = mods.ctrl))
        },
        onBandEnd = { band = null },
        onZoom = { steps -> vm.services.settings.updateView { v -> v.withZoom(if (steps > 0) v.zoom.zoomIn() else v.zoom.zoomOut()) } },
        onTap = ::onTap,
        onHold = ::onHold,
        onDragSelect = { from, to -> vm.setSelection(DragSelect.apply(rangeBase, pane.paths, from, to)) },
    )

    val look = ItemLook(
        selection = pane.selection,
        isCut = { path -> clipboard?.isCut(path) == true },
        iconSize = view.zoom.iconSize,
        showPreviews = true,
        onDropInto = { entry, uris -> vm.drop(uris, entry.path) },
    )
    val folder = pane.location?.folderPath
    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInRoot() }
            .fileDropTarget(enabled = folder != null, onHover = { isDropHover = it }) { uris -> folder?.let { vm.drop(uris, it) } }
            .focusRequester(focus)
            .onFocusChanged { if (it.isFocused) vm.isTyping = false }
            .focusable(),
    ) {
        val register: (ItemLayout) -> Unit = { layoutHolder[0] = it }
        ITEM_VIEWS.getValue(view.viewMode)(vm, pane, look, handlers, register)
        band?.let { (start, end) ->
            val shift = (layoutHolder[0]?.originInRoot ?: origin) - origin
            SelectionBand(start + shift, end + shift)
        }
        if (isDropHover) DropOutline()
        EmptyState(vm, pane)
    }
    RevealEffect(pane, layoutHolder)
}

@Composable
private fun RevealEffect(pane: PaneState, layoutHolder: Array<ItemLayout?>) {
    val reveal = pane.reveal
    LaunchedEffect(reveal, pane.entries) {
        val path = reveal ?: return@LaunchedEffect
        val index = pane.entries.indexOfFirst { it.path == path }
        if (index < 0) return@LaunchedEffect
        layoutHolder[0]?.reveal(index)
        pane.reveal = null
    }
}

@Composable
private fun SelectionBand(start: Offset, end: Offset) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        val topLeft = Offset(minOf(start.x, end.x), minOf(start.y, end.y))
        val size = Size(abs(end.x - start.x), abs(end.y - start.y))
        drawRect(color.copy(alpha = 0.15f), topLeft, size)
        drawRect(color, topLeft, size, style = Stroke(width = 1.dp.toPx()))
    }
}

@Composable
private fun BoxScope.DropOutline() {
    Box(
        Modifier.matchParentSize().padding(4.dp).clip(RoundedCornerShape(12.dp))
            .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)),
    )
}

/** A column filling the content area, for empty and error states. */
@Composable
fun CenteredColumn(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}
