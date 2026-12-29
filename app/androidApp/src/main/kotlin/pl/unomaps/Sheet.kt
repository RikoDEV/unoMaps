package pl.unomaps

import androidx.compose.ui.graphics.Color
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** What pulling a sheet can do: between its two heights, and down off the screen. */
class SheetPull(
    val full: Boolean,
    /** Null where the sheet has one height only. */
    val onFull: ((Boolean) -> Unit)?,
    /** Null where it cannot be put away. */
    val onClose: (() -> Unit)?,
    /** The most the content takes at rest, small and full; unspecified where it takes what it needs. */
    val small: Dp = Dp.Unspecified,
    val large: Dp = Dp.Unspecified,
)

enum class SheetRest { Closed, Small, Full }

/**
 * Where a sheet let go of goes. Heights are in pixels, `velocity` in pixels a second with down positive; `large` is
 * null where the full height is not known before it is shown, and then `step` above small is enough to mean it.
 */
fun settle(
    height: Float, small: Float, large: Float?, velocity: Float, canFull: Boolean, canClose: Boolean,
    fling: Float, step: Float,
): SheetRest {
    val down = if (canClose) SheetRest.Closed else SheetRest.Small
    return when {
        // A flick goes one height on from where the sheet is.
        velocity > fling -> if (height > small + step) SheetRest.Small else down
        velocity < -fling -> if (canFull) SheetRest.Full else SheetRest.Small
        height < small * 0.6f -> down
        canFull && height > (if (large != null) (small + large) / 2 else small + step) -> SheetRest.Full
        else -> SheetRest.Small
    }
}

/**
 * A panel that rises from the bottom edge. Where it can be pulled, by its handle or by its content once that has no
 * further to scroll, it follows the finger and then comes to rest small, full or gone.
 */
@Composable
fun Sheet(
    modifier: Modifier,
    insets: WindowInsets = WindowInsets.navigationBars,
    handle: Boolean = true,
    pull: SheetPull? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val now by rememberUpdatedState(pull)
    // The content's height while a finger has it or it is on its way to rest; NaN when it takes its own.
    val height = remember { Animatable(Float.NaN) }
    var wanted by remember { mutableFloatStateOf(Float.NaN) }
    var measured by remember { mutableFloatStateOf(0f) }
    var small by remember { mutableFloatStateOf(0f) }
    var held by remember { mutableStateOf(false) }

    fun px(dp: Dp) = if (dp == Dp.Unspecified) null else with(density) { dp.toPx() }

    /** Takes as much of a movement of the finger, down positive, as the sheet has room for. */
    fun move(delta: Float): Float {
        val it = now ?: return 0f
        val from = if (wanted.isNaN()) measured else wanted
        val rest = if (small > 0f) small else measured
        val most = when {
            it.onFull == null -> maxOf(rest, from)
            else -> px(it.large) ?: (rest * 2)
        }
        val to = (from - delta).coerceIn(0f, maxOf(most, from))
        if (to == from) return 0f
        held = true
        wanted = to
        scope.launch(start = CoroutineStart.UNDISPATCHED) { height.snapTo(to) }
        return from - to
    }

    fun release(velocity: Float) {
        val it = now ?: return
        if (wanted.isNaN()) return
        val from = wanted
        val rest = if (small > 0f) small else from
        val large = px(it.large)
        val to = settle(
            from, rest, large, velocity, it.onFull != null, it.onClose != null,
            fling = with(density) { 600.dp.toPx() }, step = with(density) { 48.dp.toPx() },
        )
        held = false
        scope.launch {
            height.snapTo(from)
            val target = when (to) {
                SheetRest.Closed -> 0f
                SheetRest.Small -> rest
                SheetRest.Full -> large
            }
            if (to == SheetRest.Full) it.onFull?.invoke(true) else if (to == SheetRest.Small && it.full) it.onFull?.invoke(false)
            if (target != null) {
                height.animateTo(target, spring(stiffness = Spring.StiffnessMediumLow), initialVelocity = -velocity) {
                    wanted = value
                }
            }
            // A finger may have taken it again on the way.
            if (held) return@launch
            if (to == SheetRest.Closed) it.onClose?.invoke()
            wanted = Float.NaN
            height.snapTo(Float.NaN)
        }
    }

    val scrolled = remember {
        object : NestedScrollConnection {
            // Upwards the sheet grows before its list scrolls.
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val it = now ?: return Offset.Zero
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val growing = available.y < 0 && (!wanted.isNaN() || !it.full && it.onFull != null)
                return if (growing) Offset(0f, move(available.y)) else Offset.Zero
            }

            // Downwards, what the list has no use for pulls the sheet.
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0 || now == null) return Offset.Zero
                return Offset(0f, move(available.y))
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (wanted.isNaN()) return Velocity.Zero
                release(available.y)
                return available
            }
        }
    }

    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    Surface(
        modifier.fillMaxWidth().glass(shape, 12.dp, THICK, solid = MaterialTheme.colorScheme.surfaceContainer),
        shape = shape,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            Modifier.windowInsetsPadding(insets).padding(horizontal = 12.dp).padding(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (handle) {
                val grab = if (pull == null) Modifier else Modifier.fillMaxWidth()
                    .clickable(interactionSource = null, indication = null) {
                        now?.let { it.onFull?.invoke(!it.full) }
                    }
                    .draggable(
                        rememberDraggableState { move(it) }, Orientation.Vertical,
                        onDragStopped = { release(it) },
                    )
                    .padding(vertical = 8.dp)
                Box(grab.align(Alignment.CenterHorizontally), Alignment.Center) {
                    Box(Modifier.size(32.dp, 4.dp).background(MaterialTheme.colorScheme.outlineVariant, CircleShape))
                }
            }
            val resting = wanted.isNaN()
            val most = pull?.let { if (it.full) it.large else it.small } ?: Dp.Unspecified
            Column(
                Modifier.fillMaxWidth()
                    // Between heights it glides; under a finger it must not lag.
                    .animateContentSize(if (resting) spring(stiffness = Spring.StiffnessMediumLow) else snap())
                    .then(
                        if (resting) Modifier.heightIn(max = most)
                        else Modifier.clipToBounds().layout { measurable, constraints ->
                            // A flung sheet's spring runs past nothing on its way out, and no height is under nothing.
                            val shown = wanted.roundToInt().coerceAtLeast(0)
                            // Never squeezed below its small height: under that it slides away instead.
                            val room = maxOf(shown, small.roundToInt()).coerceAtMost(constraints.maxHeight)
                            val placed = measurable.measure(constraints.copy(minHeight = 0, maxHeight = room))
                            layout(placed.width, shown) { placed.place(0, 0) }
                        },
                    )
                    // Followed while pulled too: coming to rest at the height it was left at changes no size.
                    .onSizeChanged {
                        measured = it.height.toFloat()
                        if (wanted.isNaN() && now?.full != true) small = measured
                    }
                    .nestedScroll(scrolled),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content,
            )
        }
    }
}
