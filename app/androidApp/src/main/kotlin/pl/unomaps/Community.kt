package pl.unomaps

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.unomaps_core.CarBrand
import uniffi.unomaps_core.Issuance
import uniffi.unomaps_core.Kind
import uniffi.unomaps_core.Probe
import uniffi.unomaps_core.signProbe
import uniffi.unomaps_core.Report
import uniffi.unomaps_core.Signed
import uniffi.unomaps_core.StampClaim
import uniffi.unomaps_core.signStampedReport
import uniffi.unomaps_core.stampWeek
import uniffi.unomaps_core.Vote
import uniffi.unomaps_core.attestationChallenge
import uniffi.unomaps_core.categoryOf
import uniffi.unomaps_core.cellOf
import uniffi.unomaps_core.cellsAround
import uniffi.unomaps_core.signReport
import uniffi.unomaps_core.signVote
import uniffi.unomaps_core.walletDay

fun Kind.wire() = name.lowercase()

fun Kind.category() = categoryOf(wire())

/** Addresses of nodes or issuers, by comma or line: the driver's own if set, else the built-in ones. */
fun addresses(own: String?, builtIn: String): List<String> =
    (own?.takeIf { it.isNotBlank() } ?: builtIn).split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

/** Trust stamps kept at most. One is staked on each report while there are any. */
private const val STAMPS_HELD = 5

/** What says nothing about the road ahead that others could confirm: nothing to stake on, or to earn. */
private val unstaked = setOf(Kind.NOT_ON_MY_ROAD, Kind.WRONG_LIMIT, Kind.MISSING_ROAD)

/** What others' likes have done for the driver since they were last thanked. */
data class Thanks(val mine: Int = 0, val liked: Int = 0, val kind: String? = null) {
    operator fun plus(other: Thanks) =
        Thanks(mine + other.mine, liked + other.liked, kind.takeIf { it == other.kind })
}

/**
 * An event this phone reported or liked, to hear how many others like it. `seen` of its likes have been told of, or are
 * this phone's own.
 */
private data class Watched(
    val id: String, val kind: String, val mine: Boolean, val seen: Int, val next: Long, val until: Long,
) {
    override fun toString() = "$id $kind $mine $seen $next $until"

    /** Again in 3 to 7 minutes: seldom, and at no telling moment. */
    fun later(now: Long) = copy(next = now + (3..7).random() * 60_000L)

    companion object {
        fun read(text: String) = text.split(' ').let {
            Watched(it[0], it[1], it[2].toBoolean(), it[3].toInt(), it[4].toLong(), it[5].toLong())
        }
    }
}

/** A report that may yet earn stamps: asked about after a while, and dropped when nodes have forgotten it. */
private data class Claim(val id: String, val key: String, val next: Long, val until: Long) {
    override fun toString() = "$id $key $next $until"

    /** Later by 5 to 20 minutes, at random, so that claims do not follow reports like a shadow. */
    fun later(now: Long) = copy(next = now + (5..20).random() * 60_000L)

    companion object {
        fun read(text: String) = text.split(' ').let { Claim(it[0], it[1], it[2].toLong(), it[3].toLong()) }
    }
}

/** Talks to the nodes: what is around, and reporting and confirming with anonymous tokens. */
class Community(private val context: Context) {
    private val offline = (context.applicationContext as App).offline.store
    /** What the trips page counts. */
    val events = TripEvents(context)
    private val prefs = context.getSharedPreferences("community", Context.MODE_PRIVATE)
    private val wallet = Mutex()
    private val nodes = Servers(nodes = true) { addresses(ownNodes, BuildConfig.NODE_URL) }
    private val issuers = Servers { addresses(ownIssuers, BuildConfig.ISSUER_URL) }

    /** Servers the driver added in the settings, used in place of the built-in ones. */
    var ownNodes: String
        get() = prefs.getString("nodes", "").orEmpty()
        set(value) = prefs.edit().putString("nodes", value).apply()
    var ownIssuers: String
        get() = prefs.getString("issuers", "").orEmpty()
        set(value) = prefs.edit().putString("issuers", value).apply()

    private var savedServers: String
        get() = prefs.getString("serverList", "").orEmpty()
        set(value) = prefs.edit().putString("serverList", value).apply()

    /** The servers the driver has to switch between, beside the built-in ones. */
    var servers: List<SavedServer>
        get() = withInUse(savedFromJson(savedServers), ownNodes, ownIssuers)
        set(value) {
            savedServers = savedToJson(value)
        }

