package pl.unomaps

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Whether the app is being read in Polish, for the words that are searched by. */
@Composable
fun polish(): Boolean = LocalConfiguration.current.locales[0].language == "pl"

/**
 * The search, over the whole screen: what has been searched and saved before, what the typed letters could mean, and a
 * way to choose a spot on the map instead. `onNearby` is given the kind of place to look for, or null for the saved ones.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SearchPage(
    model: MapViewModel, near: Point, from: Point?, hint: Int, truck: Boolean, onNearby: (Category?) -> Unit,
    onPlace: (Place) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val typed = model.typed
    val polish = polish()
    // The cursor goes to the end of words put there for the user.
    var field by remember { mutableStateOf(TextFieldValue(typed, TextRange(typed.length))) }
    if (field.text != typed) field = TextFieldValue(typed, TextRange(typed.length))

    LaunchedEffect(Unit) {
        // A window just opened takes no keyboard at once.
        delay(150)
        focus.requestFocus()
        keyboard?.show()
    }

    fun submit(words: String) {
        keyboard?.hide()
        model.submit(words, near)
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.statusBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            TextField(
                value = field,
                onValueChange = {
                    val changed = it.text != field.text
                    field = it
                    if (changed) model.type(it.text, near)
                },
                modifier = Modifier.fillMaxWidth().padding(12.dp).focusRequester(focus),
                placeholder = { Text(stringResource(hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit(typed) }),
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                leadingIcon = {
                    IconButton(onClick = { keyboard?.hide(); model.closeSearch() }, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
                trailingIcon = {
                    if (typed.isEmpty()) SpeakButton(hint, onPress = { keyboard?.hide() }, onWords = ::submit)
                    else {
                        IconButton(onClick = { model.type("", near) }, shapes = IconButtonDefaults.shapes()) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear))
                        }
                    }
                },
            )
            ConnectionNote(Modifier.padding(horizontal = 12.dp))
            if (model.suggesting) LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 32.dp))

            val words = words(typed)
            // What is kept on the phone answers from the first letter.
            fun fits(text: String) = words(text).let { found -> words.all { w -> found.any { it.startsWith(w) } } }
            val savedFit = if (words.isEmpty()) emptyList() else model.saved.filter { fits(it.name) }.take(3)
            val earlier = model.queries.filter { words.isEmpty() || fits(it) && !it.equals(typed.trim(), ignoreCase = true) }
                .take(if (words.isEmpty()) 6 else 3)

            LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
                if (words.isEmpty()) {
                    item { Shortcuts(model.saved, truck, { keyboard?.hide(); onNearby(it) }, onPlace) }
                    items(earlier) { QueryRow(it, "", R.drawable.ic_s_clock, { submit(it) }) { model.type(it, near) } }
                    items(model.recent) { PlaceRow(it, from, "", onPlace) }
                    if (model.recent.isNotEmpty() || model.queries.isNotEmpty()) item {
                        TextButton(model::forgetRecent, modifier = Modifier.padding(horizontal = 16.dp), shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.forget_recent))
                        }
                    }
                } else {
                    items(savedFit) { place ->
                        PlaceRow(place, from, typed, onPlace, stringResource(R.string.saved_on, stringResource(place.list.label)))
                    }
                    items(earlier) { QueryRow(it, typed, R.drawable.ic_s_clock, { submit(it) }) { model.type(it, near) } }
                    item { QueryRow(typed.trim(), "", R.drawable.ic_search, { submit(typed) }) { model.type(typed, near) } }
                    items(typesBeginning(typed, polish)) { type ->
                        val word = type.word(polish)
                        QueryRow(word, typed, R.drawable.ic_search, { submit(word) }) { model.type("$word ", near) }
                    }
                    items(model.suggestions.filterNot { found -> savedFit.any { it.sameSpot(found) } }.take(8)) {
                        PlaceRow(it, from, typed, onPlace)
                    }
                }
                item {
                    HorizontalDivider(thickness = 8.dp, color = MaterialTheme.colorScheme.surfaceContainerHigh)
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.pick_on_map)) },
                        leadingContent = { Box(Modifier.width(48.dp), Alignment.Center) { Icon(painterResource(R.drawable.ic_s_map), null) } },
                        trailingContent = {
                            FilledTonalButton(onClick = { keyboard?.hide(); model.pickOnMap() }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.pick_map_button))
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        }
    }
}

/** What a driver looks for most, large enough to hit while driving; then home and work, where saved, and the other kinds. */
@Composable
private fun Shortcuts(saved: List<Place>, truck: Boolean, onNearby: (Category?) -> Unit, onPlace: (Place) -> Unit) {
    val large = listOf(null) + if (truck) listOf(Category.TruckFuel, Category.TruckParking, Category.Charging)
    else listOf(Category.Fuel, Category.Parking, Category.Charging)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.spacedBy(StripGap)) {
        large.forEachIndexed { i, kind ->
            val start = if (i == 0) 24.dp else 8.dp
            val end = if (i == large.lastIndex) 24.dp else 8.dp
            Surface(
                { onNearby(kind) }, Modifier.weight(1f).heightIn(min = 76.dp), shape = RoundedCornerShape(start, end, end, start),
                color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Column(
                    Modifier.padding(horizontal = 2.dp, vertical = 12.dp), Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                    Alignment.CenterHorizontally,
                ) {
                    Icon(painterResource(kind?.icon ?: R.drawable.ic_saved), null, Modifier.size(26.dp))
                    Text(
                        stringResource(kind?.label ?: R.string.category_saved), style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    val kept = listOfNotNull(saved.firstOrNull { it.list == SavedList.Home }, saved.firstOrNull { it.list == SavedList.Work })
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        kept.forEach { Shortcut(it.list.label, it.list.icon) { onPlace(it) } }
        Category.entries.filter { it !in large && (!it.truck || truck) }.forEach { Shortcut(it.label, it.icon) { onNearby(it) } }
    }
}

@Composable
private fun Shortcut(label: Int, icon: Int, onClick: () -> Unit) = AssistChip(
    onClick = onClick,
    label = { Text(stringResource(label)) },
    leadingIcon = { Icon(painterResource(icon), null, Modifier.size(18.dp)) },
    shape = CircleShape,
)

/** The part already typed is faint, so that what would be added to it stands out. */
@Composable
private fun matched(text: String, typed: String): AnnotatedString {
    val faint = MaterialTheme.colorScheme.onSurfaceVariant
    val start = typed.trim().takeIf(String::isNotEmpty)?.let { text.indexOf(it, ignoreCase = true) } ?: -1
    return buildAnnotatedString {
        if (start < 0) {
            append(text)
        } else {
            val end = start + typed.trim().length
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(0, start)) }
            withStyle(SpanStyle(color = faint)) { append(text.substring(start, end)) }
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(end)) }
        }
    }
}

/** A search to run: the row runs it, the arrow puts its words in the field to be added to. */
@Composable
private fun QueryRow(words: String, typed: String, icon: Int, onClick: () -> Unit, onFill: () -> Unit) {
    ListItem(
        headlineContent = { Text(matched(words, typed)) },
        leadingContent = {
            Box(Modifier.width(48.dp), Alignment.Center) {
                Box(
                    Modifier.size(36.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                    Alignment.Center,
                ) { Icon(painterResource(icon), null, Modifier.size(20.dp)) }
            }
        },
        trailingContent = {
            IconButton(onFill, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_fill), stringResource(R.string.fill_search)) }
        },
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun PlaceRow(place: Place, from: Point?, typed: String, onClick: (Place) -> Unit, note: String? = null) {
    ListItem(
        headlineContent = { Text(matched(place.name, typed), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = (note ?: place.detail.takeIf { it.isNotEmpty() })?.let {
            { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        leadingContent = {
            Column(Modifier.width(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (note != null) ListBadge(place.list) else PlaceBadge(lookOf(place.kind))
                from?.let {
                    Text(formatDistance(distanceMetres(it, place.point)), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        },
        modifier = Modifier.clickable { onClick(place) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}
