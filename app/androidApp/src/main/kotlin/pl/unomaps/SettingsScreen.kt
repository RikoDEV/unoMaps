package pl.unomaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon

/** The last button of the strip at the top and what drops from it. There are no accounts: it is where the app is set up. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MainMenu(
    navigator: Navigator, model: MapViewModel, open: Boolean, onOpen: (Boolean) -> Unit,
    /** Null where the driving view is already up. */
    onDrive: (() -> Unit)?, onTrips: () -> Unit, onSettings: () -> Unit,
) {
    fun choose(what: () -> Unit) {
        onOpen(false)
        what()
    }
    // What drops is placed by what it is in: by the button, not by the whole strip.
    Box {
        TopEnd(R.drawable.ic_menu, R.string.menu) { onOpen(true) }
        // Two groups of the expressive menu: driving, and the app.
        GlassMenu(open, { onOpen(false) }) {
            Spacer(Modifier.height(8.dp))
            MenuCard(index = 0, count = 2, width = 260.dp) {
                val count = if (onDrive == null) 1 else 2
                Entry(0, count, stringResource(R.string.auto_drive), R.drawable.ic_navigation, { OnOff(navigator.autoDrive) }) {
                    val on = !navigator.autoDrive
                    navigator.change(autoDrive = on)
                    // Turning it on means now as well as next time.
                    if (on && onDrive != null) choose(onDrive)
                }
                if (onDrive != null) Entry(1, count, stringResource(R.string.drive_now), R.drawable.ic_speed) { choose(onDrive) }
            }
            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            MenuCard(index = 1, count = 2, width = 260.dp) {
                Entry(0, 3, stringResource(R.string.theme, stringResource(model.theme.label)), R.drawable.ic_theme) {
                    model.cycleTheme()
                }
                Entry(1, 3, stringResource(R.string.trips), R.drawable.ic_trips) { choose(onTrips) }
                Entry(2, 3, stringResource(R.string.settings), R.drawable.ic_settings) { choose(onSettings) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Entry(
    index: Int, count: Int, label: String, icon: Int,
    trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) {
    DropdownMenuItem(
        onClick = onClick,
        // The menu does not make room for what trails: a long label, or large letters, would run under it.
        text = { Text(label, if (trailing == null) Modifier else Modifier.widthIn(max = 164.dp)) },
        shape = if (index == 0) MenuDefaults.leadingItemShape else if (index == count - 1) MenuDefaults.trailingItemShape else MenuDefaults.middleItemShape,
        leadingIcon = { Icon(painterResource(icon), null) },
        trailingContent = trailing,
    )
}

/** The kinds of setting, each with a page of its own. */
internal enum class Page(val title: Int, val summary: Int, val icon: Int, val colour: Color) {
    General(R.string.settings_general, R.string.summary_general, R.drawable.ic_navigation, Color(0xFF1565C0)),
    Speed(R.string.settings_speed, R.string.summary_speed, R.drawable.ic_speed, Color(0xFFC62828)),
    Truck(R.string.truck_title, R.string.summary_truck, R.drawable.ic_s_truck, Color(0xFF5D4037)),
    Alerts(R.string.settings_alerts, R.string.summary_alerts, R.drawable.ic_report, Color(0xFFEF6C00)),
    Sound(R.string.sound_label, R.string.summary_sound, R.drawable.ic_volume, Color(0xFF6A1B9A)),
    Map(R.string.settings_map, R.string.summary_map, R.drawable.ic_theme, Color(0xFF00695C)),
    Offline(R.string.offline_title, R.string.summary_offline, R.drawable.ic_s_download, Color(0xFF0277BD)),
    Backup(R.string.backup_title, R.string.summary_backup, R.drawable.ic_s_backup, Color(0xFF283593)),
    Servers(R.string.servers_title, R.string.summary_servers, R.drawable.ic_server, Color(0xFF455A64)),
    Plugins(R.string.plugins_title, R.string.summary_plugins, R.drawable.ic_s_globe, Color(0xFFAD1457)),
    About(R.string.about, R.string.summary_about, R.drawable.ic_info, Color(0xFF2E7D32)),
    /** Reached from Servers, not from the list. */
    FindServers(R.string.servers_find, R.string.servers_find_note, R.drawable.ic_search, Color(0xFF455A64)),
    /** Reached from About, not from the list. */
    Privacy(R.string.privacy_title, R.string.privacy_note, R.drawable.ic_s_lock, Color(0xFF2E7D32)),
    Licences(R.string.licences, R.string.licences_note, R.drawable.ic_info, Color(0xFF2E7D32));

    /** The page this one is reached from, where that is not the list. */
    val parent: Page? get() = when (this) {
        FindServers -> Servers
        Privacy, Licences -> About
        else -> null
    }
}

/** How far in from the list, to tell going back from going on. */
private fun depth(page: Page?): Int = if (page == null) 0 else 1 + depth(page.parent)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun shapeOf(page: Page): RoundedPolygon = when (page) {
    Page.General -> MaterialShapes.Cookie9Sided
    Page.Speed -> MaterialShapes.SoftBurst
    Page.Alerts -> MaterialShapes.Pentagon
    Page.Truck -> MaterialShapes.Diamond
    Page.Sound -> MaterialShapes.Cookie4Sided
    Page.Map -> MaterialShapes.Clover4Leaf
    Page.Offline -> MaterialShapes.Arch
    Page.Backup -> MaterialShapes.Cookie6Sided
    Page.Servers, Page.FindServers -> MaterialShapes.Square
    Page.Plugins -> MaterialShapes.Gem
    Page.About, Page.Privacy, Page.Licences -> MaterialShapes.Sunny
}

/** Everything that can be set, over the map: a list of categories, and each one's page. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(navigator: Navigator, model: MapViewModel, onClose: () -> Unit) {
    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    var licence by rememberSaveable { mutableStateOf<String?>(null) }
    var typed by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    /** The page a search led to: the way back from it is to what was found. */
    var found by rememberSaveable { mutableStateOf<Page?>(null) }
    var sought by remember { mutableStateOf<Sought?>(null) }
    val open: (Page) -> Unit = {
        sought = null
        page = it
    }
    val back: () -> Unit = {
        when {
            licence != null -> licence = null
            page != null && page == found -> {
                found = null
                page = null
            }
            page == null && searching -> {
                typed = ""
                searching = false
            }
            page != null -> page?.parent.let {
                sought = null
                page = it
            }
            else -> onClose()
        }
    }
    val context = LocalContext.current
    /** The map over the settings, and what it is up for; see `AreaPicker`. */
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    picking?.let { mode ->
        AreaPicker((context.applicationContext as App).offline, navigator.dark, model.sunAt, mode) { picking = null }
        return
    }
    BackHandler(onBack = back)
    AnimatedContent(
        page,
        // The map behind would show through two pages that are both half faded.
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
        transitionSpec = {
            val forward = if (depth(targetState) > depth(initialState)) 1 else -1
            // One goes before the other comes, so that their words are never read through each other.
            (slideInHorizontally { it / 4 * forward } + fadeIn(tween(210, delayMillis = 90))) togetherWith
                (slideOutHorizontally { -it / 4 * forward } + fadeOut(tween(90)))
        },
        label = "settings",
    ) { shown ->
        // A new list starts at its top.
        CompositionLocalProvider(LocalSought provides sought.takeIf { shown == found }) {
            PageScaffold(
                licence ?: stringResource(shown?.title ?: R.string.settings), back, key = licence,
                actions = { if (shown == null) SettingsSearchButton(searching, typed, { searching = true }) { typed = "" } },
                heading = if (shown == null && searching) {
                    { SettingsSearchField(typed) { typed = it } }
                } else null,
            ) {
                when (shown) {
                    null -> {
                        val focus = LocalFocusManager.current
                            if (typed.isBlank()) {
                            Categories(R.string.settings_driving, listOf(Page.General, Page.Speed, Page.Truck, Page.Alerts, Page.Sound), open)
                            Categories(R.string.settings_app, listOf(Page.Map, Page.Offline, Page.Backup, Page.Servers, Page.Plugins, Page.About), open)
                        } else {
                            FoundSettings(typed, navigator.trucks.all.isNotEmpty(), navigator.look.numbered) { to, what ->
                                focus.clearFocus()
                                found = to
                                sought = what
                                page = to
                            }
                        }
                    }
                    Page.General -> GeneralPage(navigator)
                    Page.Speed -> SpeedPage(navigator)
                    Page.Truck -> TruckPage(navigator)
                    Page.Alerts -> AlertsPage(navigator)
                    Page.Sound -> SoundPage(navigator)
                    Page.Map -> MapPage(navigator, model)
                    Page.Offline -> OfflinePage((context.applicationContext as App).offline, navigator, model) { picking = it }
                    Page.Backup -> BackupPage((context.applicationContext as App).backups, navigator)
                    Page.Servers -> ServersPage(navigator.watcher.community) { open(Page.FindServers) }
                    Page.FindServers -> FindServersPage(navigator.watcher.community)
                    Page.Plugins -> PluginsPage(navigator.watcher.plugins)
                    Page.About -> AboutPage(onPrivacy = { open(Page.Privacy) }) { open(Page.Licences) }
                    Page.Privacy -> PrivacyPage(navigator.watcher.community)
                    Page.Licences -> LicencesPage(licence) { licence = it }
                }
            }
        }
    }
}

@Composable
private fun Categories(title: Int, pages: List<Page>, onOpen: (Page) -> Unit) {
    val backups = (LocalContext.current.applicationContext as App).backups
    Group(title) {
        pages.forEach { page ->
            row { shapes ->
                // Copies that have stopped being made are told of without the page being opened.
                val summary = if (page == Page.Backup && backups.failed) R.string.backup_failed else page.summary
                ActionRow(
                    shapes, stringResource(page.title), { onOpen(page) }, stringResource(summary),
                    leading = { ShapeIcon(shapeOf(page), page.colour, page.icon) },
                )
            }
        }
    }
}
