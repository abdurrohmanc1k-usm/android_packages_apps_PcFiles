package org.lineageos.pcfiles.ui

import android.view.InputDevice
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sign

data class Mods(val ctrl: Boolean, val shift: Boolean)

/** What a touch long press on the area turned into; it decides what moving the finger does next. */
enum class Hold {
    /** Nothing more: a menu opened. */
    DONE,

    /** On selected items: moving the finger drags them, lifting it opens their menu. */
    DRAG_ITEMS,

    /** On an item it just selected: moving the finger selects the items it passes. */
    SELECT_RANGE,
}

/** What happens in an area of items; [index] is null over empty space. Positions are the area's pixels. */
class ItemGestureHandlers(
    val onPress: (index: Int?, mods: Mods) -> Unit,
    val onClick: (index: Int?, mods: Mods) -> Unit,
    val onDoubleClick: (index: Int) -> Unit,
    val onMiddleClick: (index: Int?) -> Unit,
    val onSecondaryClick: (index: Int?, position: Offset) -> Unit,
    val onDragItem: (index: Int) -> Unit,
    val onBand: (start: Offset, end: Offset, mods: Mods) -> Unit,
    val onBandEnd: () -> Unit,
    val onZoom: (steps: Int) -> Unit,
    val onTap: (index: Int?) -> Unit,
    val onHold: (index: Int?, position: Offset) -> Hold,
    val onDragSelect: (from: Int, to: Int) -> Unit,
)

/**
 * Pointer handling for the list and the grid: one handler for the whole area, which finds the item under the
 * pointer with [ItemLayout.indexAt]. A mouse or touchpad (SOURCE_MOUSE; Android reports touchpad fingers as
 * TOOL_TYPE_FINGER) gets the desktop gestures ([DesktopGesture]); a touchscreen or a stylus gets DocumentsUI's
 * ([TouchGesture]).
 */
@Composable
fun Modifier.itemGestures(layout: ItemLayout, handlers: ItemGestureHandlers): Modifier {
    val currentLayout by rememberUpdatedState(layout)
    val currentHandlers by rememberUpdatedState(handlers)
    return pointerInput(Unit) {
        coroutineScope {
            val area = GestureArea(
                config = viewConfiguration,
                scope = this,
                layout = { currentLayout },
                handlers = { currentHandlers },
                height = { size.height },
                edge = EDGE_ZONE.toPx(),
                maxStep = EDGE_MAX_STEP.toPx(),
            )
            val tracker = PressTracker(area)
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    tracker.handle(event)
                }
            }
        }
    }
}

/** Near the top or bottom edge, a drag select scrolls the view, faster the closer the finger is to the edge. */
private val EDGE_ZONE = 56.dp
private val EDGE_MAX_STEP = 16.dp
private const val FRAME_MILLIS = 16L

private class GestureArea(
    val config: ViewConfiguration,
    val scope: CoroutineScope,
    val layout: () -> ItemLayout,
    val handlers: () -> ItemGestureHandlers,
    val height: () -> Int,
    val edge: Float,
    val maxStep: Float,
) {
    fun hitTest(position: Offset): Int? = layout().indexAt(position)
}

/** One press, from down to up, for one kind of pointer. */
private interface PointerGesture {
    fun onPress(event: PointerEvent, change: PointerInputChange)

    fun onMove(change: PointerInputChange)

    fun onRelease(change: PointerInputChange)

    /** Another button was pressed: this press is over. */
    fun cancel()
}

private class PressTracker(private val area: GestureArea) {
    private val desktop = DesktopGesture(area)
    private val touch = TouchGesture(area)
    private var gesture: PointerGesture = desktop

    private val byType: Map<PointerEventType, (PointerEvent) -> Unit> = mapOf(
        PointerEventType.Press to ::onPress,
        PointerEventType.Move to { event -> event.changes.firstOrNull()?.let(gesture::onMove) },
        PointerEventType.Release to { event -> event.changes.firstOrNull()?.let(gesture::onRelease) },
        PointerEventType.Scroll to ::onScroll,
    )

    fun handle(event: PointerEvent) {
        byType[event.type]?.invoke(event)
    }

