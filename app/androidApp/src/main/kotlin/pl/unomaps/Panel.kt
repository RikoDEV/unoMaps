package pl.unomaps

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.Tab
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.ui.Alignment
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration

fun Context.open(action: String, uri: Uri? = null) {
    try {
        startActivity(Intent(action, uri))
    } catch (_: ActivityNotFoundException) {
        // No dialler or browser on this device.
    }
}

@Composable
fun PlaceList(
    places: List<Place>, from: Point?, onClick: (Place) -> Unit,
    /** In place of the distance as the crow flies, where something else says more. */
    far: ((Place) -> String)? = null,
    look: (Place) -> PlaceLook = { lookOf(it.kind) },
    footer: (@Composable () -> Unit)? = null,
) {
    LazyColumn {
        items(places) { place ->
            val distance = far?.invoke(place) ?: from?.let { formatDistance(distanceMetres(it, place.point)) }
            ListItem(
                headlineContent = { Text(place.name) },
                leadingContent = { PlaceBadge(look(place)) },
                supportingContent = place.detail.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
                trailingContent = distance?.let { { Text(it) } },
                modifier = Modifier.clickable { onClick(place) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
        }
        footer?.let { item { it() } }
    }
}

/** A web address out of the map's data, which anyone may write: only ever http and https. */
fun webAddress(written: String?): Uri? = written?.let(Uri::parse)?.takeIf { it.scheme == "https" || it.scheme == "http" }

fun Context.dial(phone: String) = open(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null))

fun Context.browse(uri: Uri) = open(Intent.ACTION_VIEW, uri)

/** Its name, address and a link anyone can open, to whatever app the user picks. */
fun Context.share(place: Place) {
    val link = "https://www.openstreetmap.org/?mlat=${place.point.lat}&mlon=${place.point.lon}" +
        "#map=17/${place.point.lat}/${place.point.lon}"
    val words = listOf(place.name, place.detail, link).filter(String::isNotEmpty).joinToString("\n")
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, words), null))
}

/** Everything about one place: what can be done with it, then what the map says of it, line by line. */
@Composable
fun PlaceDetails(
    place: Place, from: Point?, kept: Place?, onSave: (SavedList?) -> Unit, onRoute: () -> Unit,
    action: Int = R.string.directions,
    today: DayOfWeek = LocalDate.now().dayOfWeek,
    onClose: () -> Unit = {},
    onStart: (() -> Unit)? = null,
    /** Seconds to drive there, once known. */
    drive: Double? = null,
    score: Score? = null,
    /** What it looks like, under its name. */
    photo: @Composable () -> Unit = {},
    /** What more is known of this kind of place, such as a charging station's connectors, above what the map says. */
    facts: @Composable () -> Unit = {},
    /** What an encyclopaedia says of it, under what the map does. */
    about: @Composable () -> Unit = {},
    /** What people have written, on a tab of its own; null where a place takes no reviews. */
    reviews: (@Composable () -> Unit)? = null,
    /** Told when that tab is opened, as it needs more room than the sheet has at rest. */
    onReviews: () -> Unit = {},
) {
    val context = LocalContext.current
    var tab by rememberSaveable(place.point.lat, place.point.lon) { mutableIntStateOf(0) }
    val show = { which: Int -> tab = which; if (which == 1) onReviews() }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
        Column(Modifier.padding(start = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(place.name, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmallEmphasized)
                var choosing by remember { mutableStateOf(false) }
                Box {
                    FilledTonalIconButton({ choosing = true }, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            painterResource(kept?.list?.icon ?: R.drawable.ic_saved),
                            stringResource(if (kept == null) R.string.save else R.string.saved),
                        )
                    }
                    SaveMenu(choosing, kept, { choosing = false }, onSave)
                }
                FilledTonalIconButton({ context.share(place) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(painterResource(R.drawable.ic_s_share), stringResource(R.string.share))
                }
                FilledTonalIconButton(onClose, shapes = IconButtonDefaults.shapes()) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val words = listOfNotNull(placeLabel(place), from?.let { formatDistance(distanceMetres(it, place.point)) })
                    .joinToString(" · ")
                Text(words, color = MaterialTheme.colorScheme.onSurfaceVariant)
                drive?.let {
                    if (words.isNotEmpty()) Text(" · ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(
                        painterResource(R.drawable.ic_s_car), null, Modifier.padding(end = 4.dp).size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(formatDuration(it), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            score?.let { ScoreLine(it, Modifier.clickable { show(1) }.padding(vertical = 2.dp)) }
            openState(place.hours)?.let { (words, colour) -> Text(words, color = colour) }
        }
        PlaceActions(place, kept, action, onRoute, onSave, onStart, keeping = false)
        photo()

        if (reviews != null) {
            SecondaryTabRow(tab, Modifier.padding(top = 8.dp), containerColor = Color.Transparent) {
                listOf(R.string.overview, R.string.reviews).forEachIndexed { i, label ->
                    Tab(tab == i, { show(i) }, text = { Text(stringResource(label)) })
                }
            }
        }
        if (reviews != null && tab == 1) {
            reviews()
        } else {
            facts()
            if (place.detail.isNotEmpty()) InfoLine(R.drawable.ic_s_map, place.detail)
            place.hours?.let { hours ->
                val table = remember(hours) { week(hours) }
                // Written in a way the app does not read: shown as it is.
                if (table == null) InfoLine(R.drawable.ic_s_clock, hours) else HoursLine(hours, table, today)
            }
            place.phone?.let { InfoLine(R.drawable.ic_s_phone, it) { context.dial(it) } }
            webAddress(place.website)?.let { InfoLine(R.drawable.ic_s_globe, it.host ?: it.toString()) { context.browse(it) } }
            val services = listOfNotNull(
                R.string.filter_takeaway.takeIf { place.extras["takeaway"] in setOf("yes", "only") },
                R.string.filter_delivery.takeIf { place.extras["delivery"] in setOf("yes", "only") },
                R.string.filter_outdoor.takeIf { place.extras["outdoor_seating"]?.let { it != "no" } == true },
                R.string.filter_wheelchair.takeIf { place.extras["wheelchair"] == "yes" },
                R.string.service_wifi.takeIf { place.extras["internet_access"] in setOf("yes", "wlan") },
            ).map { stringResource(it) }
            if (services.isNotEmpty()) InfoLine(R.drawable.ic_info, services.joinToString(" · "))
            val spot = "%.5f, %.5f".format(Locale.ROOT, place.point.lat, place.point.lon)
            InfoLine(R.drawable.ic_my_location, spot) {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(place.name, spot))
            }
            about()
        }
    }
}

@Composable
private fun InfoLine(icon: Int, text: String, onClick: (() -> Unit)? = null) {
    ListItem(
        headlineContent = { Text(text, style = MaterialTheme.typography.bodyLarge) },
        leadingContent = { Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.primary) },
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}
