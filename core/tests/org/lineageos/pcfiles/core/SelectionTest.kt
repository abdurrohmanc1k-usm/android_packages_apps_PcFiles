package org.lineageos.pcfiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val ITEMS = listOf("a", "b", "c", "d", "e")

class SelectionTest {
    @Test
    fun plainClickSelectsOnlyThatItem() {
        val selection = Selection.NONE.click(ITEMS, "b").click(ITEMS, "d")
        assertEquals(setOf("d"), selection.selected)
        assertEquals("d", selection.anchor)
    }

    @Test
    fun ctrlClickToggles() {
        val selection = Selection.NONE.click(ITEMS, "b").click(ITEMS, "d", ctrl = true)
        assertEquals(setOf("b", "d"), selection.selected)
        assertEquals(setOf("b"), selection.click(ITEMS, "d", ctrl = true).selected)
    }

    @Test
    fun shiftClickSelectsTheRangeFromTheAnchor() {
        val selection = Selection.NONE.click(ITEMS, "b").click(ITEMS, "d", shift = true)
        assertEquals(setOf("b", "c", "d"), selection.selected)
        assertEquals("b", selection.anchor)
        assertEquals(setOf("a", "b"), selection.click(ITEMS, "a", shift = true).selected)
    }

    @Test
    fun ctrlShiftClickAddsTheRange() {
        val selection = Selection.NONE.click(ITEMS, "a").click(ITEMS, "c", ctrl = true)
            .click(ITEMS, "e", ctrl = true, shift = true)
        assertEquals(setOf("a", "c", "d", "e"), selection.selected)
    }

    @Test
    fun selectAllClearAndRetain() {
        assertEquals(ITEMS.toSet(), Selection.NONE.selectAll(ITEMS).selected)
        assertTrue(Selection.NONE.selectAll(ITEMS).clear().selected.isEmpty())
        val kept = Selection.NONE.selectAll(ITEMS).retain(listOf("a", "z"))
        assertEquals(setOf("a"), kept.selected)
        assertNull(Selection.NONE.click(ITEMS, "b").retain(listOf("a")).anchor)
    }

    @Test
    fun keyboardMovesTheFocusAndShiftExtends() {
        val start = Selection.NONE.click(ITEMS, "b")
        val down = start.moveTo(ITEMS, 2, extend = false)
        assertEquals(setOf("c"), down.selected)
        assertEquals("c", down.focus)
        val extended = start.moveTo(ITEMS, 3, extend = true)
        assertEquals(setOf("b", "c", "d"), extended.selected)
        assertEquals("d", extended.focus)
        assertEquals("b", extended.anchor)
    }

    @Test
    fun selectNamesAfterAnOperation() {
        assertEquals(setOf("c", "e"), Selection.NONE.selectOnly(listOf("c", "e")).selected)
        assertEquals("c", Selection.NONE.selectOnly(listOf("c", "e")).focus)
    }
}

class TouchSelectionTest {
    @Test
    fun longPressAddsTheItemAndStartsSelectionMode() {
        val held = Selection.NONE.touchHold("b")
        assertEquals(setOf("b"), held.selected)
        assertTrue(held.isSelectionMode)
        assertEquals("b", held.anchor)
        assertEquals(setOf("b", "d"), held.touchHold("d").selected)
    }

    @Test
    fun tapInSelectionModeTogglesAndTheLastItemEndsIt() {
        val two = Selection.NONE.touchHold("b").touchToggle("d")
        assertEquals(setOf("b", "d"), two.selected)
        assertTrue(two.isSelectionMode)
        val none = two.touchToggle("d").touchToggle("b")
        assertTrue(none.selected.isEmpty())
        assertFalse(none.isSelectionMode)
    }

    @Test
    fun desktopClickAndClearLeaveSelectionMode() {
        val held = Selection.NONE.touchHold("b")
        assertFalse(held.click(ITEMS, "c").isSelectionMode)
        assertFalse(held.click(ITEMS, "c", ctrl = true).isSelectionMode)
        assertFalse(held.clear().isSelectionMode)
        assertFalse(Selection.NONE.click(ITEMS, "a").isSelectionMode)
    }

