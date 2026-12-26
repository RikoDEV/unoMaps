package pl.unomaps

import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The article about a place as a card: its picture, the first lines, more on a tap, and whose the words are. */
@Composable
fun AboutPlace(article: Article) {
    var whole by rememberSaveable(article.url) { mutableStateOf(false) }
    val context = LocalContext.current
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Column(Modifier.animateContentSize()) {
            article.picture?.let {
                Image(it, null, Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentScale = ContentScale.Crop)
            }
            Text(
                article.extract,
                Modifier.fillMaxWidth().clickable { whole = !whole }.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (whole) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
            )
            TextButton({ context.browse(Uri.parse(article.url)) }, modifier = Modifier.padding(horizontal = 4.dp), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.wikipedia_source))
            }
        }
    }
}
