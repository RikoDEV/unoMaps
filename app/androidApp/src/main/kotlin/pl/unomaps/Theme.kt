package pl.unomaps

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.time.Instant
import kotlinx.coroutines.delay

@Composable
fun ThemeMode.isDark(where: Point): Boolean = when (this) {
    ThemeMode.Auto -> {
        var night by remember { mutableStateOf(isNight(Instant.now(), where)) }
        LaunchedEffect(where) {
            while (true) {
                night = isNight(Instant.now(), where)
                delay(60_000)
            }
        }
        night
    }
    ThemeMode.System -> isSystemInDarkTheme()
    ThemeMode.Light -> false
    ThemeMode.Dark, ThemeMode.Black -> true
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val colours = remember(context, configuration, dark, Rider.on, Appearance.accent, Appearance.black) {
        appColours(context, dark)
    }
    // Status bar icons follow our theme, which may differ from the system's.
    // Again after every configuration change, which can put the bars back to what they were before it.
    DisposableEffect(dark, configuration, Appearance.black) {
        val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        (context as? ComponentActivity)?.enableEdgeToEdge(bars, bars)
        // The theme chosen here may not be the system's, which the window's first colour follows.
        (context as? ComponentActivity)?.window?.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(
                if (dark && Appearance.black) android.graphics.Color.BLACK else if (dark) 0xFF17191D.toInt() else 0xFFF1F3F4.toInt(),
            ),
        )
        onDispose {}
    }
    MaterialExpressiveTheme(colorScheme = colours, motionScheme = MotionScheme.expressive(), content = content)
}