    @Test
    fun selectionModeOutlivesAReloadOnlyWithItemsLeft() {
        val held = Selection.NONE.touchHold("b")
        assertTrue(held.retain(listOf("a", "b")).isSelectionMode)
        assertFalse(held.retain(listOf("a")).isSelectionMode)
        assertTrue(held.selectAll(ITEMS).isSelectionMode)
    }
}

class DragSelectTest {
    @Test
    fun dragAddsTheRangeToWhatWasSelected() {
        val base = Selection.NONE.touchHold("e").touchHold("b")
        val down = DragSelect.apply(base, ITEMS, from = 1, to = 3)
        assertEquals(setOf("b", "c", "d", "e"), down.selected)
        assertEquals("d", down.focus)
        assertTrue(down.isSelectionMode)
        assertEquals(setOf("a", "b", "e"), DragSelect.apply(base, ITEMS, from = 1, to = 0).selected)
    }

    @Test
    fun draggingBackShrinksTheRangeToItsStart() {
        val base = Selection.NONE.touchHold("b")
        assertEquals(setOf("b"), DragSelect.apply(base, ITEMS, from = 1, to = 1).selected)
    }

    @Test
    fun indexesOutsideTheListStopAtItsEnds() {
        val base = Selection.NONE.touchHold("d")
        assertEquals(setOf("d", "e"), DragSelect.apply(base, ITEMS, from = 3, to = 9).selected)
        assertEquals(base, DragSelect.apply(base, emptyList(), from = 0, to = 2))
    }
}

class GridNavigationTest {
    @Test
    fun listMovesOneRow() {
        assertEquals(3, GridNavigation.target(2, 10, 1, NavKey.DOWN))
        assertEquals(1, GridNavigation.target(2, 10, 1, NavKey.UP))
        assertEquals(2, GridNavigation.target(2, 10, 1, NavKey.LEFT))
        assertEquals(0, GridNavigation.target(0, 10, 1, NavKey.UP))
        assertEquals(9, GridNavigation.target(9, 10, 1, NavKey.DOWN))
    }

    @Test
    fun gridMovesByColumns() {
        assertEquals(6, GridNavigation.target(2, 10, 4, NavKey.DOWN))
        assertEquals(9, GridNavigation.target(6, 10, 4, NavKey.DOWN))
        assertEquals(1, GridNavigation.target(2, 10, 4, NavKey.LEFT))
        assertEquals(3, GridNavigation.target(2, 10, 4, NavKey.RIGHT))
        assertEquals(2, GridNavigation.target(6, 10, 4, NavKey.UP))
    }

    @Test
    fun homeEndAndPages() {
        assertEquals(0, GridNavigation.target(5, 10, 1, NavKey.HOME))
        assertEquals(9, GridNavigation.target(5, 10, 1, NavKey.END))
        assertEquals(9, GridNavigation.target(5, 10, 1, NavKey.PAGE_DOWN, pageRows = 8))
        assertEquals(0, GridNavigation.target(5, 10, 1, NavKey.PAGE_UP, pageRows = 8))
    }

    @Test
    fun noFocusStartsAtTheFirstItem() {
        assertEquals(0, GridNavigation.target(-1, 10, 4, NavKey.DOWN))
        assertNull(GridNavigation.target(-1, 0, 4, NavKey.DOWN))
    }
}

class RubberBandTest {
    private val items = mapOf(
        "a" to Box(0f, 0f, 100f, 20f),
        "b" to Box(0f, 20f, 100f, 40f),
        "c" to Box(0f, 40f, 100f, 60f),
    )

    @Test
    fun bandSelectsWhatItTouches() {
        assertEquals(setOf("a", "b"), RubberBand.hits(Box.spanning(10f, 5f, 50f, 25f), items))
        assertEquals(setOf("b", "c"), RubberBand.hits(Box.spanning(50f, 55f, 10f, 30f), items))
        assertTrue(RubberBand.hits(Box.spanning(150f, 0f, 160f, 60f), items).isEmpty())
    }

    @Test
    fun withCtrlTheBandAddsToTheSelection() {
        val base = Selection.NONE.click(listOf("a", "b", "c"), "a")
        assertEquals(setOf("a", "c"), RubberBand.apply(base, setOf("c"), additive = true).selected)
        assertEquals(setOf("c"), RubberBand.apply(base, setOf("c"), additive = false).selected)
    }
}
