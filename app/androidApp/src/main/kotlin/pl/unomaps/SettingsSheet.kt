package pl.unomaps

import android.os.PowerManager
import android.content.pm.PackageManager
import android.Manifest
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import uniffi.unomaps_core.Category
import uniffi.unomaps_core.Reach

@Composable
fun GeneralPage(navigator: Navigator) {
    val context = LocalContext.current
    val settings = navigator.settings
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var car by remember { mutableStateOf(prefs.getBoolean("carPrompt", false)) }
    fun setCar(value: Boolean) {
        car = value
        prefs.edit().putBoolean("carPrompt", value).apply()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.BLUETOOTH_CONNECT] == true) setCar(true)
    }
    Group(R.string.settings_driving) {
        row {
            SwitchRow(it, R.string.auto_drive, navigator.autoDrive, R.drawable.ic_navigation, R.string.auto_drive_note) { on ->
                navigator.change(autoDrive = on)
            }
        }
        row {
            // Offering to open when the car connects needs a permission from Android 12.
            SwitchRow(it, R.string.car_prompt, car, R.drawable.ic_s_car) { wanted ->
                if (wanted && Build.VERSION.SDK_INT >= 31) {
                    val asked = buildList {
                        add(Manifest.permission.BLUETOOTH_CONNECT)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    permission.launch(asked.toTypedArray())
                } else {
                    setCar(wanted)
                }
            }
        }
        row {
            // On only when it can really show: the user flips a switch in the system settings for that.
            val missing = rememberMissing(Leave.Overlay)
            val note = if (settings.bubble && missing) R.string.leave_missing else R.string.bubble_note
            SwitchRow(it, R.string.bubble, settings.bubble && !missing, R.drawable.ic_s_bubble, note) { on ->
                navigator.change(settings.copy(bubble = on))
                if (on && missing) Leave.Overlay.openSwitch(context)
            }
        }
        row {
            // Android's own switch: there is nothing to turn on or off here.
            val missing = rememberMissing(Leave.SmallWindow)
            ActionRow(
                it, stringResource(R.string.pip_title), { Leave.SmallWindow.openSwitch(context) },
                stringResource(if (missing) R.string.leave_missing else R.string.pip_note),
                leading = { RowIcon(R.drawable.ic_s_map) },
            )
        }
        row {
            SwitchRow(it, R.string.screen_on, navigator.keepScreenOn, R.drawable.ic_s_sun, onChange = navigator::keepScreenOn)
        }
        row {
            SwitchRow(
                it, R.string.stop_parked, navigator.stopWhenParked, R.drawable.ic_s_clock, R.string.stop_parked_note,
                navigator::stopWhenParked,
            )
        }
        row {
            // The list in the system settings; asking for the exemption outright is something Play frowns on.
            val free = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
            ActionRow(
                it, stringResource(R.string.battery_title),
                { context.open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
                stringResource(if (free) R.string.battery_free else R.string.battery_guide),
                leading = { RowIcon(R.drawable.ic_s_warning) },
            )
        }
    }
}

@Composable
fun MapPage(navigator: Navigator, model: MapViewModel) {
    val context = LocalContext.current
    Group(R.string.theme_title) {
        row { ThemeRow(it, model.theme, model::choose) }
        row { AccentRow(it, Appearance.accent) { accent -> Appearance.choose(context, accent = accent) } }
        row {
            SwitchRow(it, R.string.glass, Appearance.glass, R.drawable.ic_s_layers, R.string.glass_note) { on ->
                Appearance.choose(context, glass = on)
            }
        }
    }
    Group(R.string.map_style) {
        MapLook.entries.forEach { look ->
            val glyph = when (look) {
                MapLook.Standard -> R.drawable.ic_s_map
                MapLook.Detailed -> R.drawable.ic_s_layers
                MapLook.Minimal -> R.drawable.ic_s_road
                MapLook.Addresses -> R.drawable.ic_s_number
            }
            row { ChoiceRow(it, look.label, navigator.look == look, glyph, look.note) { navigator.choose(look) } }
        }
    }
    Group(R.string.map_view) {
        row { SwitchRow(it, R.string.buildings_3d, navigator.buildings, R.drawable.ic_s_building, onChange = navigator::showBuildings) }
        if (navigator.look.numbered) row {
            ButtonsRow(
                it, stringResource(R.string.house_numbers), NumberSize.entries, Appearance.numbers,
                { size -> stringResource(size.label) },
                leading = { RowIcon(R.drawable.ic_s_number) },
            ) { size -> Appearance.choose(context, size) }
        }
    }
    Group(R.string.marker_title) {
        row { MarkerRow(it, Marker.style) { style -> Marker.choose(context, style = style) } }
        if (Marker.style.painted) {
            row {
                ButtonsRow(
                    it, stringResource(R.string.marker_colour), MarkerColour.entries, Marker.colour,
                    { colour -> stringResource(colour.label) },
                    leading = { RowIcon(R.drawable.ic_s_car) },
                ) { colour -> Marker.choose(context, colour = colour) }
            }
        }
    }
    Group(R.string.traffic_title) {
        row { SwitchRow(it, R.string.traffic_show, navigator.showTraffic, R.drawable.ic_s_traffic, onChange = navigator::showTraffic) }
        row { SwitchRow(it, R.string.traffic_share, navigator.sharing, R.drawable.ic_s_share, R.string.traffic_share_note, navigator::share) }
    }
}

@Composable
fun SpeedPage(navigator: Navigator) {
    val settings = navigator.settings
    val change: (SpeedSettings) -> Unit = { navigator.change(it) }
    val unit = if (settings.percent) "%" else " km/h"
    Group {
        row { SwitchRow(it, R.string.warnings_on, settings.enabled, R.drawable.ic_speed) { on -> change(settings.copy(enabled = on)) } }
    }
    Group(R.string.settings_tolerance) {
        val main = if (settings.separate) R.string.tolerance_town else R.string.tolerance_label
        row {
            SliderRow(it, stringResource(main, "+${settings.tolerance}$unit"), settings.tolerance, 0..30, if (settings.separate) R.drawable.ic_s_town else R.drawable.ic_speed) { v ->
                change(settings.copy(tolerance = v))
            }
        }
        if (settings.separate) {
            row {
                SliderRow(
                    it, stringResource(R.string.tolerance_outside, "+${settings.toleranceOutside}$unit"),
                    settings.toleranceOutside, 0..30, R.drawable.ic_s_tree,
                ) { v -> change(settings.copy(toleranceOutside = v)) }
            }
            row {
                SliderRow(
                    it, stringResource(R.string.tolerance_fast, "+${settings.toleranceFast}$unit"),
                    settings.toleranceFast, 0..30, R.drawable.ic_s_motorway,
                ) { v -> change(settings.copy(toleranceFast = v)) }
            }
        }
        row { SwitchRow(it, R.string.tolerance_percent, settings.percent, R.drawable.ic_s_percent) { on -> change(settings.copy(percent = on)) } }
        row { SwitchRow(it, R.string.tolerance_separate, settings.separate, R.drawable.ic_s_split) { on -> change(settings.copy(separate = on)) } }
        row {
            SliderRow(
                it, stringResource(R.string.tolerance_cameras, "+${settings.cameraTolerance} km/h"),
                settings.cameraTolerance, 0..30, R.drawable.ic_g_speed_camera,
            ) { v -> change(settings.copy(cameraTolerance = v)) }
        }
    }
    Group(R.string.settings_when) {
        row {
            ButtonsRow(
                it, stringResource(R.string.repeat_label), listOf(0, 15, 30, 60), settings.repeatSeconds,
                { s -> if (s == 0) stringResource(R.string.repeat_once) else stringResource(R.string.repeat_every, s) },
                leading = { RowIcon(R.drawable.ic_s_repeat) },
            ) { s -> change(settings.copy(repeatSeconds = s)) }
        }
        row { SwitchRow(it, R.string.severe, settings.severe, R.drawable.ic_s_warning) { on -> change(settings.copy(severe = on)) } }
        row {
            SwitchRow(it, R.string.announce, settings.announceLimits, R.drawable.ic_s_sign) { on -> change(settings.copy(announceLimits = on)) }
        }
    }
    Group(R.string.vehicle_label) {
        Vehicle.entries.forEach { vehicle ->
            val (name, glyph) = when (vehicle) {
                Vehicle.Car -> R.string.vehicle_car to R.drawable.ic_s_car
                Vehicle.Motorcycle -> R.string.vehicle_motorcycle to R.drawable.ic_s_motorcycle
                Vehicle.Trailer -> R.string.vehicle_trailer to R.drawable.ic_s_trailer
                Vehicle.Truck -> R.string.vehicle_truck to R.drawable.ic_s_truck
            }
            row { ChoiceRow(it, name, settings.vehicle == vehicle, glyph) { change(settings.copy(vehicle = vehicle)) } }
        }
    }
    Note(R.string.vehicle_note)
}

@Composable
fun SoundPage(navigator: Navigator) {
    val settings = navigator.settings
    val warnings = navigator.warnings
    Group {
        row {
            ButtonsRow(
                it, stringResource(R.string.sound_heard), SoundMode.entries, navigator.sound,
                { mode -> stringResource(mode.label) },
                leading = { RowIcon(R.drawable.ic_volume) },
            ) { mode -> navigator.choose(mode) }
        }
        row {
            ButtonsRow(
                it, stringResource(R.string.speeding_sound), WarningStyle.entries, settings.style,
                { style ->
                    stringResource(
                        when (style) {
                            WarningStyle.Visual -> R.string.style_visual
                            WarningStyle.Chime -> R.string.style_chime
                            WarningStyle.Voice -> R.string.style_voice
                        },
                    )
                },
                leading = { RowIcon(R.drawable.ic_s_bell) },
            ) { style -> navigator.change(settings.copy(style = style)) }
        }
        row {
            SwitchRow(it, R.string.chime_only, warnings.chimeOnly, R.drawable.ic_s_chime) { on -> navigator.change(warnings.copy(chimeOnly = on)) }
        }
        row {
            SwitchRow(it, R.string.close_beep, warnings.closeBeep, R.drawable.ic_s_repeat, R.string.close_beep_note) { on ->
                navigator.change(warnings.copy(closeBeep = on))
            }
        }
        row {
            SwitchRow(it, R.string.say_weight, warnings.sayWeight, R.drawable.ic_g_weight) { on -> navigator.change(warnings.copy(sayWeight = on)) }
        }
        row {
            SwitchRow(it, R.string.quiet_music, warnings.quietMusic, R.drawable.ic_s_music, R.string.quiet_music_note) { on ->
                navigator.change(warnings.copy(quietMusic = on))
            }
        }
        if (warnings.quietMusic) row {
            val cut = warnings.musicCut
            SliderRow(
                it, if (cut >= 100) stringResource(R.string.music_paused) else stringResource(R.string.music_cut, cut),
                cut, 0..100, R.drawable.ic_s_music,
            ) { v -> navigator.change(warnings.copy(musicCut = v)) }
        }
        row { SwitchRow(it, R.string.vibrate, settings.vibrate, R.drawable.ic_s_vibrate) { on -> navigator.change(settings.copy(vibrate = on)) } }
    }
    Group(R.string.output_label) {
        Output.entries.forEach { output ->
            val (name, glyph) = when (output) {
                Output.Media -> R.string.output_media to R.drawable.ic_s_chime
                Output.Speaker -> R.string.output_speaker to R.drawable.ic_s_speaker
                Output.Call -> R.string.output_call to R.drawable.ic_s_phone
            }
            row { ChoiceRow(it, name, warnings.output == output, glyph) { navigator.change(warnings.copy(output = output)) } }
        }
    }
    Group(R.string.settings_volume) {
        row {
            SliderRow(it, stringResource(R.string.volume_label, warnings.volume), warnings.volume, 10..100, R.drawable.ic_volume) { v ->
                navigator.change(warnings.copy(volume = v))
            }
        }
        row { shapes ->
            ActionRow(shapes, stringResource(R.string.test_sound), { navigator.testSound() }, leading = {
                RowIcon(R.drawable.ic_volume_alerts)
            })
        }
    }
}

/** What to be warned of, and how early. */
@Composable
fun AlertsPage(navigator: Navigator) {
    val warnings = navigator.warnings
    Group(R.string.warn_about) {
        // Lorry limits are never switched off.
        (Category.entries - Category.TRUCK).forEach { category ->
            val (name, glyph) = when (category) {
                Category.POLICE -> R.string.category_police to R.drawable.ic_g_police
                Category.CAMERA -> R.string.category_cameras to R.drawable.ic_g_speed_camera
                Category.CRASH -> R.string.category_crashes to R.drawable.ic_g_crash
                Category.HAZARD -> R.string.category_hazards to R.drawable.ic_g_hazard
                Category.WORKS -> R.string.category_works to R.drawable.ic_g_road_closed
                Category.JAM -> R.string.category_jams to R.drawable.ic_g_jam
                Category.DRONE -> R.string.category_drones to R.drawable.ic_g_drone
                Category.TRUCK -> R.string.vehicle_truck to R.drawable.ic_g_low_bridge
            }
            row { shapes ->
                // Nothing for off: no warning at all, as opposed to one that makes no sound.
                val chosen = if (category in warnings.off) null else warnings.sounds[category] ?: Sound.Voice
                ButtonsRow(
                    shapes, stringResource(name), listOf(null) + Sound.entries, chosen,
                    { sound ->
                        stringResource(
                            when (sound) {
                                null -> R.string.sound_off
                                Sound.Voice -> R.string.style_voice
                                Sound.Chime -> R.string.style_chime
                                Sound.Silent -> R.string.sound_silent
                            },
                        )
                    },
                    leading = { Badge(category, glyph, 40.dp) },
                ) { sound ->
                    navigator.change(
                        if (sound == null) warnings.copy(off = warnings.off + category)
                        else warnings.copy(off = warnings.off - category, sounds = warnings.sounds + (category to sound)),
                    )
                }
            }
        }
    }
    // A car's own computer has no business scanning for radios.
    val context = LocalContext.current
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
            if (answers.values.all { it }) navigator.change(navigator.warnings.copy(droneScan = true))
        }
        Group(R.string.category_drones) {
            row {
                SwitchRow(it, R.string.drone_scan, warnings.droneScan, R.drawable.ic_g_drone, R.string.drone_scan_note) { on ->
                    if (!on) navigator.change(warnings.copy(droneScan = false)) else ask.launch(DronePermissions)
                }
            }
        }
    }
    Group(R.string.settings_how) {
        row {
            ButtonsRow(
                it, stringResource(R.string.reach_label), Reach.entries, warnings.reach,
                { reach ->
                    stringResource(
                        when (reach) {
                            Reach.SHORT -> R.string.reach_short
                            Reach.NORMAL -> R.string.reach_normal
                            Reach.LONG -> R.string.reach_long
                        },
                    )
                },
                leading = { RowIcon(R.drawable.ic_s_ruler) },
            ) { reach -> navigator.change(warnings.copy(reach = reach)) }
        }
        row {
            SwitchRow(it, R.string.cameras_both, warnings.camerasBoth, R.drawable.ic_g_speed_camera, R.string.cameras_both_note) { on ->
                navigator.change(warnings.copy(camerasBoth = on))
            }
        }
        row { SwitchRow(it, R.string.show_next, warnings.showNext, R.drawable.ic_s_next) { on -> navigator.change(warnings.copy(showNext = on)) } }
        row { SwitchRow(it, R.string.swipe_confirm, warnings.swipe, R.drawable.ic_swipe) { on -> navigator.change(warnings.copy(swipe = on)) } }
        row {
            SwitchRow(it, R.string.tell_passed, warnings.tellPassed, R.drawable.ic_s_share, R.string.tell_passed_note) { on ->
                navigator.change(warnings.copy(tellPassed = on))
            }
        }
    }
}

/** Other nodes and issuers than the built-in ones. */
@Composable
fun ServersPage(community: Community, onFind: () -> Unit) {
    var nodes by remember(serversTaken) { mutableStateOf(community.ownNodes) }
    var issuers by remember(serversTaken) { mutableStateOf(community.ownIssuers) }
    Group {
        row {
            Field(it, R.string.servers_nodes, nodes, R.drawable.ic_server) { text -> nodes = text; community.ownNodes = text }
        }
        row {
            Field(it, R.string.servers_issuers, issuers, R.drawable.ic_s_key) { text -> issuers = text; community.ownIssuers = text }
        }
    }
    Note(R.string.servers_note)
    ServerTools(community, onFind)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Field(shapes: ListItemShapes, label: Int, value: String, icon: Int, onChange: (String) -> Unit) {
    SegmentedListItem(shapes = shapes, colors = rowColours(), modifier = Modifier.sought(stringResource(label), shapes.shape)) {
        OutlinedTextField(
            value, onChange, Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            leadingIcon = { RowIcon(icon) },
            label = { Text(stringResource(label)) },
        )
    }
}

@Composable
private fun Note(text: Int) {
    Text(
        stringResource(text),
        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
