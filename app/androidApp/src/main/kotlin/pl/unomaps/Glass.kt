package pl.unomaps

import android.annotation.SuppressLint
import android.app.Activity
import androidx.compose.ui.platform.LocalContext
import android.os.PowerManager
import android.content.IntentFilter
import android.content.Intent
import android.content.Context
import android.content.BroadcastReceiver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorPosition
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** The picture behind a menu is this many times smaller than the screen: it is blurred anyway. */
private const val SMALLER = 6
private const val BLUR = 4
private const val EACH_MS = 100L

/** How far the blur, done three times over, carries a colour on the screen. */
private const val REACH = 3 * BLUR * SMALLER

/** What a pane of glass lies on, blurred, and where on the screen the window it was taken from begins. */
internal class Backdrop {
    /** The panes lying on it now: only what is under them is copied, and nothing while there are none. */
    val panes = mutableSetOf<Pane>()
    var picture by mutableStateOf<ImageBitmap?>(null)
    var left = 0
    var top = 0
}

internal class Pane {
    var at: LayoutCoordinates? = null
}

private val LocalBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** Menus of frosted glass. Each group in one is a [MenuCard]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GlassMenu(
    open: Boolean, close: () -> Unit,
    place: DropdownMenuPopupPositionProvider =
        MenuDefaults.rememberDropdownMenuPopupPositionProvider(MenuAnchorPosition.Below),
    content: @Composable ColumnScope.() -> Unit,
) {
    val activity = LocalActivity.current
    DropdownMenuPopup(open, close, popupPositionProvider = place) {
        // Only while the menu is there, so nothing is copied otherwise. In high contrast nothing shines through.
        val backdrop = remember { Backdrop() }
        if (activity != null && glassy()) LaunchedEffect(activity) {
            while (true) {
                val taken = activity.taken() ?: break
                val at = IntArray(2).also(activity.window.decorView::getLocationOnScreen)
                backdrop.left = at[0]
                backdrop.top = at[1]
                backdrop.picture = withContext(Dispatchers.Default) { taken.blurred() }.asImageBitmap()
                delay(EACH_MS)
            }
        }
        CompositionLocalProvider(LocalBackdrop provides backdrop) { content() }
    }
}

/** Whether panes let through what is under them: as the user chose, and never in the high contrast of a motorcycle. */
private fun glassy() = Appearance.glass && !Rider.on && !saving

/** Whether Android is saving the battery. */
private var saving by mutableStateOf(false)

@Composable
private fun WatchSaver() {
    val context = LocalContext.current
    DisposableEffect(context) {
        val power = context.getSystemService(PowerManager::class.java)
        val heard = object : BroadcastReceiver() {
            override fun onReceive(at: Context, intent: Intent) {
                saving = power.isPowerSaveMode
            }
        }
        context.registerReceiver(heard, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        saving = power.isPowerSaveMode
        onDispose { context.unregisterReceiver(heard) }
    }
}

/**
 * Lets any pane in `content` be of glass while it lies over the map: one copy of the map serves them all. Of the map
 * only, since a picture of the window would have the panes themselves in it.
 */
@SuppressLint("ThreadConstraint") // The blurring is sent off the main thread; what lint points at only measures.
@Composable
fun GlassOverMap(content: @Composable () -> Unit) {
    val activity = LocalActivity.current
    val owner = LocalLifecycleOwner.current
    val backdrop = remember { Backdrop() }
    WatchSaver()
    if (activity != null && glassy()) LaunchedEffect(activity, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var last: Bitmap? = null
            var was = Rect()
            // The bitmap the next copy goes into: one serves until a picture differs from the last.
            var spare: Bitmap? = null
            while (true) {
                val map = activity.window.decorView.surface()
                val under = Rect()
                for (pane in backdrop.panes) {
                    val it = pane.at?.takeIf(LayoutCoordinates::isAttached) ?: continue
                    val from = it.positionOnScreen()
                    val left = from.x.roundToInt()
                    val top = from.y.roundToInt()
                    under.union(Rect(left, top, left + it.size.width, top + it.size.height))
                }
                if (map != null && !under.isEmpty) {
                    val corner = IntArray(2).also(map::getLocationOnScreen)
                    // With what the blur reaches around them.
                    val area = Rect(under).apply { offset(-corner[0], -corner[1]); inset(-REACH, -REACH) }
                    if (area.intersect(0, 0, map.width, map.height) && area.width() >= SMALLER && area.height() >= SMALLER) {
                        val wide = area.width() / SMALLER
                        val high = area.height() / SMALLER
                        val taken = spare?.takeIf { it.width == wide && it.height == high }
                            ?: Bitmap.createBitmap(wide, high, Bitmap.Config.ARGB_8888)
                        spare = taken
                        // A map that stands still costs no blurring and no drawing.
                        val copied = copied { PixelCopy.request(map, area, taken, it, main) }
                        if (copied && (area != was || last?.sameAs(taken) != true)) {
                            spare = last
                            last = taken
                            was = area
                            val picture = withContext(Dispatchers.Default) { taken.blurred() }.asImageBitmap()
                            backdrop.left = corner[0] + area.left
                            backdrop.top = corner[1] + area.top
                            backdrop.picture = picture
                        }
                    }
                }
                delay(EACH_MS)
            }
        }
    }
    CompositionLocalProvider(LocalBackdrop provides backdrop, content = content)
}

