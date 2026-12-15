package org.lineageos.pcfiles.ui

import android.content.Context
import android.net.Uri
import android.view.PointerIcon as AndroidPointerIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.lineageos.pcfiles.FilesViewModel
import org.lineageos.pcfiles.PaneState
import org.lineageos.pcfiles.core.Box as ItemBox
import org.lineageos.pcfiles.core.Columns
import org.lineageos.pcfiles.core.FileEntry
import org.lineageos.pcfiles.core.SortField
import org.lineageos.pcfiles.core.SortOrder
import org.lineageos.pcfiles.core.StorageRoot

private const val CUT_ALPHA = 0.5f
private val ROW_SHAPE = RoundedCornerShape(12.dp)
private val CELL_SHAPE = RoundedCornerShape(18.dp)

/** Default widths (dp) of the columns after the name; the name takes the rest. */
val DEFAULT_COLUMN_WIDTHS: Map<SortField, Int> = mapOf(
    SortField.SIZE to 110,
    SortField.TYPE to 150,
    SortField.MODIFIED to 160,
    SortField.LOCATION to 240,
    SortField.ORIGINAL_LOCATION to 240,
    SortField.TRASHED_ON to 160,
)

/** The text of each column after the name. */
private val CELL_TEXTS: Map<SortField, (Context, FileEntry, Locale, List<StorageRoot>) -> String> = mapOf(
    SortField.SIZE to { context, entry, locale, _ -> formatEntrySize(context, entry, locale) },
    SortField.TYPE to { context, entry, _, _ -> kindName(context, entry) },
    SortField.MODIFIED to { context, entry, locale, _ -> formatDate(context, entry.modified, locale) },
    SortField.LOCATION to { context, entry, _, roots -> locationName(context, entry.locationPath, roots) },
    SortField.ORIGINAL_LOCATION to { context, entry, _, roots -> locationName(context, entry.locationPath, roots) },
    SortField.TRASHED_ON to { context, entry, locale, _ -> formatDate(context, entry.trash?.deletedAt ?: 0L, locale) },
)

/** Selected, drop target, hovered: the first that applies colors the item. */
@Composable
private fun itemBackground(selected: Boolean, isDropHover: Boolean, isHovered: Boolean): Color {
    val colors = MaterialTheme.colorScheme
    return listOf(selected to colors.secondaryContainer, isDropHover to colors.primaryContainer, isHovered to colors.surfaceContainerHigh)
        .firstOrNull { it.first }?.second ?: Color.Transparent
}

/** Hover highlight and drop target of one item. */
private class ItemPointerState {
    val interaction = MutableInteractionSource()
    var isDropHover by mutableStateOf(false)
}

@Composable
private fun Modifier.itemChrome(entry: FileEntry, look: ItemLook, state: ItemPointerState, isFocused: Boolean, shape: RoundedCornerShape): Modifier {
    val isHovered by state.interaction.collectIsHoveredAsState()
    val selected = look.selection.isSelected(entry.path)
    val focusColor = MaterialTheme.colorScheme.primary.takeIf { isFocused } ?: Color.Transparent
    return this
        .clip(shape)
        .background(itemBackground(selected, state.isDropHover, isHovered))
        .border(1.dp, focusColor, shape)
        .hoverable(state.interaction)
        .fileDropTarget(enabled = entry.isDirectory, onHover = { state.isDropHover = it }) { uris: List<Uri> -> look.onDropInto(entry, uris) }
        .alpha(if (look.isCut(entry.path)) CUT_ALPHA else 1f)
}

// List view.

