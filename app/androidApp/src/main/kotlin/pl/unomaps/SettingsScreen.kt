package pl.unomaps

import androidx.compose.foundation.layout.Box
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon

/** The round button in the search bar and what drops from it. There are no accounts: it is where the app is set up. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProfileMenu(
    navigator: Navigator, model: MapViewModel, open: Boolean, onOpen: (Boolean) -> Unit,
    /** Null where the driving view is already up. */
    onDrive: (() -> Unit)?, onTrips: () -> Unit, onSettings: () -> Unit,
) {
    fun choose(what: () -> Unit) {
        onOpen(false)
        what()
    }
    // What drops is placed by what it is in: by the button, not by the whole search bar.
    Box {
        FilledTonalIconButton(
            onClick = { onOpen(true) }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.padding(end = 4.dp).size(40.dp),
        ) {
            Icon(painterResource(R.drawable.ic_person), stringResource(R.string.menu))
        }
        // Two groups of the expressive menu: driving, and the app.
        DropdownMenuPopup(open, { onOpen(false) }) {
            DropdownMenuGroup(MenuDefaults.groupShape(0, 2), Modifier.widthIn(min = 260.dp)) {
                val count = if (onDrive == null) 1 else 2
                Entry(0, count, stringResource(R.string.auto_drive), R.drawable.ic_navigation, { Switch(navigator.autoDrive, null) }) {
                    val on = !navigator.autoDrive
                    navigator.change(autoDrive = on)
                    // Turning it on means now as well as next time.
                    if (on && onDrive != null) choose(onDrive)
                }
                if (onDrive != null) Entry(1, count, stringResource(R.string.drive_now), R.drawable.ic_speed) { choose(onDrive) }
            }
            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            DropdownMenuGroup(MenuDefaults.groupShape(1, 2), Modifier.widthIn(min = 260.dp)) {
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
        text = { Text(label) },
        shape = if (index == 0) MenuDefaults.leadingItemShape else if (index == count - 1) MenuDefaults.trailingItemShape else MenuDefaults.middleItemShape,
        leadingIcon = { Icon(painterResource(icon), null) },
        trailingContent = trailing,
    )
}

/** The kinds of setting, each with a page of its own. */
private enum class Page(val title: Int, val summary: Int, val icon: Int, val colour: Color) {
    General(R.string.settings_general, R.string.summary_general, R.drawable.ic_navigation, Color(0xFF1565C0)),
    Speed(R.string.settings_speed, R.string.summary_speed, R.drawable.ic_speed, Color(0xFFC62828)),
    Truck(R.string.truck_title, R.string.summary_truck, R.drawable.ic_s_truck, Color(0xFF5D4037)),
    Alerts(R.string.settings_alerts, R.string.summary_alerts, R.drawable.ic_report, Color(0xFFEF6C00)),
    Sound(R.string.sound_label, R.string.summary_sound, R.drawable.ic_volume, Color(0xFF6A1B9A)),
    Map(R.string.settings_map, R.string.summary_map, R.drawable.ic_theme, Color(0xFF00695C)),
    Offline(R.string.offline_title, R.string.summary_offline, R.drawable.ic_s_download, Color(0xFF0277BD)),
    Servers(R.string.servers_title, R.string.summary_servers, R.drawable.ic_server, Color(0xFF455A64)),
    Plugins(R.string.plugins_title, R.string.summary_plugins, R.drawable.ic_s_globe, Color(0xFFAD1457)),
    About(R.string.about, R.string.summary_about, R.drawable.ic_info, Color(0xFF2E7D32)),
    /** Reached from Servers, not from the list. */
    FindServers(R.string.servers_find, R.string.servers_find_note, R.drawable.ic_search, Color(0xFF455A64)),
    /** Reached from About, not from the list. */
    Privacy(R.string.privacy_title, R.string.privacy_note, R.drawable.ic_s_lock, Color(0xFF2E7D32)),
    Licences(R.string.licences, R.string.licences_note, R.drawable.ic_info, Color(0xFF2E7D32)),
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun shapeOf(page: Page): RoundedPolygon = when (page) {
    Page.General -> MaterialShapes.Cookie9Sided
    Page.Speed -> MaterialShapes.SoftBurst
    Page.Alerts -> MaterialShapes.Pentagon
    Page.Truck -> MaterialShapes.Diamond
    Page.Sound -> MaterialShapes.Cookie4Sided
    Page.Map -> MaterialShapes.Clover4Leaf
    Page.Offline -> MaterialShapes.Arch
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
    val back: () -> Unit = {
        when {
            licence != null -> licence = null
            page == Page.Licences || page == Page.Privacy -> page = Page.About
            page == Page.FindServers -> page = Page.Servers
            page != null -> page = null
            else -> onClose()
        }
    }
    val context = LocalContext.current
    var picking by rememberSaveable { mutableStateOf(false) }
    if (picking) {
        AreaPicker((context.applicationContext as App).offline, navigator.dark, model.sunAt) { picking = false }
        return
    }
    BackHandler(onBack = back)
    AnimatedContent(
        page,
        transitionSpec = {
            val forward = if (targetState != null) 1 else -1
            (slideInHorizontally { it / 4 * forward } + fadeIn()) togetherWith
                (slideOutHorizontally { -it / 4 * forward } + fadeOut())
        },
        label = "settings",
    ) { shown ->
        // A new list starts at its top.
        PageScaffold(licence ?: stringResource(shown?.title ?: R.string.settings), back, key = licence) {
            when (shown) {
                null -> {
                    Categories(R.string.settings_driving, listOf(Page.General, Page.Speed, Page.Truck, Page.Alerts, Page.Sound)) {
                        page = it
                    }
                    Categories(R.string.settings_app, listOf(Page.Map, Page.Offline, Page.Servers, Page.Plugins, Page.About)) { page = it }
                }
                Page.General -> GeneralPage(navigator)
                Page.Speed -> SpeedPage(navigator)
                Page.Truck -> TruckPage(navigator)
                Page.Alerts -> AlertsPage(navigator)
                Page.Sound -> SoundPage(navigator)
                Page.Map -> MapPage(navigator, model)
                Page.Offline -> OfflinePage((context.applicationContext as App).offline) { picking = true }
                Page.Servers -> ServersPage(navigator.watcher.community) { page = Page.FindServers }
                Page.FindServers -> FindServersPage(navigator.watcher.community)
                Page.Plugins -> PluginsPage(navigator.watcher.plugins)
                Page.About -> AboutPage(onPrivacy = { page = Page.Privacy }) { page = Page.Licences }
                Page.Privacy -> PrivacyPage(navigator.watcher.community)
                Page.Licences -> LicencesPage(licence) { licence = it }
            }
        }
    }
}

@Composable
private fun Categories(title: Int, pages: List<Page>, onOpen: (Page) -> Unit) {
    Group(title) {
        pages.forEach { page ->
            row { shapes ->
                ActionRow(
                    shapes, stringResource(page.title), { onOpen(page) }, stringResource(page.summary),
                    leading = { ShapeIcon(shapeOf(page), page.colour, page.icon) },
                )
            }
        }
    }
}
