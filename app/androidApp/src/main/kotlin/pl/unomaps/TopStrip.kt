package pl.unomaps

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** As tall as the speed pill, which is on the same line while driving. */
val TopLineHeight = 50.dp

private val Inner = RoundedCornerShape(6.dp)
private val Left = RoundedCornerShape(25.dp, 6.dp, 6.dp, 25.dp)
private val Right = RoundedCornerShape(6.dp, 25.dp, 25.dp, 6.dp)

/**
 * Search, voice and one more button, in the top right corner of every map. With `wide` the search takes the rest of the
 * line and says what is searched for; without it there is room for the speed.
 */
@Composable
fun SearchStrip(
    wide: Boolean, words: String, hint: Int, onSearch: () -> Unit, onWords: (String) -> Unit, modifier: Modifier = Modifier,
    end: @Composable () -> Unit,
) {
    Row(modifier.shadow(6.dp, CircleShape), Arrangement.spacedBy(StripGap)) {
        if (wide) Surface(
            onSearch, Modifier.weight(1f).height(TopLineHeight).glass(Left, 0.dp),
            shape = Left, color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Row(Modifier.fillMaxHeight().padding(start = 16.dp, end = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_search), null)
                Text(
                    words.ifEmpty { stringResource(hint) }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (words.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
            }
        } else TopPart(R.drawable.ic_search, hint, Left, onSearch)
        rememberListening(hint, onWords)?.let { TopPart(R.drawable.ic_mic, R.string.speak_search, Inner, it) }
        end()
    }
}

@Composable
private fun TopPart(icon: Int, label: Int, shape: Shape, onClick: () -> Unit) {
    // On a narrow phone the speed needs the room more.
    val width = if (LocalConfiguration.current.screenWidthDp < 360) 48.dp else 54.dp
    PartSurface(width, shape, null, MaterialTheme.colorScheme.onSurface, onClick, height = TopLineHeight) {
        Icon(painterResource(icon), stringResource(label))
    }
}

/** The last button of the strip. */
@Composable
fun TopEnd(icon: Int, label: Int, onClick: () -> Unit) = TopPart(icon, label, Right, onClick)

/** A row of shortcuts under the strip, of the same glass. */
@Composable
fun GlassChips(content: @Composable () -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { content() }

@Composable
fun GlassChip(icon: Int, label: Int, onClick: () -> Unit) {
    // Lower than a finger needs, so with room for one around it. The shadow is in that room too.
    Box(Modifier.height(48.dp), Alignment.Center) {
        Row(
            Modifier.height(36.dp).glass(CircleShape, 3.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
            Text(stringResource(label), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge)
        }
    }
}
