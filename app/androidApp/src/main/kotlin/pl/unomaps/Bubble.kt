package pl.unomaps

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import uniffi.unomaps_core.Kind

/** Whether a finger this far from the middle of the bin drops into it; anywhere below it does too. `dp` is in pixels. */
fun overBin(right: Float, down: Float, dp: Float): Boolean = abs(right) <= 88 * dp && down >= -72 * dp

/** The reports worth a button over another app. */
private val quick = listOf(
    Kind.POLICE to R.string.kind_police, Kind.CRASH to R.string.kind_crash,
    Kind.OBJECT to R.string.bubble_object, Kind.SPEED_CAMERA to R.string.bubble_camera,
)

/** Room around the pill for its shadow. */
private const val ROOM = 8

/**
 * The floating pill over other apps: speed and limit, what is coming, and a tap away from reporting. The parts are
 * those of the app's own screens, in a window of their own.
 */
class Bubble(private val context: Context, private val scope: CoroutineScope, private val navigator: Navigator) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var root: View? = null
    private var owner: WindowOwner? = null
    private var ending: Job? = null
    /** Where to drop the pill to be rid of it: there only while it is dragged. */
    private var bin: View? = null
    private var expanded by mutableStateOf(false)
    /** It would be gone if let go now. */
    private var over by mutableStateOf(false)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun place(flags: Int, gravity: Int, x: Int, y: Int) = LayoutParams(
        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or flags, PixelFormat.TRANSLUCENT,
    ).also {
        it.gravity = gravity
        it.x = dp(x)
        it.y = dp(y)
    }

    private fun composed(content: @Composable () -> Unit) = ComposeView(context).apply {
        setContent { AppTheme(navigator.dark, content) }
    }

    fun show() {
        if (root != null || !Settings.canDrawOverlays(context)) return
        // Where it was last left.
        val place = place(0, Gravity.TOP or Gravity.START, prefs.getInt("pillX", 0), prefs.getInt("pillY", 112))
        val panel = Draggable(place)
        val its = WindowOwner()
        its.own(panel)
        owner = its
        panel.addView(composed { Floating(navigator, expanded, over) { expanded = it } })
        windows.addView(panel, place)
        root = panel
        ending = scope.launch {
            snapshotFlow { navigator.driving || navigator.cruising }.first { !it }
            hide()
        }
    }

    /** Takes a touch from the buttons inside once it turns into a drag. */
    @SuppressLint("ViewConstructor")
    private inner class Draggable(private val place: WindowManager.LayoutParams) : FrameLayout(context) {
        private var touched = 0f to 0f
        private var from = 0 to 0
        private val slop = ViewConfiguration.get(context).scaledTouchSlop

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touched = event.rawX to event.rawY
                    // The screen may have been turned since, or the reports opened: from where it really is.
                    from = across(place.x) to down(place.y)
                }
                MotionEvent.ACTION_MOVE ->
                    if (abs(event.rawX - touched.first) > slop || abs(event.rawY - touched.second) > slop) {
                        // This movement is used up here: a quick flick has few others to bring the bin up with.
                        aim(event)
                        return true
                    }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    place.x = across(from.first + (event.rawX - touched.first).toInt())
                    place.y = down(from.second + (event.rawY - touched.second).toInt())
                    windows.updateViewLayout(this, place)
                    aim(event)
                }
                MotionEvent.ACTION_UP -> {
                    if (bin != null) aim(event)
                    if (over) {
                        hide()
                        navigator.pillDropped()
                    } else {
                        hideBin()
                        val density = resources.displayMetrics.density
                        prefs.edit().putInt("pillX", (place.x / density).roundToInt())
                            .putInt("pillY", (place.y / density).roundToInt()).apply()
                    }
                }
                MotionEvent.ACTION_CANCEL -> hideBin()
            }
            return true
        }

        // Kept on the screen, or the next drag would first have to make up what went past its edge.
        private fun across(x: Int) = x.coerceIn(0, maxOf(0, context.resources.displayMetrics.widthPixels - width))

        private fun down(y: Int) = y.coerceIn(0, maxOf(0, context.resources.displayMetrics.heightPixels - height))

        private fun aim(event: MotionEvent) {
            val target = bin ?: showBin()
            // Not laid out yet, it has no place.
            if (target.height == 0) return
            val at = IntArray(2).also(target::getLocationOnScreen)
            val now = overBin(
                event.rawX - (at[0] + target.width / 2f), event.rawY - (at[1] + target.height / 2f), dp(1).toFloat(),
            )
            if (now && !over) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            over = now
        }
    }

    private fun showBin(): View {
        val target = composed { Bin(over) }
        owner?.own(target)
        windows.addView(target, place(LayoutParams.FLAG_NOT_TOUCHABLE, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 32))
        bin = target
        return target
    }

    private fun hideBin() {
        bin?.let { windows.removeView(it) }
        bin = null
        over = false
    }

    fun hide() {
        hideBin()
        ending?.cancel()
        root?.let { windows.removeView(it) }
        root = null
        owner?.end()
        owner = null
        expanded = false
    }
}

@Composable
private fun Floating(navigator: Navigator, expanded: Boolean, leaving: Boolean, expand: (Boolean) -> Unit) {
    val watcher = navigator.watcher
    val alpha by animateFloatAsState(if (leaving) 0.5f else 1f, label = "leaving")
    Column(Modifier.alpha(alpha).padding(ROOM.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // No ripple: cut to the pill's shape, it would cut the shadow too.
        Box(Modifier.clickable(null, null, onClickLabel = stringResource(R.string.report)) { expand(!expanded) }) {
            SpeedPill(navigator)
        }
        val strip = Modifier.widthIn(min = 176.dp, max = 280.dp)
        watcher.section?.let { SectionStrip(it, strip, 6.dp) }
        watcher.warning?.let { WarningStrip(it, strip, 6.dp, named = true) }
        watcher.notice?.let { Said(it) }
        val asked = watcher.ask
        if (asked != null) {
            // Never by swiping: that moves the pill.
            Box(Modifier.width(300.dp)) { ConfirmCard(asked, swipe = false, watcher::answer) }
        } else if (expanded) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.onMap,
                shadowElevation = 6.dp,
                border = mapRim(),
            ) {
                Row(Modifier.padding(horizontal = 4.dp)) {
                    for ((kind, label) in quick) {
                        ShapeButton(kind.category(), kindGlyph(kind.wire()), stringResource(label), Modifier.width(76.dp), size = 60.dp) {
                            watcher.current()?.let { watcher.report(kind, it, false) } ?: watcher.tooWeak()
                            expand(false)
                        }
                    }
                }
            }
        }
    }
}

/** A cross in a circle at the bottom of the screen, as the small window of a video has. */
@Composable
private fun Bin(over: Boolean) {
    val scale by animateFloatAsState(if (over) 1.25f else 1f, label = "bin")
    val colour by animateColorAsState(if (over) Color(0xFFD93025) else Color(0xCC202124), label = "bin")
    // Room around it to grow in.
    Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.scale(scale).size(64.dp).background(colour, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_close), null, Modifier.size(28.dp), tint = Color.White)
        }
    }
}