@Composable
fun FileListView(vm: FilesViewModel, pane: PaneState, look: ItemLook, handlers: ItemGestureHandlers, register: (ItemLayout) -> Unit) {
    val listState = rememberLazyListState()
    val view by vm.services.settings.view.collectAsState()
    val roots by vm.services.roots.collectAsState()
    val columns = Columns.forView(pane.kind)
    val origin = remember { mutableStateOf(Offset.Zero) }
    val layout = remember(listState) {
        object : ItemLayout {
            override val originInRoot: Offset get() = origin.value

            override fun indexAt(position: Offset): Int? = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { position.y >= it.offset && position.y < it.offset + it.size }?.index

            override fun visibleBoxes(): Map<Int, ItemBox> {
                val width = listState.layoutInfo.viewportSize.width.toFloat()
                return listState.layoutInfo.visibleItemsInfo.associate { it.index to ItemBox(0f, it.offset.toFloat(), width, (it.offset + it.size).toFloat()) }
            }

            override suspend fun reveal(index: Int) {
                val info = listState.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return listState.scrollToItem(index)
                val delta = minOf(0, item.offset - info.viewportStartOffset) + maxOf(0, item.offset + item.size - info.viewportEndOffset)
                if (delta != 0) listState.scrollBy(delta.toFloat())
            }

            override suspend fun scrollBy(delta: Float) {
                listState.scrollBy(delta)
            }
        }
    }
    SideEffect {
        register(layout)
        vm.gridColumns = 1
        vm.pageRows = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
    }
    Column(Modifier.fillMaxSize()) {
        ListHeader(columns, Columns.fit(view.sort, pane.kind), vm)
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 4.dp, bottom = 56.dp),
                modifier = Modifier.fillMaxSize().onGloballyPositioned { origin.value = it.positionInRoot() }.itemGestures(layout, handlers),
            ) {
                items(pane.entries, key = { it.path }) { entry ->
                    ListRow(entry, columns, vm, look, pane.selection.focus == entry.path, roots)
                }
            }
            VerticalScrollbar(remember(listState) { listState.asScrollable() }, Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable
private fun ListHeader(columns: List<SortField>, sort: SortOrder, vm: FilesViewModel) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(ROW_SHAPE).background(MaterialTheme.colorScheme.surfaceContainerLow),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        columns.forEach { field ->
            val width = vm.columnWidths[field] ?: DEFAULT_COLUMN_WIDTHS[field]
            if (width != null) ResizeHandle(field, vm)
            HeaderCell(field, sort, width, onClick = { vm.sortBy(field) })
        }
    }
}

