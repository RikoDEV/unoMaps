package pl.unomaps

import android.app.Activity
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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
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

/** What a menu lies on, blurred, and where on the screen the window it was taken from begins. */
internal class Backdrop {
    var picture by mutableStateOf<ImageBitmap?>(null)
    var left = 0
    var top = 0
}

private val LocalBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** Menus of frosted glass. Each group in one is a [MenuCard]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GlassMenu(open: Boolean, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val activity = LocalActivity.current
    DropdownMenuPopup(open, close) {
        // Only while the menu is there, so nothing is copied otherwise. In high contrast nothing shines through.
        val backdrop = remember { Backdrop() }
        if (activity != null && !Rider.on) LaunchedEffect(activity) {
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

/** A menu of one group. */
@Composable
fun FloatingMenu(open: Boolean, close: () -> Unit, width: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) =
    GlassMenu(open, close) { MenuCard(width = width, content = content) }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MenuCard(index: Int = 0, count: Int = 1, width: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    val shapes = MenuDefaults.groupShape(index, count)
    DropdownMenuGroup(
        shapes, Modifier.widthIn(min = width).glass(shapes.shape).verticalScroll(rememberScrollState()),
        containerColor = Color.Transparent, shadowElevation = 0.dp, content = content,
    )
}

/** A pane over the backdrop: a card's colour let through, with light caught along its upper edge. */
@Composable
private fun Modifier.glass(shape: Shape): Modifier {
    val backdrop = LocalBackdrop.current
    val tint = MaterialTheme.colorScheme.surfaceContainerHigh
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    var at by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val rim = if (dark) listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.06f))
    else listOf(Color.White.copy(alpha = 0.9f), Color.Black.copy(alpha = 0.08f))
    return shadow(8.dp, shape).clip(shape).onGloballyPositioned { at = it }.drawBehind {
        val picture = backdrop?.picture
        val here = at?.takeIf { it.isAttached }?.positionOnScreen()
        if (picture == null || here == null) {
            drawRect(tint)
        } else {
            drawImage(
                picture,
                dstOffset = IntOffset(backdrop.left - here.x.roundToInt(), backdrop.top - here.y.roundToInt()),
                dstSize = IntSize(picture.width * SMALLER, picture.height * SMALLER),
                filterQuality = FilterQuality.Low,
            )
            drawRect(tint.copy(alpha = 0.62f))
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

private fun View.surface(): SurfaceView? = when {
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
