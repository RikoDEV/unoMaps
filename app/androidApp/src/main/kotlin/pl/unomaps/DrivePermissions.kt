package pl.unomaps

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** "Not now" is taken for this long; a drive after that asks again. */
const val ASK_AGAIN_AFTER = 7 * 24 * 3_600_000L

/** Whether to ask, `refused` being when that was last answered with "not now", or 0. A clock set back does not silence it. */
fun askNow(missing: Boolean, refused: Long, now: Long) = missing && (refused == 0L || now - refused !in 0 until ASK_AGAIN_AFTER)

/** What Android gives only by a switch in its own settings, with no dialog of its own. */
enum class Leave(val refused: String, val icon: Int, val title: Int, val text: Int, private val page: String) {
    /** The small window with the map. Android allows it until the user takes it away. */
    SmallWindow(
        "refusedSmallWindow", R.drawable.ic_s_map, R.string.pip_ask_title, R.string.pip_ask_text,
        "android.settings.PICTURE_IN_PICTURE_SETTINGS",
    ),
    /** The speed pill. */
    Overlay(
        "refusedOverlay", R.drawable.ic_s_bubble, R.string.overlay_ask_title, R.string.overlay_ask_text,
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
    );

    fun missing(context: Context): Boolean = when (this) {
        Overlay -> !Settings.canDrawOverlays(context)
        SmallWindow -> context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            context.getSystemService(AppOpsManager::class.java).checkOpNoThrow(
                AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName,
            ) != AppOpsManager.MODE_ALLOWED
    }

    fun openSwitch(context: Context) = context.startActivity(
        Intent(page, "package:${context.packageName}".toUri())
            // Not the driver leaving: the app must not shrink into its small window over the switch.
            .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION),
    )
}

/** Whether this is missing now, looked at again on every return to the app: the switch is in Android's settings. */
@Composable
fun rememberMissing(leave: Leave): Boolean {
    val context = LocalContext.current
    var seen by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { seen++ }
    return remember(seen) { leave.missing(context) }
}

/**
 * What a drive is better with, asked for as one begins, however it began: the notification, then the small window on a
 * route or the floating pill off one, whichever is missing. None is needed to drive. The pill is not asked for once it
 * is turned off in the settings.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DrivePermissions(navigator: Navigator, driving: Boolean) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var offer by remember { mutableStateOf<Leave?>(null) }
    fun offerLeave() {
        val wanted = when {
            navigator.inCar -> null
            navigator.driving -> Leave.SmallWindow
            else -> Leave.Overlay.takeIf { navigator.settings.bubble }
        }
        offer = wanted?.takeIf { askNow(it.missing(context), prefs.getLong(it.refused, 0), System.currentTimeMillis()) }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { offerLeave() }
    LaunchedEffect(driving, navigator.driving) {
        offer = null
        if (!driving) return@LaunchedEffect
        val notify = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(notify) != PackageManager.PERMISSION_GRANTED) {
            notifications.launch(notify)
        } else {
            offerLeave()
        }
    }
    val leave = offer ?: return
    fun refuse() {
        offer = null
        prefs.edit { putLong(leave.refused, System.currentTimeMillis()) }
    }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        onDismissRequest = ::refuse,
        icon = { Icon(painterResource(leave.icon), null) },
        title = { Text(stringResource(leave.title)) },
        text = { Text(stringResource(leave.text)) },
        confirmButton = {
            Button(
                // Come back without it, the next drive asks again: it was wanted.
                onClick = {
                    offer = null
                    prefs.edit { remove(leave.refused) }
                    leave.openSwitch(context)
                },
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(R.string.overlay_ask_allow)) }
        },
        dismissButton = {
            TextButton(onClick = ::refuse, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.not_now)) }
        },
    )
}
