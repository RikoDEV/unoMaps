package pl.unomaps

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale

/** A size or weight as a driver writes it. */
fun figure(value: Double): String =
    if (value % 1.0 == 0.0) "${value.toInt()}"
    else String.format(Locale.getDefault(), "%.2f", value).trimEnd('0')

/** A figure typed exactly; what does not read as one within reason is left as it was. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NumberRow(
    shapes: ListItemShapes, label: Int, value: Double, range: ClosedFloatingPointRange<Double>, icon: Int,
    key: Int, onChange: (Double) -> Unit,
) {
    var text by remember(key) { mutableStateOf(figure(value)) }
    val read = text.replace(',', '.').toDoubleOrNull()
    SegmentedListItem(shapes = shapes, colors = rowColours(), modifier = Modifier.sought(stringResource(label), shapes.shape)) {
        OutlinedTextField(
            text,
            {
                text = it
                it.replace(',', '.').toDoubleOrNull()?.takeIf { v -> v in range }?.let(onChange)
            },
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            leadingIcon = { RowIcon(icon) },
            label = { Text(stringResource(label)) },
            isError = read == null || read !in range,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
    }
}

/** The driver's trucks: which is being driven, and its real figures. */
@Composable
fun TruckPage(navigator: Navigator) {
    val trucks = navigator.trucks
    Group {
        row {
            SwitchRow(it, R.string.truck_mode, trucks.driving, R.drawable.ic_s_truck, R.string.truck_mode_note) { on ->
                navigator.change(navigator.settings.copy(vehicle = if (on) Vehicle.Truck else Vehicle.Car))
            }
        }
    }
    Group(R.string.truck_vehicles) {
        trucks.all.forEachIndexed { i, truck ->
            row { shapes ->
                val summary = stringResource(
                    R.string.truck_summary, figure(truck.height), figure(truck.weight), figure(truck.length),
                )
                val state = if (truck.confirmed) "" else " · " + stringResource(R.string.truck_unconfirmed)
                ChoiceRow(shapes, stringResource(R.string.truck_number, i + 1), summary + state, i == trucks.selected, R.drawable.ic_s_truck) {
                    trucks.choose(i)
                    navigator.vehicleChanged()
                }
            }
        }
        if (trucks.all.size < 5) {
            TruckPreset.entries.forEach { preset ->
                row {
                    ActionRow(it, stringResource(preset.label), { trucks.add(preset) }, leading = { RowIcon(R.drawable.ic_s_add) })
                }
            }
        }
    }
    val truck = trucks.all.getOrNull(trucks.selected) ?: return
    // The fields start again when another vehicle is shown.
    val at = trucks.selected * 16 + trucks.all.size
    val change = { new: Truck -> trucks.change(new); navigator.vehicleChanged() }
    Group(R.string.truck_size) {
        row { NumberRow(it, R.string.truck_height, truck.height, 1.5..5.0, R.drawable.ic_s_ruler, at) { v -> change(truck.copy(height = v)) } }
        row { NumberRow(it, R.string.truck_width, truck.width, 1.5..3.5, R.drawable.ic_s_ruler, at) { v -> change(truck.copy(width = v)) } }
        row { NumberRow(it, R.string.truck_length, truck.length, 3.0..25.5, R.drawable.ic_s_ruler, at) { v -> change(truck.copy(length = v)) } }
        row { NumberRow(it, R.string.truck_weight, truck.weight, 1.0..60.0, R.drawable.ic_s_trailer, at) { v -> change(truck.copy(weight = v)) } }
        row { NumberRow(it, R.string.truck_axle_load, truck.axleLoad, 0.5..13.0, R.drawable.ic_s_trailer, at) { v -> change(truck.copy(axleLoad = v)) } }
        row { NumberRow(it, R.string.truck_axles, truck.axles.toDouble(), 2.0..9.0, R.drawable.ic_s_number, at) { v -> change(truck.copy(axles = v.toInt())) } }
        row { NumberRow(it, R.string.truck_top_speed, truck.topSpeed.toDouble(), 30.0..120.0, R.drawable.ic_speed, at) { v -> change(truck.copy(topSpeed = v.toInt())) } }
        row { SwitchRow(it, R.string.truck_hazmat, truck.hazmat, R.drawable.ic_s_warning) { on -> change(truck.copy(hazmat = on)) } }
    }
    Group {
        row {
            SwitchRow(it, R.string.truck_confirmed, truck.confirmed, R.drawable.ic_check, R.string.truck_confirmed_note) { on ->
                change(truck.copy(confirmed = on))
            }
        }
        row {
            ActionRow(
                it, stringResource(R.string.truck_delete),
                { trucks.remove(trucks.selected); navigator.vehicleChanged() },
                leading = { RowIcon(R.drawable.ic_close) },
            )
        }
    }
    Text(
        stringResource(R.string.truck_signs),
        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