/** A menu of one group. */
@Composable
fun FloatingMenu(open: Boolean, close: () -> Unit, width: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) =
    GlassMenu(open, close) { MenuCard(width = width, content = content) }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MenuCard(
    modifier: Modifier = Modifier, index: Int = 0, count: Int = 1, width: Dp = 0.dp, shape: Shape? = null,
    elevation: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit,
) {
    val shapes = MenuDefaults.groupShape(index, count)
    DropdownMenuGroup(
        shapes, modifier.widthIn(min = width).glass(shape ?: shapes.shape, elevation).verticalScroll(rememberScrollState()),
        containerColor = Color.Transparent, shadowElevation = 0.dp, content = content,
    )
}

/**
 * A pane over the backdrop: a card's colour let through, with light caught along its upper edge. `thick`, from 0 to 1, is
 * how little shows: more where there is much to read on it. Without glass it is a card of the colour `solid`.
 */
@Composable
internal fun Modifier.glass(
    shape: Shape, elevation: Dp = 8.dp, thick: Float = 0.62f, solid: Color = MaterialTheme.colorScheme.onMap,
): Modifier {
    val backdrop = LocalBackdrop.current?.takeIf { glassy() }
    if (backdrop == null) {
        val edge = mapRim()
        return shadow(elevation, shape).clip(shape).background(solid).then(if (edge == null) Modifier else Modifier.border(edge, shape))
    }
    val tint = MaterialTheme.colorScheme.surfaceContainerHigh
    val pane = remember { Pane() }
    var place by remember { mutableStateOf<Offset?>(null) }
    DisposableEffect(backdrop) {
        backdrop.panes += pane
        onDispose { backdrop.panes -= pane }
    }
    val rim = if (MaterialTheme.colorScheme.dark) DarkRim
    else listOf(Color.White.copy(alpha = 0.9f), Color.Black.copy(alpha = 0.08f))
    return shadow(elevation, shape).clip(shape).onGloballyPositioned { pane.at = it; place = it.positionOnScreen() }.drawBehind {
        val picture = backdrop.picture
        val here = place
        drawRect(solid)
        if (picture != null && here != null) {
            drawImage(
                picture,
                dstOffset = IntOffset(backdrop.left - here.x.roundToInt(), backdrop.top - here.y.roundToInt()),
                dstSize = IntSize(picture.width * SMALLER, picture.height * SMALLER),
                filterQuality = FilterQuality.Low,
            )
            drawRect(tint.copy(alpha = thick))
        }
    }.border(1.dp, Brush.verticalGradient(rim), shape)
}

/** The window as it is now, made small: the map, which is a surface of its own, with the screen over it. */
private suspend fun Activity.taken(): Bitmap? {
    val root = window.decorView
    if (root.width < SMALLER || root.height < SMALLER) return null
    val screen = Bitmap.createBitmap(root.width / SMALLER, root.height / SMALLER, Bitmap.Config.ARGB_8888)
    if (!copied { PixelCopy.request(window, screen, it, main) }) return null
    val map = root.surface() ?: return screen
    val under = Bitmap.createBitmap(
        (map.width / SMALLER).coerceAtLeast(1), (map.height / SMALLER).coerceAtLeast(1), Bitmap.Config.ARGB_8888,
    )
    if (!copied { PixelCopy.request(map, under, it, main) }) return null
    val at = IntArray(2).also(map::getLocationInWindow)
    val left = at[0] / SMALLER
    val top = at[1] / SMALLER
    return Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888).also {
        with(Canvas(it)) {
            drawBitmap(under, null, Rect(left, top, left + under.width, top + under.height), null)
            drawBitmap(screen, 0f, 0f, null)
        }
    }
}

private val main by lazy { Handler(Looper.getMainLooper()) }

private suspend fun copied(request: (PixelCopy.OnPixelCopyFinishedListener) -> Unit): Boolean =
    suspendCancellableCoroutine { waiting ->
        // A window or a map that is just going away has nothing to copy, and says so by throwing.
        try {
            request { result -> if (waiting.isActive) waiting.resume(result == PixelCopy.SUCCESS) }
        } catch (_: IllegalArgumentException) {
            waiting.resume(false)
        }
    }

internal fun View.surface(): SurfaceView? = when {
    !isShown -> null
    this is SurfaceView -> takeIf { it.holder.surface?.isValid == true }
    this is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).surface() }
    else -> null
}

private fun Bitmap.blurred(): Bitmap {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    // Three plain averages are as good as a true Gaussian to the eye.
    repeat(3) { blur(pixels, width, height, BLUR) }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/** Each pixel made the average of those within `radius` of it, along the rows and then the columns. */
internal fun blur(pixels: IntArray, width: Int, height: Int, radius: Int) {
    fun line(start: Int, step: Int, length: Int, out: IntArray) {
        val n = 2 * radius + 1
        var r = 0
        var g = 0
        var b = 0
        fun at(i: Int) = pixels[start + i.coerceIn(0, length - 1) * step]
        for (i in -radius..radius) at(i).let { r += it shr 16 and 255; g += it shr 8 and 255; b += it and 255 }
        for (i in 0 until length) {
            out[i] = (255 shl 24) or (r / n shl 16) or (g / n shl 8) or (b / n)
            val next = at(i + radius + 1)
            val last = at(i - radius)
            r += (next shr 16 and 255) - (last shr 16 and 255)
            g += (next shr 8 and 255) - (last shr 8 and 255)
            b += (next and 255) - (last and 255)
        }
        for (i in 0 until length) pixels[start + i * step] = out[i]
    }
    val out = IntArray(maxOf(width, height))
    for (y in 0 until height) line(y * width, 1, width, out)
    for (x in 0 until width) line(x, width, height, out)
}
