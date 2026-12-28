package pl.unomaps

import android.content.Context
import android.util.Log
import java.io.IOException
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import uniffi.unomaps_core.Sealed
import uniffi.unomaps_core.keyFingerprint

class Answer(val status: Int, val body: ByteArray)

/**
 * One or more servers that do the same job, spoken to in Oblivious HTTP: each request is sealed for the server, so a
 * relay in the address can carry it without reading it. An address is a gateway (`http://node:8787/ohttp`) or a
 * relay's path to one (`http://relay:8790/node`); `#` and a key fingerprint after it pins the server's key.
 * If one does not answer, the next is used.
 */
class Servers(
    /** Whether these are the nodes, whose silence the driver is told of. */
    private val nodes: Boolean = false,
    private val addresses: () -> List<String>,
) {
    // Made when first used, off the main thread: setting up TLS takes a while.
    private val client by lazy { OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build() }
    // A long route takes a routing server, and then a phone line, a while.
    private val patient by lazy { client.newBuilder().callTimeout(25, TimeUnit.SECONDS).build() }
    private val keys = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    @Volatile private var preferred = 0

    private fun key(address: String): ByteArray = keys[address] ?: run {
        val url = address.substringBefore('#')
        val pin = address.substringAfter('#', "")
        // A relay's path to a server, unlike the server itself, could pass its own key off as the server's.
        if (pin.isEmpty() && !BuildConfig.DEBUG && !url.trimEnd('/').endsWith("/ohttp")) {
            throw IOException("a relay needs the server's key pinned: add # and its fingerprint")
        }
        val key = client.newCall(Request.Builder().url("$url/keys").build()).execute().use {
            if (!it.isSuccessful) throw IOException("no key: ${it.code}")
            it.body.bytes()
        }
        if (pin.isNotEmpty() && keyFingerprint(key) != pin.lowercase()) throw IOException("not the pinned key")
        keys[address] = key
        key
    }

    private fun send(address: String, method: String, path: String, type: String, body: ByteArray, slow: Boolean): Answer {
        Sealed(key(address), method, path, type, body).use { sealed ->
            val request = Request.Builder().url(address.substringBefore('#'))
                .post(sealed.request().toRequestBody("message/ohttp-req".toMediaType()))
                .build()
            (if (slow) patient else client).newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("gateway: ${response.code}")
                val opened = sealed.open(response.body.bytes())
                return Answer(opened.status.toInt(), opened.body)
            }
        }
    }

    suspend fun ask(
        method: String, path: String, type: String = "", body: ByteArray = ByteArray(0), slow: Boolean = false,
    ): Answer =
        withContext(Dispatchers.IO) {
            val all = addresses()
            var failure: Exception = IOException("no server set")
            // Not every operator offers everything.
            var unoffered: Answer? = null
            for (i in all.indices) {
                val index = (preferred + i) % all.size
                try {
                    val answer = send(all[index], method, path, type, body, slow)
                    // 501 says this one does not do that, and 404 for charging that it is too old to; another may.
                    if (answer.status == 501 || answer.status == 404 && path.startsWith("/v1/charging")) {
                        unoffered = answer
                        continue
                    }
                    preferred = index
                    if (nodes) Connection.answered()
                    return@withContext answer
                } catch (failed: Exception) {
                    // Perhaps the server has a new key.
                    keys.remove(all[index])
                    failure = failed
                }
            }
            if (nodes) if (unoffered != null) Connection.answered() else Connection.missed()
            unoffered ?: throw failure
        }
}

/**
 * Routing, map matching, search and nearby places, asked of a node: sealed, and through a relay if one is set, so
 * that neither the node nor the service behind it learns both who asks and what.
 */
object Backend {
    private var nodes: Servers? = null

    fun init(context: Context) {
        val prefs = context.getSharedPreferences("community", Context.MODE_PRIVATE)
        nodes = Servers(nodes = true) { addresses(prefs.getString("nodes", null), BuildConfig.NODE_URL) }
    }

    /**
     * The answer to `path`, sent `body` if there is one; one had lately is given again without asking anybody. In a
     * debug build a node that cannot help is passed over and the service asked `direct`, so that the app can be worked
     * on without one; a released app never does that. What a router is asked, the phone answers itself where it holds
     * the country around, unless `server` says to ask one all the same, and also when nobody else does.
     */
    suspend fun ask(
        path: String,
        body: String? = null,
        type: String = "application/json",
        /** Told whether the phone itself answered. */
        byPhone: (Boolean) -> Unit = {},
        server: Boolean = false,
        /** The answer is soon worth nothing: a silent server is given up on early. */
        soon: Boolean = false,
        direct: suspend () -> String,
    ): String {
        val held = !server && body != null && LocalRouter.covers(path, body)
        if (held) try {
            return LocalRouter.answer(path, body).also { byPhone(true) }
        } catch (unanswered: IOException) {
            Log.w("unoMaps", "the phone could not answer, so the server is asked", unanswered)
        }
        val cache = Answers.kept
        val (kind, fresh) = freshFor(path) ?: return asked(path, body, type, byPhone, !held, soon, direct)
        if (cache == null) return asked(path, body, type, byPhone, !held, soon, direct)
        // The map database running out of time comes back as success with a part of the answer, which is not kept.
        return cache.get(kind, "$path\n${body.orEmpty()}", fresh, keep = { "runtime error" !in it.decodeToString() }) {
            asked(path, body, type, byPhone, !held, soon, direct).toByteArray()
        }.decodeToString()
    }

    private suspend fun asked(
        path: String, body: String?, type: String, byPhone: (Boolean) -> Unit,
        /** Whether the phone is still to be asked if nobody else answers. */
        phone: Boolean, soon: Boolean, direct: suspend () -> String,
    ): String =
        try {
            val answer = nodes!!.ask(
                if (body == null) "GET" else "POST", path, if (body == null) "" else type,
                body?.toByteArray() ?: ByteArray(0), slow = !soon,
            )
            if (answer.status != 200) throw IOException("node said ${answer.status}")
            answer.body.decodeToString().also { byPhone(false) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            try {
                if (BuildConfig.DEBUG) direct().also { byPhone(false) } else throw IOException("no answer from a node", failed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unanswered: Exception) {
                if (!phone || body == null || path != "/v1/route" && path != "/v1/match") throw unanswered
                LocalRouter.answer(path, body).also { byPhone(true) }
            }
        }

    /** Asks for nothing much, to learn whether a node answers: `Connection` hears of it. */
    suspend fun greet() {
        try {
            nodes!!.ask("GET", "/v1/contact")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            Log.w("unoMaps", "no node answers", failed)
        }
    }

    /** The status and bytes of a node's answer, for what is not text. */
    suspend fun fetch(path: String): Answer {
        val cache = Answers.kept
        val (kind, fresh) = freshFor(path) ?: return nodes!!.ask("GET", path, "", ByteArray(0), slow = true)
        if (cache == null) return nodes!!.ask("GET", path, "", ByteArray(0), slow = true)
        val body = cache.get(kind, path, fresh) {
            val answer = nodes!!.ask("GET", path, "", ByteArray(0), slow = true)
            if (answer.status != 200) throw IOException("node said ${answer.status}")
            answer.body
        }
        return Answer(200, body)
    }
}