    /** Null for the built-in ones. */
    fun use(server: SavedServer?) {
        // One in use that was never saved would be gone with the switch.
        servers = servers
        ownNodes = server?.nodes.orEmpty()
        ownIssuers = server?.issuers.orEmpty()
    }

    /** Reports this phone made: it knows about them already. */
    fun mine(id: String) = has("mine", id)

    /** Reports this phone made or has voted on: not to be asked about, or voted on twice. */
    fun settled(id: String) = has("settled", id)

    private fun has(set: String, id: String) = id in prefs.getStringSet(set, emptySet())!!

    private fun add(set: String, id: String) {
        // A day of ids at most matters; the cap keeps the set small for good.
        val kept = prefs.getStringSet(set, emptySet())!!.toList().takeLast(200)
        prefs.edit().putStringSet(set, (kept + id).toSet()).apply()
    }

    /** When this phone last marked where it is driving. */
    private var marked = 0L

    /**
     * What is around. Once a minute while `driving`, the request also marks the cell the phone is in, so that nodes can
     * say how many are on the road; the mark says nothing about which phone left it.
     */
    suspend fun around(point: Point, driving: Boolean): Area {
        val cells = cellsAround(point.lat, point.lon).joinToString(",")
        val now = SystemClock.elapsedRealtime()
        val here = if (driving && (marked == 0L || now - marked >= 60_000)) "&here=${cellOf(point.lat, point.lon)}" else ""
        val answer = nodes.ask("GET", "/v1/cells?c=$cells$here")
        check(answer.status == 200) { "node said ${answer.status}" }
        if (here.isNotEmpty()) marked = now
        val text = answer.body.decodeToString()
        val area = parseArea(text)
        // Kept for a restart without signal.
        withContext(Dispatchers.IO) { offline.remember(text) }
        return area
    }

    /** What was said of a few cells, held a minute: several routes share most of theirs. */
    private val heard = HashMap<String, Pair<Long, Area>>()

