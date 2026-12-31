package pl.unomaps

import androidx.compose.ui.platform.LocalResources
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/* Finding a setting by its name. A new row on a page of settings belongs in [settingsIndex]; a test looks for ones left out. */

/** A setting that can be found: where it is, what it is called, and what else it answers to. */
internal class Setting(
    val page: Page, val title: Int, val also: List<Int> = emptyList(),
    /** What to show on the page, where that is not the row called `title`. 0 for the page itself. */
    val at: Int = title,
    /** `at` is the name of a group, not of a row. */
    val group: Boolean = false,
)

/**
 * @param trucks whether there is a truck, whose figures have rows of their own.
 * @param numbered whether the map drawn has the numbers of buildings; else it is its style that is to be changed.
 */
internal fun settingsIndex(trucks: Boolean, droneScan: Boolean, numbered: Boolean): List<Setting> = buildList {
    fun on(page: Page, vararg also: Int) = add(Setting(page, page.title, listOf(page.summary) + also.toList(), at = 0))
    fun row(page: Page, title: Int, vararg also: Int) = add(Setting(page, title, also.toList()))
    fun group(page: Page, title: Int, also: List<Int>) = add(Setting(page, title, also, group = true))

    on(Page.General)
    row(Page.General, R.string.auto_drive, R.string.auto_drive_note)
    row(Page.General, R.string.car_prompt)
    row(Page.General, R.string.bubble, R.string.bubble_note)
    row(Page.General, R.string.pip_title, R.string.pip_note)
    row(Page.General, R.string.screen_on)
    row(Page.General, R.string.stop_parked, R.string.stop_parked_note)
    row(Page.General, R.string.battery_title, R.string.battery_guide)

    on(Page.Speed)
    row(Page.Speed, R.string.warnings_on)
    row(Page.Speed, R.string.tolerance_percent)
    // The three sliders are there only once this is on, and the plain one only until then.
    row(Page.Speed, R.string.tolerance_separate, R.string.tolerance_town, R.string.tolerance_outside, R.string.tolerance_fast)
    group(Page.Speed, R.string.settings_tolerance, listOf(R.string.tolerance_label))
    row(Page.Speed, R.string.tolerance_cameras)
    row(Page.Speed, R.string.repeat_label)
    row(Page.Speed, R.string.severe)
    row(Page.Speed, R.string.announce)
    group(
        Page.Speed, R.string.vehicle_label,
        listOf(R.string.vehicle_car, R.string.vehicle_motorcycle, R.string.vehicle_trailer, R.string.vehicle_truck),
    )

    on(Page.Truck)
    row(Page.Truck, R.string.truck_mode, R.string.truck_mode_note)
    group(Page.Truck, R.string.truck_vehicles, TruckPreset.entries.map { it.label })
    listOf(
        R.string.truck_height, R.string.truck_width, R.string.truck_length, R.string.truck_weight, R.string.truck_axle_load,
        R.string.truck_axles, R.string.truck_top_speed, R.string.truck_hazmat,
    ).forEach { add(if (trucks) Setting(Page.Truck, it) else Setting(Page.Truck, it, at = R.string.truck_vehicles, group = true)) }
    if (trucks) {
        row(Page.Truck, R.string.truck_confirmed, R.string.truck_confirmed_note)
        row(Page.Truck, R.string.truck_delete)
    }

    on(Page.Alerts, R.string.warn_about)
    row(Page.Alerts, R.string.category_police)
    row(Page.Alerts, R.string.category_cameras)
    row(Page.Alerts, R.string.category_crashes)
    row(Page.Alerts, R.string.category_hazards)
    row(Page.Alerts, R.string.category_works)
    row(Page.Alerts, R.string.category_jams)
    row(Page.Alerts, R.string.category_drones)
    if (droneScan) row(Page.Alerts, R.string.drone_scan, R.string.drone_scan_note)
    row(Page.Alerts, R.string.distance_coming, R.string.distances_title)
    row(Page.Alerts, R.string.distance_near, R.string.distances_title)
    row(Page.Alerts, R.string.distance_close, R.string.distances_title)
    row(Page.Alerts, R.string.cameras_both, R.string.cameras_both_note)
    row(Page.Alerts, R.string.show_next)
    row(Page.Alerts, R.string.swipe_confirm)
    row(Page.Alerts, R.string.tell_passed, R.string.tell_passed_note)

    on(Page.Sound)
    row(Page.Sound, R.string.sound_heard, *SoundMode.entries.map { it.label }.toIntArray(), R.string.words_sound)
    row(Page.Sound, R.string.speeding_sound, R.string.style_visual, R.string.style_chime, R.string.style_voice)
    row(Page.Sound, R.string.chime_only)
    row(Page.Sound, R.string.close_beep, R.string.close_beep_note)
    row(Page.Sound, R.string.say_weight)
    row(Page.Sound, R.string.quiet_music, R.string.quiet_music_note, R.string.music_cut)
    row(Page.Sound, R.string.vibrate)
    group(Page.Sound, R.string.output_label, listOf(R.string.output_media, R.string.output_speaker, R.string.output_call))
    row(Page.Sound, R.string.volume_label)
    row(Page.Sound, R.string.test_sound)

    on(Page.Map)
    group(Page.Map, R.string.theme_title, ThemeMode.shown.map { it.label } + Accent.shown.map { it.label } + R.string.words_theme)
    row(Page.Map, R.string.glass, R.string.glass_note, R.string.words_glass)
    group(Page.Map, R.string.map_style, MapLook.entries.map { it.label } + MapLook.entries.mapNotNull { it.note })
    row(Page.Map, R.string.buildings_3d)
    val sizes = NumberSize.entries.map { it.label } + R.string.words_numbers
    add(
        if (numbered) Setting(Page.Map, R.string.house_numbers, sizes)
        else Setting(Page.Map, R.string.house_numbers, sizes, at = R.string.map_style, group = true),
    )
    group(Page.Map, R.string.marker_title, MarkerStyle.shown.map { it.label } + listOf(R.string.marker_style, R.string.marker_colour))
    row(Page.Map, R.string.traffic_show)
    row(Page.Map, R.string.traffic_share, R.string.traffic_share_note)

    on(Page.Offline, R.string.words_offline)
    row(Page.Offline, R.string.offline_add, R.string.offline_add_note)
    row(Page.Offline, R.string.offline_region, R.string.offline_region_note)
    row(Page.Offline, R.string.offline_wifi, R.string.offline_wifi_note)
    row(Page.Offline, R.string.offline_auto, R.string.offline_auto_note)

    on(Page.Backup, R.string.words_backup)
    row(Page.Backup, R.string.backup_folder)
    row(Page.Backup, R.string.backup_mode, R.string.backup_manual, R.string.backup_daily, R.string.backup_weekly)
    row(Page.Backup, R.string.backup_password, R.string.backup_password_set)
    row(Page.Backup, R.string.backup_now)
    row(Page.Backup, R.string.backup_restore)
    row(Page.Backup, R.string.backup_elsewhere, R.string.backup_elsewhere_note)

    on(Page.Servers)
    row(Page.Servers, R.string.servers_add)
    row(Page.Servers, R.string.servers_check)
    row(Page.Servers, R.string.servers_operator)
    on(Page.FindServers)
    on(Page.Plugins)

    on(Page.About)
    row(Page.About, R.string.about_source)
    row(Page.About, R.string.about_issue, R.string.about_issue_note)
    row(Page.About, R.string.about_licence)
    on(Page.Privacy)
    on(Page.Licences)
}

