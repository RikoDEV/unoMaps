package pl.unomaps

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect

/** The plugins installed: each switched on or off, and what it is allowed. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PluginsPage(plugins: Plugins) {
    val context = LocalContext.current
    // Read again on coming back: one may have been installed or removed meanwhile.
    var resumed by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumed++
        onPauseOrDispose {}
    }
    val installed = remember(resumed, plugins.changes) { plugins.installed() }
    var asking by remember { mutableStateOf<InstalledPlugin?>(null) }
    if (installed.isEmpty()) {
        Group {
            row { InfoRow(it, stringResource(R.string.plugins_none), stringResource(R.string.plugins_none_note), R.drawable.ic_info) }
        }
    }
    installed.forEach { plugin ->
        val choice = remember(plugin.id, plugins.changes) { plugins.choice(plugin) }
        // Asked only of one that is on: nothing is run of one that is not.
        val says by produceState<PluginSays?>(null, plugin.id, choice != null) {
            value = if (choice == null) null else plugins.says(plugin)
        }
        Group {
            row { shapes ->
                TextSwitchRow(shapes, plugin.name, plugin.id, choice != null, R.drawable.ic_s_globe) { on ->
                    if (on) asking = plugin else plugins.choose(plugin, null)
                }
            }
            if (choice != null) {
                row {
                    SwitchRow(it, R.string.plugin_position, choice.position, R.drawable.ic_navigation, R.string.plugin_position_note) { on ->
                        plugins.choose(plugin, choice.copy(position = on))
                    }
                }
                if (says?.reports == true) row {
                    SwitchRow(it, R.string.plugin_reports, choice.reports, R.drawable.ic_report, R.string.plugin_reports_note) { on ->
                        plugins.choose(plugin, choice.copy(reports = on))
                    }
                }
                says?.settings?.let { activity ->
                    row {
                        ActionRow(
                            it, stringResource(R.string.plugin_settings),
                            {
                                try {
                                    context.startActivity(Intent().setComponent(ComponentName(plugin.id, activity)))
                                } catch (_: ActivityNotFoundException) {
                                    // It named a screen it does not have.
                                } catch (_: SecurityException) {
                                }
                            },
                            leading = { RowIcon(R.drawable.ic_server) },
                        )
                    }
                }
            }
        }
    }
    asking?.let { plugin ->
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            onDismissRequest = { asking = null },
            title = { Text(stringResource(R.string.plugin_on_title, plugin.name)) },
            text = { Text(stringResource(R.string.plugin_on_text)) },
            confirmButton = {
                Button(
                    onClick = {
                        plugins.choose(plugin, PluginChoice(plugin.certificate))
                        asking = null
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.plugin_turn_on)) }
            },
            dismissButton = { TextButton(onClick = { asking = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.servers_cancel)) } },
        )
    }
}