@Composable
private fun RowScope.HeaderCell(field: SortField, sort: SortOrder, width: Int?, onClick: () -> Unit) {
    val sized = width?.let { Modifier.width(it.dp) } ?: Modifier.weight(1f)
    val isSorted = sort.field == field
    Row(
        sized.fillMaxHeight().clip(ROW_SHAPE).clickable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(COLUMN_NAMES.getValue(field)),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (isSorted) FontWeight.Bold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (isSorted) {
            Icon(
                if (sort.descending) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Dragging the edge left of a column makes it wider (the name column gives the space). */
@Composable
private fun ResizeHandle(field: SortField, vm: FilesViewModel) {
    val density = LocalDensity.current
    val state = rememberDraggableState { delta ->
        val current = vm.columnWidths[field] ?: DEFAULT_COLUMN_WIDTHS.getValue(field)
        vm.columnWidths[field] = (current - with(density) { delta.toDp().value }.toInt()).coerceIn(MIN_COLUMN, MAX_COLUMN)
    }
    Box(
        Modifier.width(6.dp).fillMaxHeight()
            .pointerHoverIcon(PointerIcon(AndroidPointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW))
            .draggable(state, Orientation.Horizontal),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(1.dp).height(16.dp).background(MaterialTheme.colorScheme.outlineVariant))
    }
}

private const val MIN_COLUMN = 60
private const val MAX_COLUMN = 480

@Composable
private fun ListRow(entry: FileEntry, columns: List<SortField>, vm: FilesViewModel, look: ItemLook, isFocused: Boolean, roots: List<StorageRoot>) {
    val context = LocalContext.current
    val locale = currentLocale()
    val state = remember { ItemPointerState() }
    val rowHeight = (look.iconSize + 12).coerceAtLeast(36)
    Row(
        Modifier.fillMaxWidth().height(rowHeight.dp).padding(horizontal = 8.dp, vertical = 1.dp).itemChrome(entry, look, state, isFocused, ROW_SHAPE),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (look.selection.isSelectionMode) SelectionCheck(look.selection.isSelected(entry.path), Modifier.padding(start = 8.dp))
        columns.forEach { field ->
            val width = vm.columnWidths[field] ?: DEFAULT_COLUMN_WIDTHS[field]
            if (width == null) return@forEach NameCell(entry, look)
            Spacer(Modifier.width(6.dp))
            Text(
                CELL_TEXTS.getValue(field)(context, entry, locale, roots),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(width.dp).padding(horizontal = 8.dp),
            )
        }
    }
}

@Composable
private fun RowScope.NameCell(entry: FileEntry, look: ItemLook) {
    Row(Modifier.weight(1f).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        FileThumbnail(entry, look.iconSize.dp, showPreview = look.showPreviews && look.iconSize >= PREVIEW_MIN_LIST_ICON)
        Spacer(Modifier.width(12.dp))
        Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private const val PREVIEW_MIN_LIST_ICON = 32

// Grid view.

@Composable
fun FileGridView(vm: FilesViewModel, pane: PaneState, look: ItemLook, handlers: ItemGestureHandlers, register: (ItemLayout) -> Unit) {
    val gridState = rememberLazyGridState()
    val origin = remember { mutableStateOf(Offset.Zero) }
    val layout = remember(gridState) {
        object : ItemLayout {
            override val originInRoot: Offset get() = origin.value

            override fun indexAt(position: Offset): Int? = gridState.layoutInfo.visibleItemsInfo.firstOrNull {
                position.x >= it.offset.x && position.x < it.offset.x + it.size.width &&
                    position.y >= it.offset.y && position.y < it.offset.y + it.size.height
            }?.index

            override fun visibleBoxes(): Map<Int, ItemBox> = gridState.layoutInfo.visibleItemsInfo.associate {
                it.index to ItemBox(
                    it.offset.x.toFloat(), it.offset.y.toFloat(),
                    (it.offset.x + it.size.width).toFloat(), (it.offset.y + it.size.height).toFloat(),
                )
            }

            override suspend fun reveal(index: Int) {
                val info = gridState.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return gridState.scrollToItem(index)
                val top = item.offset.y
                val delta = minOf(0, top - info.viewportStartOffset) + maxOf(0, top + item.size.height - info.viewportEndOffset)
                if (delta != 0) gridState.scrollBy(delta.toFloat())
            }

            override suspend fun scrollBy(delta: Float) {
                gridState.scrollBy(delta)
            }
        }
    }
    SideEffect {
        register(layout)
        val visible = gridState.layoutInfo.visibleItemsInfo
        vm.gridColumns = (visible.maxOfOrNull { it.column } ?: 0) + 1
        vm.pageRows = ((visible.maxOfOrNull { it.row } ?: 0) - (visible.minOfOrNull { it.row } ?: 0)).coerceAtLeast(1)
    }
    val cellWidth = (look.iconSize + GRID_CELL_EXTRA).coerceAtLeast(GRID_CELL_MIN)
    Box(Modifier.fillMaxSize()) {
        ItemGrid(gridState, cellWidth, origin, layout, handlers, pane, look)
        VerticalScrollbar(remember(gridState) { gridState.asScrollable() }, Modifier.align(Alignment.CenterEnd))
    }
}

@Composable
private fun ItemGrid(
    gridState: LazyGridState,
    cellWidth: Int,
    origin: MutableState<Offset>,
    layout: ItemLayout,
    handlers: ItemGestureHandlers,
    pane: PaneState,
    look: ItemLook,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(cellWidth.dp),
        state = gridState,
        contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 56.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxSize().onGloballyPositioned { origin.value = it.positionInRoot() }.itemGestures(layout, handlers),
    ) {
        items(pane.entries, key = { it.path }) { entry -> GridCell(entry, look, pane.selection.focus == entry.path) }
    }
}

private const val GRID_CELL_EXTRA = 48
private const val GRID_CELL_MIN = 96

@Composable
private fun GridCell(entry: FileEntry, look: ItemLook, isFocused: Boolean) {
    val state = remember { ItemPointerState() }
    val selected = look.selection.isSelected(entry.path)
    Box(Modifier.fillMaxWidth().itemChrome(entry, look, state, isFocused, CELL_SHAPE)) {
        Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            FileThumbnail(entry, look.iconSize.dp, showPreview = look.showPreviews)
            Spacer(Modifier.height(6.dp))
            Text(
                entry.name,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                maxLines = if (selected) SELECTED_NAME_LINES else NAME_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (look.selection.isSelectionMode) SelectionCheck(selected, Modifier.align(Alignment.TopStart).padding(4.dp))
    }
}

/**
 * The checkbox of an item in touch selection mode. It only shows the state: a tap anywhere on the item toggles
 * it, through the area's gestures.
 */
@Composable
private fun SelectionCheck(checked: Boolean, modifier: Modifier = Modifier) {
    Checkbox(checked = checked, onCheckedChange = null, modifier = modifier)
}

private const val NAME_LINES = 2
private const val SELECTED_NAME_LINES = 5