/** Where a figure goes in a name such as "Volume: %1$d%%". */
private val FIGURE = Regex("%\\d+\\$[sd]")

/** A name with a figure in it as it is without one: "Volume". */
internal fun bare(name: String) = name.replace(FIGURE, "").replace("%%", "").trim().trimEnd(':').trim()

/** What every such name looks like once its figure is in it. */
internal fun likeness(name: String) =
    Regex(name.split(FIGURE).joinToString(".*") { Regex.escape(it.replace("%%", "%")) }, RegexOption.DOT_MATCHES_ALL)

/**
 * Which of the settings are meant by what is typed, best first: those named so before those that only mention it. Every
 * word has to be there, at least by its beginning. If nothing is, the ends of longer words may differ, as Polish ones do.
 */
internal fun findSettings(typed: String, names: List<String>, also: List<String>): List<Int> {
    val asked = words(typed)
    if (asked.isEmpty()) return emptyList()
    val named = names.map(::words)
    val mentioned = also.map(::words)
    fun find(cut: (String) -> String): List<Int> {
        val starts = asked.map(cut)
        fun has(all: List<String>, start: String) = all.any { it.startsWith(start) }
        return names.indices.filter { i -> starts.all { has(named[i], it) || has(mentioned[i], it) } }
            .sortedBy { i -> starts.count { !has(named[i], it) } }
    }
    return find { it }.ifEmpty { find { if (it.length >= 7) it.dropLast(2) else if (it.length >= 4) it.dropLast(1) else it } }
}

