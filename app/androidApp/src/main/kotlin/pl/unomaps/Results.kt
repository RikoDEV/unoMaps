package pl.unomaps

import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalConfiguration
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date

/** The mark of a saved list, the same size as the mark of a kind of place. */
@Composable
fun ListBadge(list: SavedList) {
    Box(Modifier.size(36.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
        Icon(painterResource(list.icon), null, Modifier.size(20.dp), MaterialTheme.colorScheme.onPrimary)
    }
}

/** What a place is, in words: its cuisine where it has one, else its kind. Null for what has neither. */
@Composable
fun placeLabel(place: Place): String? {
    val resources = LocalResources.current
    return place.extras["cuisine"]?.let { tag -> cuisineWords(tag) { resources.getStringArray(it.words).first() } }
        ?: lookOf(place.kind).label?.let { stringResource(it) }
}

/** "Open · Closes 21:00", in green or red; nothing where the hours are not known. */
@Composable
fun openState(hours: String?): Pair<String, androidx.compose.ui.graphics.Color>? {
    if (hours == null) return null
    val context = LocalContext.current
    val now = LocalDateTime.now()
    val state = opening(hours, now) ?: return null
    val colour = if (state.open) fastColour() else MaterialTheme.colorScheme.error
    val word = stringResource(if (state.open) R.string.open_now else R.string.closed_now)
    val change = state.change ?: return word to colour
    val time = DateFormat.getTimeFormat(context).format(Date.from(change.atZone(ZoneId.systemDefault()).toInstant()))
    // The day is said where it is not the next time the clock shows that hour.
    val at = if (change.isBefore(now.plusHours(24))) time
    else change.dayOfWeek.getDisplayName(TextStyle.SHORT, LocalConfiguration.current.locales[0]) + " " + time
    return "$word · ${stringResource(if (state.open) R.string.closes_at else R.string.opens_at, at)}" to colour
}

/** The title of what is shown, with the filters and the order under it. */
@Composable
fun ResultsHeader(title: String, model: MapViewModel, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, maxLines = 1)
        FilledTonalIconButton(onClose, shapes = IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear)) }
    }
    if (model.results.size < 2 && model.filters.isEmpty()) return
    val now = remember(model.results) { LocalDateTime.now() }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        var ordering by remember { mutableStateOf(false) }
        Box {
            FilterChip(
                selected = model.order != ResultOrder.Relevance,
                onClick = { ordering = true },
                label = { Text(stringResource(model.order.label)) },
                trailingIcon = { Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(18.dp)) },
                shape = CircleShape,
            )
            FloatingMenu(ordering, { ordering = false }) {
                ResultOrder.entries.forEach { order ->
                    DropdownMenuItem({ Text(stringResource(order.label)) }, { ordering = false; model.order(order) })
                }
            }
        }
        ResultFilter.entries.filter { it in model.filters || it.worthOffering(model.results, now) }.forEach { filter ->
            FilterChip(
                selected = filter in model.filters,
                onClick = { model.filter(filter) },
                label = { Text(stringResource(filter.label)) },
                shape = CircleShape,
            )
        }
    }
}

/** The results as cards: what each is, whether it is open and how far, and what can be done with it at once. */
@Composable
fun ResultsList(
    places: List<Place>,
    saved: List<Place>,
    distance: (Place) -> String?,
    action: Int,
    onClick: (Place) -> Unit,
    onRoute: (Place) -> Unit,
    onSave: (Place, SavedList?) -> Unit,
    modifier: Modifier = Modifier,
    score: (Place) -> Score? = { null },
    charging: (Place) -> Charging? = { null },
) {
    LazyColumn(modifier) {
        items(places) { place ->
            Column(Modifier.fillMaxWidth().clickable { onClick(place) }.padding(horizontal = 8.dp, vertical = 10.dp)) {
                Text(place.name, style = MaterialTheme.typography.titleLarge)
                listOfNotNull(placeLabel(place), place.detail.takeIf { it.isNotEmpty() }).joinToString(" · ")
                    .takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                score(place)?.let { ScoreLine(it) }
                val state = openState(place.hours)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    state?.let { (words, colour) -> Text(words, style = MaterialTheme.typography.bodyMedium, color = colour) }
                    distance(place)?.let {
                        Text(
                            if (state == null) it else "· $it",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val station = charging(place)
                station?.let { ChargingPills(it) }
                PlaceActions(
                    place, saved.firstOrNull { it.sameSpot(place) }, action, { onRoute(place) }, { onSave(place, it) },
                )
            }
            HorizontalDivider()
        }
        // Whose the figures on the pills are; each station's own page says on what terms.
        val sources = places.mapNotNull { charging(it)?.source }.distinct()
        if (sources.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.charging_source, "Open Charge Map: " + sources.joinToString()),
                    Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Directions, then whatever else can be done with this place, in one row that scrolls. */
@Composable
fun PlaceActions(
    place: Place, kept: Place?, action: Int, onRoute: () -> Unit, onSave: (SavedList?) -> Unit,
    /** Setting off at once, where that is offered. */
    onStart: (() -> Unit)? = null,
    /** False on a place's own page, which has saving and sharing in its header. */
    keeping: Boolean = true,
) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp), Arrangement.spacedBy(8.dp)) {
        Button(onRoute, shapes = ButtonDefaults.shapes()) {
            Icon(
                painterResource(if (action == R.string.directions) R.drawable.ic_directions else R.drawable.ic_s_add),
                null, Modifier.padding(end = 8.dp).size(18.dp),
            )
            Text(stringResource(action))
        }
        onStart?.let { ActionButton(R.string.start, R.drawable.ic_navigation, it) }
        place.phone?.let { phone -> ActionButton(R.string.call, R.drawable.ic_s_phone) { context.dial(phone) } }
        webAddress(place.extras["menu"])?.let { ActionButton(R.string.menu_card, R.drawable.ic_food) { context.browse(it) } }
        webAddress(place.website)?.let { ActionButton(R.string.website, R.drawable.ic_s_globe) { context.browse(it) } }
        if (keeping) {
            var choosing by remember { mutableStateOf(false) }
            Box {
                ActionButton(
                    if (kept == null) R.string.save else R.string.saved,
                    kept?.list?.icon ?: R.drawable.ic_saved,
                ) { choosing = true }
                SaveMenu(choosing, kept, { choosing = false }, onSave)
            }
            ActionButton(R.string.share, R.drawable.ic_s_share) { context.share(place) }
        }
    }
}

/** The lists a place can be put on, and the way off them. */
@Composable
fun SaveMenu(open: Boolean, kept: Place?, close: () -> Unit, onSave: (SavedList?) -> Unit) {
    FloatingMenu(open, close) {
        SavedList.entries.forEach { list ->
            DropdownMenuItem(
                { Text(stringResource(list.label)) }, { close(); onSave(list) },
                leadingIcon = { Icon(painterResource(list.icon), null) },
                trailingIcon = if (kept?.list == list) {
                    { Icon(painterResource(R.drawable.ic_check), null) }
                } else null,
            )
        }
        if (kept != null) {
            DropdownMenuItem(
                { Text(stringResource(R.string.unsave)) }, { close(); onSave(null) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_close), null) },
            )
        }
    }
}

@Composable
private fun ActionButton(label: Int, icon: Int, onClick: () -> Unit) {
    FilledTonalButton(onClick, shapes = ButtonDefaults.shapes()) {
        Icon(painterResource(icon), null, Modifier.padding(end = 8.dp).size(18.dp))
        Text(stringResource(label))
    }
}
