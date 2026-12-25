package pl.unomaps

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Spot
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A drone silent for this long has gone, or gone out of range. */
private const val HEARD_MS = 60_000L
private const val FLIGHTS_EVERY_MS = 30_000L
/** Android allows an app only a few Wi-Fi scans in two minutes. */
private const val WIFI_EVERY_MS = 31_000L

/** A flight someone declared: an area in which a drone may be, not where one is. */
data class Flight(val id: String, val at: Geo, val radius: Double, val until: Long)

/** What scanning for drones needs the driver to allow. */
val DronePermissions: Array<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_SCAN)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
}.toTypedArray()

/**
 * The two automatic sources of drones, kept apart on screen: flights declared in advance, from the node, and drones
 * heard by radio. What is heard stays on the phone, and is gone when the drive ends.
 */
@SuppressLint("MissingPermission")
class Drones(private val context: Context) {
    private val serviceUuid = ParcelUuid.fromString("0000fffa-0000-1000-8000-00805f9b34fb")
    private val main = Handler(Looper.getMainLooper())

    private data class Heard(val number: Int, val at: Geo, val time: Long)

    /** By the transmitter's address, which is never shown, stored or sent. */
    private val heard = ConcurrentHashMap<String, Heard>()
    private var numbers = 0
    private var listening = false
    private var aware: WifiAwareSession? = null

    private var flights = emptyList<Flight>()
    private var fetched = 0L
    private var fetchedFor = emptyList<String>()

    private fun hear(address: String, position: RemoteId.Position?) {
        position ?: return
        if (heard.size > 50 && !heard.containsKey(address)) return
        heard.compute(address) { _, was ->
            Heard(was?.number ?: ++numbers, Geo(position.lat, position.lon), SystemClock.elapsedRealtime())
        }
    }

    private val bluetooth = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            hear(result.device.address, result.scanRecord?.getServiceData(serviceUuid)?.let(RemoteId::fromAdvert))
        }

        override fun onScanFailed(code: Int) {
            Log.w("unoMaps", "Bluetooth scan failed: $code")
        }
    }

    private val wifi = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT < 30) return
            val manager = context.getSystemService(WifiManager::class.java) ?: return
            for (network in manager.scanResults) {
                for (element in network.informationElements) {
                    if (element.id != 221) continue // vendor specific
                    val bytes = element.bytes.let { buffer -> ByteArray(buffer.remaining()).also(buffer::get) }
                    // OUI FA-0B-BC is ASD-STAN; the rest is app code, counter, messages.
                    if (bytes.size > 3 && bytes[0] == 0xFA.toByte() && bytes[1] == 0x0B.toByte() && bytes[2] == 0xBC.toByte()) {
                        hear(network.BSSID, RemoteId.fromAdvert(bytes.copyOfRange(3, bytes.size)))
                    }
                }
            }
        }
    }

    private val wifiScan = object : Runnable {
        override fun run() {
            @Suppress("DEPRECATION")
            context.getSystemService(WifiManager::class.java)?.startScan()
            main.postDelayed(this, WIFI_EVERY_MS)
        }
    }

    val allowed get() = DronePermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Listens on everything this phone has; safe to call again. */
    fun listen() {
        if (listening || !allowed) return
        listening = true
        // Any one radio may be missing or switched off; the others still listen.
        runCatching {
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                .setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED).build()
            val filter = ScanFilter.Builder().setServiceData(serviceUuid, byteArrayOf(0x0D), byteArrayOf(-1)).build()
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
                ?.startScan(listOf(filter), settings, bluetooth)
        }.onFailure { Log.w("unoMaps", "no Bluetooth scan", it) }
        runCatching {
            context.registerReceiver(wifi, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
            wifiScan.run()
        }.onFailure { Log.w("unoMaps", "no Wi-Fi scan", it) }
        runCatching { listenNearby() }.onFailure { Log.w("unoMaps", "no Wi-Fi Aware", it) }
    }

    /** Wi-Fi Neighbour Awareness, the fourth way a drone may announce itself. */
    private fun listenNearby() {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)) return
        val manager = context.getSystemService(WifiAwareManager::class.java)?.takeIf { it.isAvailable } ?: return
        manager.attach(object : AttachCallback() {
            override fun onAttached(session: WifiAwareSession) {
                if (!listening) return session.close()
                aware = session
                val config = SubscribeConfig.Builder().setServiceName("org.opendroneid.remoteid").build()
                session.subscribe(config, object : DiscoverySessionCallback() {
                    override fun onServiceDiscovered(peer: PeerHandle, info: ByteArray?, filter: List<ByteArray>?) {
                        info ?: return
                        val position = RemoteId.fromAdvert(info)
                            ?: RemoteId.decode(info.copyOfRange(minOf(1, info.size), info.size))
                        hear("aware-${peer.hashCode()}", position)
                    }
                }, main)
            }
        }, main)
    }

    fun deafen() {
        if (!listening) return
        listening = false
        runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(bluetooth)
        }
        runCatching { context.unregisterReceiver(wifi) }
        main.removeCallbacks(wifiScan)
        aware?.close()
        aware = null
        heard.clear()
    }

    /** The declared flights around these cells, asked for twice a minute at most. */
    private suspend fun refresh(cells: List<String>) {
        val now = SystemClock.elapsedRealtime()
        if (cells == fetchedFor && now - fetched < FLIGHTS_EVERY_MS) return
        fetched = now
        fetchedFor = cells
        try {
            val answer = JSONArray(
                Backend.ask("/v1/flights?c=${cells.joinToString(",")}") { throw IOException("no node") },
            )
            flights = List(answer.length()) { i ->
                val it = answer.getJSONObject(i)
                Flight(
                    it.getString("id"), Geo(it.getDouble("lat"), it.getDouble("lon")),
                    it.getDouble("radius_m"), it.getLong("until"),
                )
            }
        } catch (unreachable: IOException) {
            Log.w("unoMaps", "no declared flights", unreachable)
        } catch (broken: JSONException) {
            Log.w("unoMaps", "no declared flights", broken)
        }
    }

    /** What the warnings and the map are told of, each as what it is. */
    suspend fun spots(cells: List<String>): List<Spot> {
        refresh(cells)
        val now = System.currentTimeMillis() / 1000
        heard.values.removeAll { SystemClock.elapsedRealtime() - it.time > HEARD_MS }
        // Ids starting "n" are not reports, so nobody is asked whether they are still there.
        return flights.filter { it.until > now }.map { spot("nfl-${it.id}", "drone_declared", it.at, it.radius) } +
            heard.values.map { spot("nrid-${it.number}", "drone_detected", it.at, null) }
    }

    private fun spot(id: String, kind: String, at: Geo, radius: Double?) = Spot(
        id = id, kind = kind, at = at, bearing = null, road = null, confirmed = true,
        limit = null, size = radius,
    )
}
