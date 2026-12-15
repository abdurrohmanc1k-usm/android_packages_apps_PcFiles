package org.lineageos.pcfiles.core

/**
 * The selected items of a listing (by path). [anchor] is where a Shift range starts, [focus] the item the
 * keyboard is on. [isSelectionMode] is the touch selection mode (DocumentsUI's): a long press starts it, items
 * show checkboxes and a tap toggles; a click or the last item unselected ends it.
 */
data class Selection(val selected: Set<String>, val anchor: String?, val focus: String?, val isSelectionMode: Boolean = false) {
    fun isSelected(path: String): Boolean = path in selected

    /** [items] are the listing's paths in screen order. */
    fun click(items: List<String>, item: String, ctrl: Boolean = false, shift: Boolean = false): Selection {
        if (shift) return extendTo(items, item, keep = selected.takeIf { ctrl }.orEmpty())
        if (ctrl) return Selection(toggle(item), item, item)
        return Selection(setOf(item), item, item)
    }

    fun selectAll(items: List<String>): Selection = Selection(items.toSet(), anchor, focus, isSelectionMode && items.isNotEmpty())

    fun clear(): Selection = NONE

    /** After the listing changed: forget what is gone. */
    fun retain(items: Collection<String>): Selection {
        val present = items.toHashSet()
        val kept = selected.filterTo(LinkedHashSet()) { it in present }
        return Selection(kept, anchor?.takeIf { it in present }, focus?.takeIf { it in present }, isSelectionMode && kept.isNotEmpty())
    }

    /** Touch: a long press adds [item] and starts selection mode. */
    fun touchHold(item: String): Selection = Selection(selected + item, item, item, isSelectionMode = true)

    /** Touch, in selection mode: a tap toggles [item]; unselecting the last item ends the mode. */
    fun touchToggle(item: String): Selection {
        val toggled = toggle(item)
        return Selection(toggled, item, item, isSelectionMode = toggled.isNotEmpty())
    }

    /** Keyboard: the focus moves to [index]; with Shift the range from the anchor is selected. */
    fun moveTo(items: List<String>, index: Int, extend: Boolean): Selection {
        val item = items.getOrNull(index) ?: return this
        if (extend) return extendTo(items, item, keep = emptySet())
        return click(items, item)
    }

    /** The items an operation just made (paste, new folder, rename). */
    fun selectOnly(paths: List<String>): Selection =
        Selection(paths.toSet(), paths.firstOrNull(), paths.firstOrNull())

    private fun toggle(item: String): Set<String> = if (item in selected) selected - item else selected + item

    private fun extendTo(items: List<String>, item: String, keep: Set<String>): Selection {
        val start = anchor ?: focus ?: item
        val from = items.indexOf(start).takeIf { it >= 0 } ?: items.indexOf(item)
        val to = items.indexOf(item)
        val range = items.subList(minOf(from, to), maxOf(from, to) + 1)
        return Selection(keep + range, start.takeIf { it in items } ?: item, item)
    }

    companion object {
        val NONE = Selection(emptySet(), null, null)
    }
}

enum class NavKey { UP, DOWN, LEFT, RIGHT, HOME, END, PAGE_UP, PAGE_DOWN }

/** Arrow keys over a list (one column) or a grid. */
object GridNavigation {
    private val MOVES: Map<NavKey, (index: Int, count: Int, columns: Int, page: Int) -> Int> = mapOf(
        NavKey.DOWN to { i, n, c, _ -> minOf(n - 1, i + c) },
        NavKey.UP to { i, _, c, _ -> if (i - c >= 0) i - c else i },
        NavKey.LEFT to { i, _, c, _ -> if (c == 1) i else maxOf(0, i - 1) },
        NavKey.RIGHT to { i, n, c, _ -> if (c == 1) i else minOf(n - 1, i + 1) },
        NavKey.HOME to { _, _, _, _ -> 0 },
        NavKey.END to { _, n, _, _ -> n - 1 },
        NavKey.PAGE_DOWN to { i, n, c, p -> minOf(n - 1, i + c * p) },
        NavKey.PAGE_UP to { i, _, c, p -> maxOf(0, i - c * p) },
    )

    /** The index the key leads to from [index] (-1: nothing focused yet, so the first item). */
    fun target(index: Int, count: Int, columns: Int, key: NavKey, pageRows: Int = 10): Int? {
        if (count == 0) return null
        if (index < 0) return 0
        return MOVES.getValue(key)(index, count, columns.coerceAtLeast(1), pageRows)
    }
}

/** A rectangle in screen pixels. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun intersects(other: Box): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    companion object {
        /** The rectangle between two corners, in any order (the band can be dragged any way). */
        fun spanning(x1: Float, y1: Float, x2: Float, y2: Float) =
            Box(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
    }
}

/** Touch: a long press on an item, then dragging the finger over others, adds the items between the two (DocumentsUI's drag select). */
object DragSelect {
    /** [base] is the selection when the drag began, [from] the pressed item's index and [to] the one under the finger. */
    fun apply(base: Selection, items: List<String>, from: Int, to: Int): Selection {
        if (items.isEmpty()) return base
        val start = from.coerceIn(items.indices)
        val end = to.coerceIn(items.indices)
        val range = items.subList(minOf(start, end), maxOf(start, end) + 1)
        return Selection(base.selected + range, items[start], items[end], isSelectionMode = true)
    }
}

/** Selecting by dragging a rectangle over the empty space of the view. */
object RubberBand {
    fun hits(band: Box, items: Map<String, Box>): Set<String> =
        items.filterValues { it.intersects(band) }.keys

    /** With Ctrl the band adds to what was selected when it started. */
    fun apply(base: Selection, hits: Set<String>, additive: Boolean): Selection {
        val selected = if (additive) base.selected + hits else hits
        return Selection(selected, base.anchor ?: hits.firstOrNull(), base.focus ?: hits.firstOrNull())
    }
}
