package pl.unomaps

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.format.TextStyle

private const val ALL_DAY = "00:00–24:00"

/**
 * A place's hours as a line of its page: today's, and on a tap the week with days alike said together. A week that is
 * all the same is one line with nothing to open.
 */
@Composable
fun HoursLine(hours: String, week: List<Pair<DayOfWeek, String>>, today: DayOfWeek, unfolded: Boolean = false) {
    val days = grouped(week)
    val alike = days.size == 1
    var open by rememberSaveable(hours) { mutableStateOf(unfolded) }
    val locale = LocalConfiguration.current.locales[0]
    fun name(day: DayOfWeek, style: TextStyle) = day.getDisplayName(style, locale).replaceFirstChar(Char::uppercase)
    val closed = stringResource(R.string.closed_day)
    val allDay = stringResource(R.string.open_24h)
    fun said(times: String) = when (times) {
        "" -> closed
        ALL_DAY -> allDay
        // Two stretches in a day stand one above the other.
        else -> times.replace(", ", "\n")
    }
    ListItem(
        headlineContent = {
            Column(Modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    alike -> Text(
                        "${stringResource(R.string.every_day)}: ${said(days.first().open)}",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    !open -> Text(
                        "${name(today, TextStyle.FULL)}: ${said(days.first { today in it }.open)}",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    else -> days.forEach { each ->
                        val current = today in each
                        val ink = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        val weight = if (current) FontWeight.Bold else FontWeight.Normal
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                if (each.from == each.to) name(each.from, TextStyle.FULL)
                                else "${name(each.from, TextStyle.SHORT)}–${name(each.to, TextStyle.SHORT)}",
                                Modifier.weight(1f), color = ink, fontWeight = weight,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(said(each.open), color = ink, fontWeight = weight, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        leadingContent = { Icon(painterResource(R.drawable.ic_s_clock), null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = if (alike) null else {
            { Icon(painterResource(R.drawable.ic_expand), null, Modifier.rotate(if (open) 180f else 0f)) }
        },
        modifier = if (alike) Modifier else Modifier.clickable { open = !open },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}