    private fun onPress(event: PointerEvent) {
        val change = event.changes.firstOrNull() ?: return
        gesture = if (isDesktopPointer(event, change)) desktop else touch
        if (event.buttons.isSecondaryPressed) {
            change.consume()
            gesture.cancel()
            return area.handlers().onSecondaryClick(area.hitTest(change.position), change.position)
        }
        if (event.buttons.isTertiaryPressed) {
            change.consume()
            gesture.cancel()
            return area.handlers().onMiddleClick(area.hitTest(change.position))
        }
        gesture.onPress(event, change)
    }

    private fun isDesktopPointer(event: PointerEvent, change: PointerInputChange): Boolean =
        change.type == PointerType.Mouse || event.motionEvent?.isFromSource(InputDevice.SOURCE_MOUSE) == true

    /** Ctrl and the wheel zoom; the plain wheel scrolls as usual. */
    private fun onScroll(event: PointerEvent) {
        if (!event.keyboardModifiers.isCtrlPressed) return
        val change = event.changes.firstOrNull() ?: return
        val steps = -sign(change.scrollDelta.y).toInt()
        if (steps != 0) area.handlers().onZoom(steps)
        change.consume()
    }
}

/**
 * Mouse and touchpad: drags never scroll the list (the wheel does); on items they start a drag and drop, on
 * empty space a selection rectangle. A click selects, a double click opens.
 */
private class DesktopGesture(private val area: GestureArea) : PointerGesture {
    private var isTracking = false
    private var isBanding = false
    private var pressIndex: Int? = null
    private var pressPosition = Offset.Zero
    private var pressMods = Mods(ctrl = false, shift = false)
    private var lastClickIndex: Int? = null
    private var lastClickTime = 0L

    override fun onPress(event: PointerEvent, change: PointerInputChange) {
        isTracking = true
        isBanding = false
        pressIndex = area.hitTest(change.position)
        pressPosition = change.position
        pressMods = Mods(event.keyboardModifiers.isCtrlPressed, event.keyboardModifiers.isShiftPressed)
        area.handlers().onPress(pressIndex, pressMods)
        change.consume()
    }

    override fun onMove(change: PointerInputChange) {
        if (!isTracking || !change.pressed) return
        val isPastSlop = (change.position - pressPosition).getDistance() > area.config.touchSlop
        val index = pressIndex
        if (!isBanding && isPastSlop && index != null) {
            isTracking = false
            change.consume()
            return area.handlers().onDragItem(index)
        }
        if (!isBanding && isPastSlop) isBanding = true
        if (isBanding) area.handlers().onBand(pressPosition, change.position, pressMods)
        change.consume()
    }

    override fun onRelease(change: PointerInputChange) {
        if (!isTracking) return
        isTracking = false
        if (isBanding) return area.handlers().onBandEnd()
        val now = change.uptimeMillis
        val index = pressIndex
        val isDouble = index != null && index == lastClickIndex && now - lastClickTime < area.config.doubleTapTimeoutMillis
        if (isDouble) {
            lastClickIndex = null
            return area.handlers().onDoubleClick(index!!)
        }
        lastClickIndex = index
        lastClickTime = now
        area.handlers().onClick(index, pressMods)
    }

    override fun cancel() {
        isTracking = false
    }
}

/**
 * Touchscreen and stylus, as in DocumentsUI: a finger that moves before the long press timeout scrolls the
 * view and a tap goes to [ItemGestureHandlers.onTap]. A long press goes to [ItemGestureHandlers.onHold], and
 * from then on the finger no longer scrolls: what it does is the [Hold] that came back.
 */
private class TouchGesture(private val area: GestureArea) : PointerGesture {
    private var isTracking = false
    private var hold: Hold? = null
    private var pressIndex: Int? = null
    private var pressPosition = Offset.Zero
    private var lastPosition = Offset.Zero
    private var rangeEnd: Int? = null
    private var isSecondTap = false
    private var lastTapUp = 0L
    private var longPress: Job? = null
    private var autoScroll: Job? = null

    private val movesByHold: Map<Hold, (PointerInputChange) -> Unit> = mapOf(
        Hold.DONE to { change -> change.consume() },
        Hold.DRAG_ITEMS to ::dragItems,
        Hold.SELECT_RANGE to ::selectRange,
    )

    private val releasesByHold: Map<Hold, () -> Unit> = mapOf(
        Hold.DONE to {},
        Hold.DRAG_ITEMS to { area.handlers().onSecondaryClick(pressIndex, pressPosition) },
        Hold.SELECT_RANGE to {},
    )

