package pl.unomaps

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val ABOUT = "https://mangrove.reviews"

/** Gold, as stars are everywhere. */
private val Gold = Color(0xFFF9AB00)

private val words = listOf(R.string.stars_1, R.string.stars_2, R.string.stars_3, R.string.stars_4, R.string.stars_5)

/** Five stars filled to `given`, to the nearest half. */
@Composable
private fun Stars(given: Double, size: Dp) {
    val halves = Math.round(given * 2).toInt()
    val words = stringResource(R.string.stars_of_five, Math.round(given).toInt())
    Row {
        for (i in 1..5) {
            val icon = when {
                halves >= i * 2 -> R.drawable.ic_star
                halves == i * 2 - 1 -> R.drawable.ic_star_half
                else -> R.drawable.ic_star_line
            }
            Icon(painterResource(icon), if (i == 1) words else null, Modifier.size(size), tint = Gold)
        }
    }
}

/** Five large stars to tap; `chosen` of them filled. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StarPicker(chosen: Int, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
        for (i in 1..5) {
            IconButton({ onPick(i) }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(56.dp)) {
                Icon(
                    painterResource(if (i <= chosen) R.drawable.ic_star else R.drawable.ic_star_line),
                    stringResource(R.string.stars_of_five, i), Modifier.size(40.dp),
                    tint = if (i <= chosen) Gold else MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

/** "4.5 ★★★★★ (12)", as it stands beside a place's name. */
@Composable
fun ScoreLine(score: Score, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("%.1f".format(LocalConfiguration.current.locales[0], score.mean), style = MaterialTheme.typography.bodyMedium)
        Stars(score.mean, 16.dp)
        Text("(${score.count})", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The mean large on one side, and on the other how many gave each number of stars. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Summary(score: Score, reviews: List<Review>) {
    val most = (1..5).maxOf { n -> reviews.count { it.stars == n } }.coerceAtLeast(1)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("%.1f".format(LocalConfiguration.current.locales[0], score.mean), style = MaterialTheme.typography.displayMediumEmphasized)
            Stars(score.mean, 18.dp)
            Text(
                pluralStringResource(R.plurals.review_count, score.count, score.count),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (n in 5 downTo 1) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$n", Modifier.width(10.dp), style = MaterialTheme.typography.labelMedium)
                    Box(
                        Modifier.weight(1f).height(8.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        val share = reviews.count { it.stars == n } / most.toFloat()
                        if (share > 0f) Box(Modifier.fillMaxWidth(share).fillMaxHeight().clip(CircleShape).background(Gold))
                    }
                }
            }
        }
    }
}

