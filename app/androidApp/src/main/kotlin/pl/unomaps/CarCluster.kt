package pl.unomaps

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The map behind the wheel, in cars that have a place for it. A session of its own beside the one on the main screen: it
 * only shows the drive, which the main one starts and ends. Nothing here can be pressed, and only the map may be drawn.
 */
class ClusterSession : Session(), DefaultLifecycleObserver {
    private val view = CarView()
    private var map: CarMap? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val navigator = (carContext.applicationContext as App).navigator
        view.night = carContext.isDarkMode
        val surface = CarMap(carContext, navigator, view, bare = true)
        map = surface
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surface)
        val screen = ClusterScreen(carContext, navigator, view)
        lifecycleScope.launch {
            snapshotFlow { listOf(navigator.state.tripState, navigator.driving, navigator.turn, navigator.rerouting) }
                .distinctUntilChanged().collect { screen.invalidate() }
        }
        return screen
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        view.night = carContext.isDarkMode
    }

    override fun onDestroy(owner: LifecycleOwner) {
        map?.release()
        map = null
    }
}

private class ClusterScreen(car: CarContext, private val navigator: Navigator, private val view: CarView) : Screen(car) {
    override fun onGetTemplate(): Template {
        // The template will not be built without a button; the cluster does not show it.
        val strip = ActionStrip.Builder().addAction(carContext.action(R.drawable.ic_my_location) { view.recentre() }).build()
        return NavigationTemplate.Builder().setActionStrip(strip).guidance(carContext, navigator).build()
    }
}