/** The setting somebody came to a page for. */
class Sought(private val name: Regex, val group: Boolean) {
    fun isCalled(label: String) = name.matches(label)
}

val LocalSought = compositionLocalOf<Sought?> { null }

/** Brings what was searched for into view and lights it up for a moment; does nothing to everything else. */
@Composable
fun Modifier.sought(label: String, shape: Shape, group: Boolean = false): Modifier {
    val sought = LocalSought.current
    if (sought == null || sought.group != group || !sought.isCalled(label)) return this
    val place = remember { BringIntoViewRequester() }
    val glow = remember { Animatable(0f) }
    val colour = MaterialTheme.colorScheme.primary
    val room = with(LocalDensity.current) { 96.dp.toPx() }
    LaunchedEffect(sought) {
        // Once the page has come in.
        delay(300)
        // With what is around it, not at the very edge.
        place.bringIntoView(Rect(0f, -room, 1f, 2 * room))
        repeat(2) {
            glow.animateTo(0.3f, tween(250))
            glow.animateTo(0f, tween(500))
        }
    }
    return bringIntoViewRequester(place).drawWithContent {
        drawContent()
        if (glow.value > 0f) drawOutline(shape.createOutline(size, layoutDirection, this), colour.copy(alpha = glow.value))
    }
}

/** Opens the search from the end of the title's line; once something is typed, it takes that away instead. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsSearchButton(searching: Boolean, typed: String, onSearch: () -> Unit, onClear: () -> Unit) {
    if (searching && typed.isEmpty()) return
    FilledTonalIconButton(
        if (searching) onClear else onSearch, shapes = IconButtonDefaults.shapes(),
        modifier = Modifier.padding(horizontal = 8.dp).size(48.dp),
    ) {
        if (searching) Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear))
        else Icon(painterResource(R.drawable.ic_search), stringResource(R.string.settings_search))
    }
}

/** Where the title was. */
@Composable
internal fun SettingsSearchField(typed: String, onType: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    // Not on the way back from a setting: then what was found is looked at, not typed over.
    LaunchedEffect(Unit) { if (typed.isEmpty()) focus.requestFocus() }
    TextField(
        typed, onType, Modifier.fillMaxWidth().focusRequester(focus),
        textStyle = MaterialTheme.typography.titleLarge,
        placeholder = {
            Text(stringResource(R.string.settings_search), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        // What is found is already there.
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

/** What the words typed find, each with the page it is on. */
@Composable
internal fun FoundSettings(typed: String, trucks: Boolean, numbered: Boolean, onOpen: (Page, Sought?) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    // Another language has other names.
    val index = remember(trucks, numbered, LocalConfiguration.current) { Index(context, trucks, numbered) }
    val found = remember(typed, index) { findSettings(typed, index.names, index.also).map { index.all[it] to index.names[it] } }
    if (found.isEmpty()) {
        Text(
            stringResource(R.string.settings_not_found, typed.trim()),
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Group {
        found.forEach { (setting, name) ->
            row { shapes ->
                val page = setting.page
                ActionRow(
                    shapes, name,
                    { onOpen(page, if (setting.at == 0) null else Sought(likeness(resources.getString(setting.at)), setting.group)) },
                    stringResource(if (setting.at == 0) page.summary else page.title),
                    leading = { ShapeIcon(shapeOf(page), page.colour, page.icon) },
                )
            }
        }
    }
}

private class Index(context: Context, trucks: Boolean, numbered: Boolean) {
    // As on the page of alerts, a car's own computer does not listen for drones.
    val all = settingsIndex(trucks, !context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE), numbered)
    val names = all.map { bare(context.getString(it.title)) }
    val also = all.map { setting -> setting.also.joinToString(" ") { bare(context.getString(it)) } }
}
