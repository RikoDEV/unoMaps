package pl.unomaps

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private fun kilowatts(kw: Double) = "${NumberFormat.getNumberInstance().format(kw)} kW"

/** A short word on a pill: a power, a plug, a warning. */
@Composable
private fun Pill(text: String, colour: Color, ink: Color) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colour, contentColor = ink) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLargeEmphasized)
    }
}

/** A station in a line of a list of places: how fast, which plugs, how many, and whether it is out of service. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChargingPills(charging: Charging) {
    val colours = MaterialTheme.colorScheme
    FlowRow(
        Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (charging.down) Pill(stringResource(R.string.charging_down_short), colours.errorContainer, colours.onErrorContainer)
        charging.connectors.mapNotNull { it.kw }.maxOrNull()?.let {
            Pill(kilowatts(it), colours.primaryContainer, colours.onPrimaryContainer)
        }
        charging.connectors.map { shortPlug(it.name) }.distinct().take(3).forEach {
            Pill(it, colours.surfaceContainerHighest, colours.onSurface)
        }
        charging.points?.let {
            Pill(pluralStringResource(R.plurals.charging_points, it, it), colours.surfaceContainerHighest, colours.onSurface)
        }
    }
}

/** A charging station's plugs and terms as a group of rows, and whose the figures are. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChargingCard(charging: Charging) {
    val context = LocalContext.current
    val colours = MaterialTheme.colorScheme
    val down = stringResource(R.string.charging_down)
    val fastest = charging.connectors.mapNotNull { it.kw }.maxOrNull()
    val headline = if (fastest == null) stringResource(R.string.category_charging)
    else stringResource(R.string.charging_up_to, kilowatts(fastest))
    val points = charging.points?.let { pluralStringResource(R.plurals.charging_points, it, it) }
    val cost = stringResource(R.string.charging_cost)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Group {
            row { shapes ->
                SegmentedListItem(
                    shapes = shapes, colors = rowColours(),
                    leadingContent = {
                        ShapeIcon(MaterialShapes.Cookie9Sided, if (charging.down) colours.error else PlaceLook.Charging.colour, R.drawable.ic_charging)
                    },
                    supportingContent = {
                        val words = listOfNotNull(points, charging.operator).joinToString(" · ")
                        if (words.isNotEmpty()) Text(words)
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (charging.down) down else headline, style = MaterialTheme.typography.titleMediumEmphasized,
                        color = if (charging.down) colours.error else colours.onSurface,
                    )
                }
            }
            charging.connectors.forEach { plug ->
                row { shapes ->
                    SegmentedListItem(
                        shapes = shapes, colors = rowColours(),
                        trailingContent = plug.kw?.let {
                            { Pill(kilowatts(it), colours.primaryContainer, colours.onPrimaryContainer) }
                        },
                        supportingContent = { Text(pluralStringResource(R.plurals.charging_plugs, plug.count, plug.count)) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) { Text(plug.name) }
                }
            }
            charging.cost?.let { price -> row { InfoRow(it, price, cost, R.drawable.ic_info) } }
        }
        // Whose figures these are and on what terms, which their licences ask to be seen.
        Column(
            Modifier.fillMaxWidth().clickable { context.browse(Uri.parse(charging.page)) }
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            val checked = charging.checked?.let { day ->
                runCatching { LocalDate.parse(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) }.getOrNull()
            }?.let { stringResource(R.string.charging_checked, it) }
            Text(
                listOfNotNull(stringResource(R.string.charging_source, charging.source), checked).joinToString(" · "),
                style = MaterialTheme.typography.labelLarge, color = colours.primary,
            )
            charging.licence?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colours.onSurfaceVariant) }
        }
    }
}