/** The first letter of the name signed with, or a figure where none was. */
@Composable
private fun Avatar(name: String?) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) {
            val letter = name?.firstOrNull(Char::isLetterOrDigit)
            if (letter == null) {
                Icon(painterResource(R.drawable.ic_person), null, Modifier.size(22.dp))
            } else {
                Text(letter.uppercase(), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** "2 weeks ago", or the date once it is long past. */
private fun ago(at: Long) = DateUtils.getRelativeTimeSpanString(
    at * 1000, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS,
).toString()

/** One review on its own card, with what can be done about it behind the three dots. */
@Composable
private fun ReviewCard(review: Review, mine: Boolean, actions: List<Pair<Int, () -> Unit>>) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (mine) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(review.nickname)
                Column(Modifier.weight(1f)) {
                    Text(
                        if (mine) stringResource(R.string.your_review)
                        else review.nickname ?: stringResource(R.string.anonymous),
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        ago(review.at), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                var open by remember { mutableStateOf(false) }
                Box {
                    IconButton({ open = true }, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more)) }
                    FloatingMenu(open, { open = false }) {
                        actions.forEach { (label, act) ->
                            DropdownMenuItem({ Text(stringResource(label)) }, { open = false; act() })
                        }
                    }
                }
            }
            review.stars?.let { Box(Modifier.padding(top = 8.dp)) { Stars(it.toDouble(), 18.dp) } }
            if (review.opinion.isNotBlank()) {
                Text(review.opinion, Modifier.padding(top = 6.dp, end = 12.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** A place's reviews tab: the figures, a way to add to them, what people have written, and whose the words are. */
@Composable
fun ReviewsSection(
    name: String,
    reviews: List<Review>,
    own: Review?,
    publishing: Boolean,
    linked: Boolean,
    linkedName: String,
    onPublish: (stars: Int, opinion: String, nickname: String, link: Boolean, done: (Boolean) -> Unit) -> Unit,
    onDelete: () -> Unit,
    onReport: (Review) -> Unit,
) {
    // The stars the page for writing opens with; 0 while it is shut.
    var writing by rememberSaveable(name) { mutableIntStateOf(0) }
    var removing by remember(name) { mutableStateOf(false) }
    var reporting by remember(name) { mutableStateOf<Review?>(null) }
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
        score(reviews)?.let { Summary(it, reviews) }
        if (own == null) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.rate_place), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(if (reviews.isEmpty()) R.string.no_reviews else R.string.rate_place_hint),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    StarPicker(0) { writing = it }
                }
            }
        }
        reviews.forEach { review ->
            val mine = review.signature == own?.signature
            ReviewCard(
                review, mine,
                if (mine) listOf<Pair<Int, () -> Unit>>(
                    R.string.edit_review to { writing = review.stars ?: 1 }, R.string.delete_review to { removing = true },
                ) else listOf<Pair<Int, () -> Unit>>(R.string.report_review to { reporting = review }),
            )
        }
        Text(
            stringResource(R.string.reviews_source),
            Modifier.fillMaxWidth().clickable { context.browse(Uri.parse(ABOUT)) }.padding(vertical = 12.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }

    if (writing > 0) {
        Dialog(
            onDismissRequest = { writing = 0 },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            WriteReview(name, own, writing, publishing, linked, linkedName, onClose = { writing = 0 }, onPublish = onPublish)
        }
    }
    if (removing) {
        Ask(R.string.delete_review_title, R.string.delete_review_ask, R.string.delete_review, { removing = false }, onDelete)
    }
    reporting?.let { review ->
        Ask(R.string.report_review_title, R.string.report_review_ask, R.string.report_review, { reporting = null }) {
            onReport(review)
        }
    }
}

@Composable
private fun Ask(title: Int, text: Int, yes: Int, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        onDismissRequest = dismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text)) },
        confirmButton = { TextButton({ dismiss(); confirm() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(yes)) } },
        dismissButton = { TextButton(dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The whole screen for writing: stars first, then words, the name to sign with, and what publishing means. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WriteReview(
    place: String,
    before: Review?,
    opening: Int,
    publishing: Boolean,
    linked: Boolean,
    linkedName: String,
    onClose: () -> Unit,
    onPublish: (Int, String, String, Boolean, (Boolean) -> Unit) -> Unit,
) {
    var stars by rememberSaveable { mutableIntStateOf(opening) }
    var opinion by rememberSaveable { mutableStateOf(before?.opinion.orEmpty()) }
    var nickname by rememberSaveable { mutableStateOf(before?.nickname ?: if (linked) linkedName else "") }
    var link by rememberSaveable { mutableStateOf(linked) }
    var failed by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel)) }
                Text(
                    place, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Button(
                    onClick = {
                        failed = false
                        onPublish(stars, opinion, nickname, link) { sent -> if (sent) onClose() else failed = true }
                    },
                    shapes = ButtonDefaults.shapes(),
                    enabled = stars > 0 && !publishing,
                ) { Text(stringResource(R.string.publish)) }
            }
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    StarPicker(stars) { stars = it }
                    Text(
                        if (stars in 1..5) stringResource(words[stars - 1]) else "",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (failed) Text(stringResource(R.string.review_failed), color = MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    opinion, { opinion = it.take(LONGEST_OPINION) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.review_words)) }, minLines = 5,
                    shape = MaterialTheme.shapes.large,
                    supportingText = {
                        Text("${opinion.length}/$LONGEST_OPINION", Modifier.fillMaxWidth(), textAlign = TextAlign.End)
                    },
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(nickname.trim().ifEmpty { null })
                    OutlinedTextField(
                        nickname, { nickname = it.take(LONGEST_NICKNAME) }, Modifier.weight(1f),
                        label = { Text(stringResource(R.string.review_nickname)) }, singleLine = true,
                        shape = MaterialTheme.shapes.large,
                    )
                }
                // A review already published keeps the key it has.
                if (before == null) {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Row(
                            Modifier.toggleable(link, role = Role.Switch) {
                                link = it
                                if (it && nickname.isBlank()) nickname = linkedName
                            }.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.link_reviews), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    stringResource(if (link) R.string.link_reviews_on else R.string.link_reviews_off),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OnOff(link)
                        }
                    }
                }
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_info), null, Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(stringResource(R.string.review_is_public), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
