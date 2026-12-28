package pl.unomaps

import android.app.UiModeManager
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.widget.Toast
import kotlinx.coroutines.delay
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import uniffi.unomaps_core.Kind

private const val MUTE = "pl.unomaps.MUTE"
private const val END = "pl.unomaps.END"
private const val REPORT = "pl.unomaps.REPORT"

/** Set by the car prompt, to go straight to driving mode. */
const val EXTRA_DRIVE = "drive"

class MainActivity : ComponentActivity() {
    private var small by mutableStateOf(false)
    /** What a shortcut asked for and has not been done yet. */
    private var asked by mutableStateOf<Ask?>(null)
    /** A server a link offered, not yet answered. */
    private var offered by mutableStateOf<ServerPair?>(null)
    private val navigator get() = (application as App).navigator

    private val buttons = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                MUTE -> navigator.toggleMute()
                REPORT -> navigator.watcher.run {
                    current()?.let { report(Kind.POLICE, it, false) } ?: tooWeak()
                }
                END -> if (navigator.cruising) navigator.stopCruise() else navigator.leave()
            }
        }
    }

    private fun action(name: String, icon: Int, label: Int) = RemoteAction(
        Icon.createWithResource(this, icon),
        getString(label),
        getString(label),
        PendingIntent.getBroadcast(this, 0, Intent(name).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE),
    )

    private fun Ask.Go.named() = Ask.Go(place.copy(name = getString(R.string.dropped_pin)))

    private val active get() = navigator.driving || navigator.cruising

    private fun act(intent: Intent?) {
        if (intent == null) return
        // Opened again from the list of recent apps: the shortcut was for the first time only.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        askedFor(intent)?.let { asked = if (it is Ask.Go && it.place.name.isBlank()) it.named() else it }
        // Said to the phone rather than to a car. What would need a car's screen is told to be beyond it.
        intent.data?.let { spokenAct(it.toString()) }?.let { act ->
            // Any app on the phone can send this, so none may make reports in the driver's name.
            when (val left = if (spokenReport(act) != null) Spoken.Back else navigator.spoken(this, act)) {
                is Spoken.Words -> Toast.makeText(this, left.text, Toast.LENGTH_LONG).show()
                is Spoken.Which, Spoken.Back, Spoken.Follow -> Toast.makeText(this, R.string.car_cannot, Toast.LENGTH_LONG).show()
                Spoken.Done -> Unit
            }
        }
        answered(intent)
        intent.data?.takeIf { it.scheme == "unomaps" }?.let { link ->
            offered = serverLink(link.toString(), BuildConfig.DEBUG)
            val word = when {
                offered == null -> R.string.servers_bad_link
                active -> R.string.servers_after_drive
                else -> null
            }
            word?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
            // Asked once, not again on every return to the app.
            intent.data = null
        }
        if (!intent.getBooleanExtra(EXTRA_DRIVE, false)) return
        intent.removeExtra(EXTRA_DRIVE)
        val located = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        // A drive along a route is not thrown away for this.
        if (located && !navigator.driving) navigator.startCruise()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        act(intent)
    }

    override fun onResume() {
        super.onResume()
        act(intent)
        // Leave to draw over other apps is given in the system's settings, and only shows on coming back.
        shrinkWhenLeft()
    }

    override fun onStart() {
        super.onStart()
        navigator.bubble.hide()
        navigator.cameBack()
    }

    override fun onStop() {
        super.onStop()
        if (active && navigator.floats && !isChangingConfigurations) navigator.bubble.show()
    }

    override fun onDestroy() {
        unregisterReceiver(buttons)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wanted = IntentFilter().apply { addAction(MUTE); addAction(END); addAction(REPORT) }
        ContextCompat.registerReceiver(this, buttons, wanted, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Opened by a shortcut to do something else, the app does not go off into driving mode first.
        val shortcut = askedFor(intent) != null || intent.data?.scheme in listOf("unomaps", "geo.action")
        setContent {
            val model: MapViewModel = viewModel()
            val dark = model.theme.isDark(model.sunAt)
            SideEffect { navigator.dark = dark }
            LaunchedEffect(model.theme) { followTheme(model.theme) }
            // From Android 12 the system shrinks the window itself when a route is left for another app.
            LaunchedEffect(navigator.driving, navigator.sound) {
                shrinkWhenLeft()
            }
            LaunchedEffect(Unit) {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        Connection.check()
                        delay(10_000)
                    }
                }
            }
            fun drive() = navigator.startCruise()
            val locating = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) drive()
            }
            // Only when opened afresh, not after turning the phone, and not over a question about an unfinished route.
            LaunchedEffect(Unit) {
                val located = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (savedInstanceState == null && !shortcut && navigator.autoDrive && located && !navigator.driving &&
                    navigator.destination == null && navigator.interrupted == null
                ) {
                    drive()
                }
            }
            LaunchedEffect(asked) {
                when (val want = asked) {
                    null -> {}
                    is Ask.Go -> {
                        navigator.plan(want.place, null)
                        asked = null
                    }
                    // The map screen does the rest, once it is the one shown.
                    Ask.Search, Ask.Fuel, is Ask.Find -> {
                        if (navigator.cruising) navigator.stopCruise()
                        // On a route being driven, it is a stop on the way that is looked for.
                        if (navigator.driving) navigator.addingStop = true else navigator.cancel()
                    }
                }
            }
            AppTheme(dark) {
                DrivePermissions(navigator, active && !small)
                // Not put before a driver: it waits until the drive is over.
                offered?.takeIf { !active && !small }?.let {
                    ServerOffer(navigator.watcher.community, it) { offered = null }
                }
                MapBehind(rememberStyle(dark, navigator.look, navigator.buildings, marked = true), dark) {
                    if (navigator.cruising) {
                        CruiseScreen(navigator, model, dark, small, start = model.sunAt)
                    } else if (navigator.destination != null && (!navigator.addingStop || small)) {
                        NavigationScreen(navigator, dark, small)
                    } else {
                        MapScreen(
                            model, dark, onRoute = navigator::plan, navigator = navigator,
                            ask = asked, onAsked = { asked = null },
                            onDrive = {
                                val fine = Manifest.permission.ACCESS_FINE_LOCATION
                                if (checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED) drive()
                                else locating.launch(fine)
                            },
                        )
                    }
                    navigator.interrupted?.takeIf { !active && navigator.destination == null }?.let { place ->
                        ResumeSheet(
                            navigator, place, model.sunAt, dark,
                            onResume = { via, route ->
                                val fine = Manifest.permission.ACCESS_FINE_LOCATION
                                navigator.forgetInterrupted()
                                if (checkSelfPermission(fine) == PackageManager.PERMISSION_GRANTED) navigator.resume(place, via, route)
                                else navigator.plan(place, null, via)
                            },
                            onOptions = { via ->
                                navigator.forgetInterrupted()
                                navigator.plan(place, null, via)
                            },
                            onDiscard = navigator::forgetInterrupted,
                        )
                    }
                }
            }
        }
    }

    // Only a route shrinks into a small window, for its map. Without one there is the floating pill, or, without leave to
    // draw over other apps, nothing but the notification.
    private fun shrinkWhenLeft() = setPictureInPictureParams(pictureInPicture(navigator.driving))

    private fun pictureInPicture(auto: Boolean) = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(3, 4))
        // The window's own buttons: it takes no touches otherwise.
        .setActions(
            listOf(
                action(REPORT, R.drawable.ic_report, R.string.report_police),
                action(
                    MUTE,
                    if (navigator.muted) R.drawable.ic_volume_off else R.drawable.ic_volume,
                    if (navigator.muted) R.string.unmute else R.string.mute,
                ),
                action(END, R.drawable.ic_close, R.string.stop_navigation),
            ),
        )
        .apply { if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(auto) }
        .build()

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        navigator.goingOut()
        if (Build.VERSION.SDK_INT < 31 && navigator.driving) enterPictureInPictureMode(pictureInPicture(false))
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        small = isInPictureInPictureMode
    }
}

/** Has the system draw what it draws itself, the screen shown while the app starts above all, in the chosen theme. */
private fun Context.followTheme(theme: ThemeMode) {
    if (Build.VERSION.SDK_INT < 31) return
    getSystemService(UiModeManager::class.java).setApplicationNightMode(
        when (theme) {
            ThemeMode.Light -> UiModeManager.MODE_NIGHT_NO
            ThemeMode.Dark, ThemeMode.Black -> UiModeManager.MODE_NIGHT_YES
            else -> UiModeManager.MODE_NIGHT_AUTO
        },
    )
}
