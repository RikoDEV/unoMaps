package pl.unomaps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** How long the menu waits for a tap before it gives the map back. */
private const val IDLE_MS = 6_000L

/** The menu's window cuts off what it does not hold, and with corners this round the cut would show. */
private val ShadowRoom = 10.dp

/** The zoom and the sound of the drive under one button. When not everything is said, a mark on it shows that. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CogButton(navigator: Navigator, onZoom: (Double) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        val said = stringResource(navigator.sound.label)
        PartSurface(
            60.dp, RoundedCornerShape(26.dp, 6.dp, 6.dp, 26.dp), null, MaterialTheme.colorScheme.onSurface, { open = true },
        ) {
            Icon(
                painterResource(R.drawable.ic_settings), stringResource(R.string.map_and_sound),
                Modifier.size(26.dp).semantics { stateDescription = said },
            )
            if (navigator.sound != SoundMode.All) Icon(
                painterResource(navigator.sound.icon), null,
                Modifier.align(Alignment.TopEnd).padding(top = 5.dp, end = 5.dp).size(16.dp),
                tint = MaterialTheme.colorScheme.error,
            )
        }
        val density = LocalDensity.current
        val place = remember(density) { with(density) { OverStrip((8.dp - ShadowRoom).roundToPx(), (StripGap + ReportWidth + ShadowRoom).roundToPx()) } }
        GlassMenu(open, { open = false }, place) { MenuCard(Modifier.padding(ShadowRoom), width = 220.dp, shape = RoundedCornerShape(34.dp), elevation = 3.dp) {
            var taps by remember { mutableIntStateOf(0) }
            // Longer for those who told the phone that they need longer.
            val wait = LocalAccessibilityManager.current
                ?.calculateRecommendedTimeoutMillis(IDLE_MS, containsIcons = true, containsText = true, containsControls = true)
                ?: IDLE_MS
            LaunchedEffect(taps) { delay(wait); open = false }
            // It stays open under the zoom, which is often tapped more than once.
            Row(Modifier.width(220.dp).padding(horizontal = 8.dp, vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
                ZoomHalf(R.drawable.ic_s_remove, R.string.zoom_out, RoundedCornerShape(26.dp, 10.dp, 10.dp, 26.dp)) { taps++; onZoom(-1.0) }
                ZoomHalf(R.drawable.ic_s_add, R.string.zoom_in, RoundedCornerShape(10.dp, 26.dp, 26.dp, 10.dp)) { taps++; onZoom(1.0) }
            }
            val modes = SoundMode.entries
            modes.forEachIndexed { i, mode ->
                DropdownMenuItem(
                    onClick = { navigator.choose(mode); open = false },
                    text = { Text(stringResource(mode.label)) },
                    shape = when (i) {
                        0 -> MenuDefaults.leadingItemShape
                        modes.lastIndex -> MenuDefaults.trailingItemShape
                        else -> MenuDefaults.middleItemShape
                    },
                    leadingIcon = { Icon(painterResource(mode.icon), null) },
                    trailingContent = if (mode == navigator.sound) {
                        { Icon(painterResource(R.drawable.ic_check), null) }
                    } else null,
                )
            }
        } }
    }
}

/** Just above the strip and level with its right end, which is `past` the button that opens the menu. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private class OverStrip(private val gap: Int, private val past: Int) : DropdownMenuPopupPositionProvider {
    override val transformOrigin = TransformOrigin(1f, 1f)

    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ) = IntOffset(
        (anchorBounds.right + past - popupContentSize.width).coerceAtLeast(0),
        (anchorBounds.top - gap - popupContentSize.height).coerceAtLeast(0),
    )
}

@Composable
private fun RowScope.ZoomHalf(icon: Int, label: Int, shape: Shape, onClick: () -> Unit) {
    Surface(
        onClick, Modifier.weight(1f).height(DriveLineHeight), shape = shape,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), stringResource(label), Modifier.size(26.dp)) }
    }
}
