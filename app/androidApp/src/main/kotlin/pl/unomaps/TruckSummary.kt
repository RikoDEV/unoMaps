package pl.unomaps

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uniffi.ferrostar.Route
import uniffi.unomaps_core.TruckCheck
import java.time.Instant

/** What a truck driver must see before setting off: the tightest limits, what is not known, and any ban. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TruckSummary(truck: Truck, route: Route, check: TruckCheck?) {
    val ban = banFor(truck, Instant.now(), route.steps.sumOf { it.duration })
    val warn = ban != null || check?.hits?.any { it.blocks } == true
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ban?.let {
                val context = LocalContext.current
                val flags = DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
                Text(
                    stringResource(
                        R.string.truck_ban,
                        DateUtils.formatDateTime(context, it.from.toEpochMilli(), flags),
                        DateUtils.formatDateTime(context, it.until.toEpochMilli(), flags),
                    ),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
            }
            if (check == null) {
                Text(stringResource(R.string.truck_limits_unknown), style = MaterialTheme.typography.bodyMedium)
            } else {
                val lowest = listOfNotNull(
                    check.lowestHeight?.let { stringResource(R.string.truck_lowest_height, figure(it)) },
                    check.lowestWeight?.let { stringResource(R.string.truck_lowest_weight, figure(it)) },
                )
                Text(
                    lowest.joinToString(" · ").ifEmpty { stringResource(R.string.truck_no_limits) },
                    style = MaterialTheme.typography.titleSmall,
                )
                val blocking = check.hits.count { it.blocks && !it.conditional }
                val maybe = check.hits.count { it.blocks && it.conditional }
                val unknown = check.unknownHeights.toInt()
                if (blocking > 0) {
                    Text(
                        pluralStringResource(R.plurals.truck_blocking, blocking, blocking),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (maybe > 0) {
                    Text(pluralStringResource(R.plurals.truck_maybe, maybe, maybe), style = MaterialTheme.typography.bodySmall)
                }
                if (unknown > 0) {
                    Text(pluralStringResource(R.plurals.truck_unknown, unknown, unknown), style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(stringResource(R.string.truck_signs_short), style = MaterialTheme.typography.labelSmall)
        }
    }
}
