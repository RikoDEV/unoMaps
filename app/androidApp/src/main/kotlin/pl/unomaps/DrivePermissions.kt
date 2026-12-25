package pl.unomaps

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import androidx.core.net.toUri

private const val ASKED_OVERLAY = "askedOverlay"

/**
 * What a drive is better with, asked for as one first begins, however it began: the notification, and then, once ever,
 * leave to draw over other apps for the floating button. Neither is needed to drive.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DrivePermissions(navigator: Navigator, driving: Boolean) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var offer by remember { mutableStateOf(false) }
    fun offerOverlay() {
        offer = !navigator.inCar && !Settings.canDrawOverlays(context) && !prefs.getBoolean(ASKED_OVERLAY, false)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { offerOverlay() }
    LaunchedEffect(driving) {
        if (!driving) return@LaunchedEffect
        val notify = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(notify) != PackageManager.PERMISSION_GRANTED) {
            notifications.launch(notify)
        } else {
            offerOverlay()
        }
    }
    if (!offer) return
    fun answered() {
        offer = false
        prefs.edit { putBoolean(ASKED_OVERLAY, true) }
    }
    AlertDialog(
        onDismissRequest = ::answered,
        icon = { Icon(painterResource(R.drawable.ic_s_bubble), null) },
        title = { Text(stringResource(R.string.overlay_ask_title)) },
        text = { Text(stringResource(R.string.overlay_ask_text)) },
        confirmButton = {
            Button(
                onClick = {
                    answered()
                    navigator.change(navigator.settings.copy(bubble = true))
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
                            // Not the driver leaving: the app must not shrink into its small window over the switch.
                            .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                    )
                },
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(R.string.overlay_ask_allow)) }
        },
        dismissButton = {
            TextButton(onClick = ::answered, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.not_now)) }
        },
    )
}
