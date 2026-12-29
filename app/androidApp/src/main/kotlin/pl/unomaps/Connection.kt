package pl.unomaps

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What keeps new reports from coming. */
enum class Trouble(val title: Int, val icon: Int) {
    NoInternet(R.string.no_internet, R.drawable.ic_cloud_off),
    NoServer(R.string.no_server, R.drawable.ic_server),
}

/** Longer than a change from one network to another, or a bridge, takes. */
const val OFF_AFTER = 5_000L
/** One lost request is no news; two over this long are. */
const val SILENT_AFTER = 10_000L
/** How long an answer vouches for the server, while the app is open and asks it nothing else. */
const val HEARD_FOR = 60_000L

/** Works out from the network and the nodes' answers what is wrong, if anything. Times are in milliseconds. */
class Reach {
    private var offSince: Long? = null
    private var proven = true
    private var missedSince: Long? = null
    private var misses = 0
    private var heardAt: Long? = null

    /** `proven` once Android has reached the internet over this network: a hotel's sign-in page is not that. */
    fun network(there: Boolean, proven: Boolean, now: Long) {
        this.proven = proven
        if (!there) {
            if (offSince == null) offSince = now
        } else if (offSince != null) {
            offSince = null
            forget()
        }
    }

    /** What was missed without a network says nothing about the server. */
    private fun forget() {
        missedSince = null
        misses = 0
        heardAt = null
    }

    fun answered(now: Long) {
        forget()
        heardAt = now
    }

    fun missed(now: Long) {
        if (offSince != null) return
        if (missedSince == null) missedSince = now
        misses++
    }

    /** Whether it is worth asking a node only to know that it is there. */
    fun unsure(now: Long) =
        offSince == null && (misses > 0 || heardAt.let { it == null || now - it >= HEARD_FOR })

    fun trouble(now: Long): Trouble? {
        offSince?.let { return if (now - it >= OFF_AFTER) Trouble.NoInternet else null }
        val since = missedSince ?: return null
        if (misses < 2 || now - since < SILENT_AFTER) return null
        return if (proven) Trouble.NoServer else Trouble.NoInternet
    }

    /** When the answer may change with nothing new heard. */
    fun lookAgainAt(): Long? = offSince?.plus(OFF_AFTER) ?: missedSince?.takeIf { misses >= 2 }?.plus(SILENT_AFTER)
}

/** The app's connection to its nodes, for every screen. */
object Connection {
    var trouble by mutableStateOf<Trouble?>(null)
        private set

    private val reach = Reach()
    private val scope = MainScope()
    private var again: Job? = null

    fun init(context: Context) {
        val networks = context.getSystemService(ConnectivityManager::class.java)
        // Without any network the callback below is not called at all.
        if (networks.activeNetwork == null) told { network(false, proven = false, it) }
        networks.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, has: NetworkCapabilities) =
                told { network(true, has.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), it) }

            override fun onLost(network: Network) = told { network(false, proven = false, it) }
        })
    }

    fun answered() = told { answered(it) }

    fun missed() = told { missed(it) }

    /** Asks a node whether it is there, if that is in doubt. */
    suspend fun check() {
        if (synchronized(reach) { reach.unsure(SystemClock.elapsedRealtime()) }) Backend.greet()
    }

    private fun told(news: Reach.(Long) -> Unit) = synchronized(reach) {
        val now = SystemClock.elapsedRealtime()
        reach.news(now)
        trouble = reach.trouble(now)
        again?.cancel()
        again = reach.lookAgainAt()?.takeIf { it > now }?.let {
            scope.launch {
                delay(it - now)
                synchronized(reach) { trouble = reach.trouble(SystemClock.elapsedRealtime()) }
            }
        }
    }
}

/**
 * Says that nothing new can be heard, for as long as that lasts: in full at first, then as a small pill that opens
 * again when tapped, so that an empty road is never mistaken for a clear one.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ConnectionCard(trouble: Trouble, modifier: Modifier = Modifier) {
    var open by remember(trouble) { mutableStateOf(true) }
    LaunchedEffect(trouble, open) {
        delay(8_000)
        open = false
    }
    Surface(
        onClick = { open = !open },
        modifier = modifier.glass(MaterialTheme.shapes.extraLarge, 6.dp, THICK).semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.extraLarge,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
                .padding(if (open) 12.dp else 6.dp).padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (open) 12.dp else 8.dp),
        ) {
            Box(
                Modifier.size(if (open) 56.dp else 36.dp)
                    .background(MaterialTheme.colorScheme.errorContainer, MaterialShapes.Cookie9Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(trouble.icon), null, Modifier.size(if (open) 28.dp else 20.dp),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    stringResource(trouble.title),
                    style = if (open) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleSmall,
                )
                if (open) Text(stringResource(R.string.no_news), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** The card, on the screens that have no warnings to put it under. */
@Composable
fun ConnectionNote(modifier: Modifier = Modifier, above: Dp = 0.dp) {
    Column(modifier) { Appearing(Connection.trouble) { Box(Modifier.padding(top = above)) { ConnectionCard(it) } } }
}