    override fun onPress(event: PointerEvent, change: PointerInputChange) {
        isTracking = true
        hold = null
        rangeEnd = null
        pressIndex = area.hitTest(change.position)
        pressPosition = change.position
        lastPosition = change.position
        isSecondTap = change.uptimeMillis - lastTapUp < area.config.doubleTapTimeoutMillis
        startLongPress()
    }

    private fun startLongPress() {
        longPress?.cancel()
        longPress = area.scope.launch {
            delay(area.config.longPressTimeoutMillis)
            if (!isTracking) return@launch
            val held = area.handlers().onHold(pressIndex, pressPosition)
            hold = held
            rangeEnd = pressIndex
            isTracking = held != Hold.DONE
        }
    }

    override fun onMove(change: PointerInputChange) {
        if (!isTracking || !change.pressed) return
        val held = hold ?: return onMoveBeforeHold(change)
        movesByHold.getValue(held)(change)
    }

    /** Past the touch slop the finger scrolls the view: this press is over. */
    private fun onMoveBeforeHold(change: PointerInputChange) {
        if ((change.position - pressPosition).getDistance() <= area.config.touchSlop) return
        isTracking = false
        longPress?.cancel()
    }

    private fun dragItems(change: PointerInputChange) {
        change.consume()
        val index = pressIndex ?: return
        if ((change.position - pressPosition).getDistance() <= area.config.touchSlop) return
        isTracking = false
        area.handlers().onDragItem(index)
    }

    private fun selectRange(change: PointerInputChange) {
        change.consume()
        lastPosition = change.position
        extendRange()
        followEdge()
    }

    private fun extendRange() {
        val from = pressIndex ?: return
        val to = area.hitTest(lastPosition) ?: return
        if (to == rangeEnd) return
        rangeEnd = to
        area.handlers().onDragSelect(from, to)
    }

    /** Scrolls while the finger rests near the top or bottom edge, extending the range over what comes in. */
    private fun followEdge() {
        if (edgeStep() == 0f) return stopAutoScroll()
        if (autoScroll?.isActive == true) return
        autoScroll = area.scope.launch {
            while (isTracking && hold == Hold.SELECT_RANGE) {
                val step = edgeStep()
                if (step == 0f) break
                area.layout().scrollBy(step)
                extendRange()
                delay(FRAME_MILLIS)
            }
        }
    }

    private fun edgeStep(): Float {
        val height = area.height().toFloat()
        val edge = minOf(area.edge, height / 4)
        if (edge <= 0f) return 0f
        val above = (edge - lastPosition.y).coerceAtLeast(0f)
        val below = (lastPosition.y - (height - edge)).coerceAtLeast(0f)
        return (below - above).coerceIn(-edge, edge) / edge * area.maxStep
    }

    private fun stopAutoScroll() {
        autoScroll?.cancel()
        autoScroll = null
    }

    override fun onRelease(change: PointerInputChange) {
        longPress?.cancel()
        stopAutoScroll()
        if (!isTracking) return
        isTracking = false
        val held = hold ?: return onTapUp(change)
        releasesByHold.getValue(held)()
    }

    /**
     * The second tap of a double tap is not a tap of its own (as with Android's GestureDetector), so a double tap
     * opens a folder once instead of opening it and then the item under the finger in it.
     */
    private fun onTapUp(change: PointerInputChange) {
        lastTapUp = if (isSecondTap) 0L else change.uptimeMillis
        if (isSecondTap) return
        area.handlers().onTap(pressIndex)
    }

    override fun cancel() {
        isTracking = false
        longPress?.cancel()
        stopAutoScroll()
    }
}

/**
 * Right and middle clicks on a single control (place, tab, crumb); [onSecondary] gets the click's
 * position in the window, for the context menu.
 */
@Composable
fun Modifier.otherButtons(onSecondary: (IntOffset) -> Unit = {}, onMiddle: () -> Unit = {}): Modifier {
    val currentSecondary by rememberUpdatedState(onSecondary)
    val currentMiddle by rememberUpdatedState(onMiddle)
    val origin = remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin.value = it.positionInRoot() }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull()?.takeIf { event.type == PointerEventType.Press } ?: continue
                if (event.buttons.isSecondaryPressed) {
                    change.consume()
                    val at = origin.value + change.position
                    currentSecondary(IntOffset(at.x.toInt(), at.y.toInt()))
                }
                if (event.buttons.isTertiaryPressed) {
                    change.consume()
                    currentMiddle()
                }
            }
        }
    }
}