    /**
     * What is reported in these cells, for a whole route rather than for here: nothing marks the phone, and the cells go
     * in their own order, so that the request does not tell which way the route runs. What the node cannot say, the
     * downloaded areas do.
     */
    suspend fun inCells(cells: Collection<String>): Area {
        val parts = cells.sorted().chunked(19).map { some ->
            val key = some.joinToString(",")
            val now = SystemClock.elapsedRealtime()
            synchronized(heard) { heard[key]?.takeIf { now - it.first < 60_000 }?.second } ?: try {
                val answer = nodes.ask("GET", "/v1/cells?c=$key")
                check(answer.status == 200) { "node said ${answer.status}" }
                parseArea(answer.body.decodeToString()).also {
                    synchronized(heard) {
                        if (heard.size > 100) heard.clear()
                        heard[key] = now to it
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "nothing heard of these cells", failed)
                withContext(Dispatchers.IO) { parseArea(offline.around(some, System.currentTimeMillis() / 1000)) }
            }
        }
        return Area(
            spots = parts.flatMap { it.spots }.distinctBy { it.id },
            sections = parts.flatMap { it.sections }.distinctBy { it.id },
            ends = parts.fold(emptyMap()) { all, part -> all + part.ends },
        )
    }

    private fun today() = System.currentTimeMillis() / 86_400_000

    /**
     * Today's tokens, fetched ahead of time, so that the issuer cannot match the moment they were issued to the moment
     * one is used.
     */
    suspend fun prepare() {
        try {
            wallet.withLock { todaysWallet() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            Log.w("unoMaps", "no tokens yet", failed)
        }
    }

    private suspend fun publishedKeys(): JSONObject {
        val published = issuers.ask("GET", "/issuer/keys")
        check(published.status == 200) { "issuer said ${published.status}" }
        return JSONArray(published.body.decodeToString()).getJSONObject(0)
    }

    private suspend fun todaysWallet(): String {
        prefs.getString("wallet", null)?.takeIf { walletDay(it).toLong() == today() }?.let { return it }
        return newWallet(publishedKeys())
    }

    /** Fetches tokens under `keys`. The wallet held is replaced only once they are in hand. */
    private suspend fun newWallet(keys: JSONObject): String {
        val day = keys.getLong("day")
        // Blinding fifty tokens is work: not on the main thread.
        val issuance = withContext(Dispatchers.Default) { Issuance(keys.toString()) }
        val device = deviceName(context, day)
        val chain = withContext(Dispatchers.IO) {
            attestation(attestationChallenge(day.toUInt(), device, issuance.request()))
        }
        val ask = JSONObject()
            .put("device", device)
            .put("day", day)
            .put("request", JSONObject(issuance.request()))
            .put("attestation", JSONArray(chain))
        val answer = issuers.ask("POST", "/issuer/tokens", "application/json", ask.toString().toByteArray())
        check(answer.status == 200) { "issuer said ${answer.status}" }
        return withContext(Dispatchers.Default) { issuance.finish(answer.body.decodeToString()) }.also { fresh ->
            val old = prefs.getString("wallet", null)
            val edit = prefs.edit().putString("wallet", fresh)
            // Kept for votes on what was reported yesterday, which only count with yesterday's tokens.
            if (old != null && walletDay(old).toLong() < walletDay(fresh).toLong()) edit.putString("wallet.before", old)
            edit.apply()
        }
    }

    /** Spends a token on a message and gives it to a node. The token is gone once signed, taken or not. */
    private suspend fun attempt(path: String, day: Long?, sign: (String) -> Signed): Pair<Int, String> {
        val before = prefs.getString("wallet.before", null)?.takeIf { walletDay(it).toLong() == day }
        val slot = if (before != null) "wallet.before" else "wallet"
        val held = before ?: todaysWallet()
        val signed = withContext(Dispatchers.Default) { sign(held) }
        prefs.edit().putString(slot, signed.wallet).apply()
        return nodes.ask("POST", "/v1/$path", "application/x-protobuf", signed.wire).status to signed.id
    }

    private suspend fun send(path: String, day: Long? = null, sign: (String) -> Signed): String = wallet.withLock {
        var (status, id) = attempt(path, day, sign)
        // Refused as signed by nobody known. Only if the issuer really has other keys are new tokens worth fetching:
        // a node saying so is not enough to throw a day's tokens away.
        if (status == 401) {
            val keys = publishedKeys()
            val held = prefs.getString("wallet", null)?.let { JSONObject(it).optString("public") }
            if (held != keys.getString("credential")) {
                newWallet(keys)
                attempt(path, null, sign).let {
                    status = it.first
                    id = it.second
                }
            }
        }
        check(status == 202) { "node said $status" }
        id
    }

    // To ten seconds: the exact second would help match a report to the connection that carried it.
    private fun seconds() = (System.currentTimeMillis() / 10_000 * 10).toULong()

    suspend fun report(
        kind: Kind, at: Point, bearing: Double?, road: String?, motorway: Boolean, accuracy: Double, brand: CarBrand? = null,
        limit: Int? = null,
    ) {
        val report = Report(kind, at.lat, at.lon, bearing, road, motorway, accuracy, seconds(), brand, limit?.toUShort())
        val staked = kind !in unstaked
        val stamp = if (staked) takeStamp() else null
        var key = ""
        val id = try {
            send("reports") { held ->
                (stamp?.let { signStampedReport(held, report, it) } ?: signReport(held, report)).also { key = it.key }
            }
        } catch (failed: Exception) {
            // Not taken, so not spent.
            stamp?.let { keepStamps(listOf(it)) }
            throw failed
        }
        add("mine", id)
        add("settled", id)
        if (staked) {
            watch(id, kind.wire(), mine = true)
            val now = System.currentTimeMillis()
            saveClaims(claims() + Claim(id, key, 0, now + 36 * 3_600_000L).later(now))
        }
    }

    private fun stamps() = prefs.getStringSet("stamps", emptySet())!!.toList()

    private fun keepStamps(more: List<String>) {
        prefs.edit().putStringSet("stamps", (stamps() + more).takeLast(STAMPS_HELD).toSet()).apply()
    }

    /** The oldest stamp still good, taken out. */
    private fun takeStamp(): String? {
        val week = today() / 7
        val good = stamps().filter { stampWeek(it).toLong() + 1 >= week }.sortedBy { stampWeek(it) }
        prefs.edit().putStringSet("stamps", good.drop(1).toSet()).apply()
        return good.firstOrNull()
    }

    private fun claims() = prefs.getStringSet("claims", emptySet())!!.map(Claim::read)

    private fun saveClaims(claims: List<Claim>) {
        val now = System.currentTimeMillis()
        prefs.edit().putStringSet("claims", claims.filter { it.until > now }.map { "$it" }.toSet()).apply()
    }

    /** Asks for what one report has earned, if one is due. Cheap to call often. */
    suspend fun claim() {
        val now = System.currentTimeMillis()
        val due = claims().firstOrNull { it.next <= now && it.until > now } ?: return
        if (stamps().size >= STAMPS_HELD) return
        // Put off before asking, so that a second call meanwhile does not ask too.
        saveClaims(claims().map { if (it.id == due.id) it.later(now) else it })
        try {
            val keys = issuers.ask("GET", "/issuer/stamp-keys")
            check(keys.status == 200) { "issuer said ${keys.status}" }
            val asking = withContext(Dispatchers.Default) { StampClaim(keys.body.decodeToString(), due.id, due.key) }
            val answer =
                issuers.ask("POST", "/issuer/stamp", "application/json", asking.request().toByteArray())
            if (answer.status == 200) keepStamps(asking.finish(answer.body.decodeToString()))
            // Paid, paid before, or never to be. Otherwise not confirmed yet: asked again later.
            if (answer.status in listOf(200, 400, 403, 410)) saveClaims(claims().filterNot { it.id == due.id })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            Log.w("unoMaps", "no stamp yet", failed)
        }
    }

    /** One speed sample, under a token of its own like any message. */
    suspend fun probe(probe: Probe) {
        send("probes") { signProbe(it, probe) }
    }

    /** The traffic of a few cells, held a moment: the map and the arrival times ask about the same road. */
    private val moving = HashMap<String, Pair<Long, List<Congestion>>>()

    /** The traffic in these cells, as many at a time as a node takes; the most is a route across a continent. */
    suspend fun traffic(cells: Collection<String>): List<Congestion> = cells.sorted().chunked(19).take(20).flatMap {
        val key = it.joinToString(",")
        val now = SystemClock.elapsedRealtime()
        synchronized(moving) { moving[key]?.takeIf { (at, _) -> now - at < 20_000 }?.second } ?: run {
            val answer = nodes.ask("GET", "/v1/traffic?c=$key")
            check(answer.status == 200) { "node said ${answer.status}" }
            parseTraffic(answer.body.decodeToString()).also { found ->
                synchronized(moving) {
                    if (moving.size > 100) moving.clear()
                    moving[key] = now to found
                }
            }
        }
    }

    suspend fun vote(id: String, kind: String, stillThere: Boolean, day: Long?) {
        if (settled(id)) return
        send("votes", day) { signVote(it, Vote(id, stillThere, seconds())) }
        add("settled", id)
        if (stillThere) watch(id, kind, mine = false)
    }

    /** Tells that this phone went by an unconfirmed report without answering. Sent only if the driver asked for it. */
    suspend fun passed(id: String, day: Long?) {
        if (settled(id)) return
        send("votes", day) { signVote(it, Vote(id, false, seconds(), passed = true)) }
        add("settled", id)
    }

    private fun watched() = prefs.getStringSet("thanks", emptySet())!!.map(Watched::read)

    private fun saveWatched(all: List<Watched>) {
        val now = System.currentTimeMillis()
        prefs.edit().putStringSet("thanks", all.filter { it.until > now }.map { "$it" }.toSet()).apply()
    }

    private fun watch(id: String, kind: String, mine: Boolean) {
        val now = System.currentTimeMillis()
        // One's own like is already counted, and is nothing to be thanked for.
        saveWatched(watched() + Watched(id, kind, mine, if (mine) 0 else 1, 0, now + 4 * 3_600_000L).later(now))
    }

    /** New likes on what is due to be asked about, if there are any. Cheap to call often. */
    suspend fun thanks(): Thanks? {
        val now = System.currentTimeMillis()
        var found: Thanks? = null
        for (due in watched().filter { it.next <= now && it.until > now }) {
            // Put off before asking, so that a second call meanwhile does not ask too.
            saveWatched(watched().map { if (it.id == due.id) it.later(now) else it })
            try {
                val answer = nodes.ask("GET", "/v1/thanks/${due.id}")
                if (answer.status != 200) continue
                val told = JSONObject(answer.body.decodeToString())
                val likes = told.getInt("likes")
                val new = likes - due.seen
                if (new > 0) {
                    val one = if (due.mine) Thanks(mine = new, kind = due.kind) else Thanks(liked = new, kind = due.kind)
                    found = found?.plus(one) ?: one
                    // Counted with the trip on which it was reported or liked: watched for four hours from then.
                    events.add(if (due.mine) THANKED else HELPED, due.until - 4 * 3_600_000L, new)
                }
                saveWatched(
                    watched().mapNotNull {
                        if (it.id != due.id) it
                        // Gone from the map: nobody can like it any more.
                        else it.copy(seen = maxOf(it.seen, likes)).takeIf { _ -> told.getBoolean("live") }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "no word on a report", failed)
            }
        }
        return found
    }
}
