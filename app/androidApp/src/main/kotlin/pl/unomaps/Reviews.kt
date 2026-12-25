package pl.unomaps

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.cos
import kotlin.math.roundToInt

/*
 * Reviews of places from Mangrove (https://mangrove.reviews, standard at https://open-reviews.net/standard): signed
 * tokens anyone may publish and anyone may read, under CC BY 4.0. They are read by area, so that neither the node nor
 * Mangrove is told which place is being looked at, and each place's review is signed with a key of its own, so that
 * one person's reviews cannot be put together into where they have been.
 */

/** The longest opinion the standard allows, and the longest name to sign it with. */
const val LONGEST_OPINION = 1000
const val LONGEST_NICKNAME = 50

/** How far from a place a review of its name may stand, and the most a review's own vagueness adds to that. */
private const val NEAR_METRES = 50.0
private const val VAGUEST_METRES = 200.0
/** Given with our own reviews: the radius, in metres, of what is meant. */
private const val OUR_RADIUS = 30
/** The key that reviews the writer wants known as theirs are all signed with. */
private const val SHARED_KEY = "review-me"

data class Review(
    val signature: String,
    /** 1 to 5; null where only words were left. */
    val stars: Int?,
    val opinion: String,
    val nickname: String?,
    /** Unix seconds. */
    val at: Long,
    val place: String,
    val point: Point,
    val uncertainty: Double,
)

/** The stars of a set of reviews: their mean and how many gave one. */
data class Score(val mean: Double, val count: Int)

fun score(reviews: List<Review>): Score? {
    val given = reviews.mapNotNull { it.stars }
    return if (given.isEmpty()) null else Score(given.average(), given.size)
}

/** Stars on Mangrove's scale of 0 to 100: one star is 0 and five are 100. */
fun rating(stars: Int) = (stars.coerceIn(1, 5) - 1) * 25

fun stars(rating: Int) = 1 + (rating / 25.0).roundToInt()

/** Somewhere a person can have been a customer or a visitor: not a street, a town or a bare point. */
fun reviewable(place: Place): Boolean =
    place.name.isNotBlank() && place.kind?.substringBefore('=') in
        setOf("amenity", "shop", "tourism", "leisure", "office", "craft", "historic", "healthcare")

/** Names compared as Mangrove compares them: without case, accents or punctuation. */
internal fun plain(name: String) = Normalizer.normalize(name.lowercase(Locale.ROOT).replace('ł', 'l'), Normalizer.Form.NFD)
    .filter(Char::isLetterOrDigit)

fun about(review: Review, place: Place): Boolean =
    plain(review.place) == plain(place.name) &&
        distanceMetres(review.point, place.point) <= NEAR_METRES + review.uncertainty.coerceAtMost(VAGUEST_METRES)

/** `geo:52.1,21.0?q=Name&u=30`: how a place is named in a review. */
fun geoSubject(name: String, point: Point): String {
    val encoded = URLEncoder.encode(name.take(100), "UTF-8").replace("+", "%20")
    return "geo:%.7f,%.7f?q=%s&u=%d".format(Locale.ROOT, point.lat, point.lon, encoded, OUR_RADIUS)
}

/** The name and point in a geo subject; null for anything else, or with no name. */
private fun placeOf(subject: String): Triple<String, Point, Double>? {
    if (!subject.startsWith("geo:")) return null
    val at = subject.removePrefix("geo:").substringBefore('?').split(',')
    val lat = at.getOrNull(0)?.toDoubleOrNull() ?: return null
    val lon = at.getOrNull(1)?.toDoubleOrNull() ?: return null
    val asked = subject.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
    val name = asked["q"]?.takeIf { it.isNotEmpty() } ?: return null
    val written = try {
        URLDecoder.decode(name.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        name
    }
    return Triple(written, Point(lat, lon), asked["u"]?.toDoubleOrNull() ?: 0.0)
}

/** The API's answer, newest first. What anyone may write is cut to the lengths the standard allows. */
fun parseReviews(json: String): List<Review> {
    val list = JSONObject(json).getJSONArray("reviews")
    return (0 until list.length()).mapNotNull { i ->
        val entry = list.getJSONObject(i)
        val payload = entry.getJSONObject("payload")
        // A report or a removal is not a review.
        if (payload.optString("action") !in setOf("", "edit")) return@mapNotNull null
        // An edit names the review it replaces; the place is in what the server says of the original.
        val subject = entry.optString("original_sub").takeIf { it.startsWith("geo:") } ?: payload.optString("sub")
        val (name, point, uncertainty) = placeOf(subject) ?: return@mapNotNull null
        val stars = if (payload.has("rating")) payload.optInt("rating", -1).takeIf { it in 0..100 }?.let(::stars) else null
        val opinion = payload.optString("opinion").take(LONGEST_OPINION)
        if (stars == null && opinion.isBlank()) return@mapNotNull null
        Review(
            entry.getString("signature"), stars, opinion,
            payload.optJSONObject("metadata")?.optString("nickname")?.take(LONGEST_NICKNAME)?.takeIf { it.isNotBlank() },
            payload.optLong("iat"), name, point, uncertainty,
        )
    }.sortedByDescending { it.at }
}

private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/** 32 bytes of an unsigned number, however many the number needs or has spare. */
private fun fixed(bytes: ByteArray): ByteArray {
    val trimmed = bytes.dropWhile { it == 0.toByte() }.toByteArray()
    return ByteArray(32 - trimmed.size) + trimmed
}

/** A signature as JWS wants it, the two numbers side by side, from the DER that Java signs in. */
private fun sideBySide(der: ByteArray): ByteArray {
    // SEQUENCE, length, INTEGER, length, r, INTEGER, length, s: all lengths are under 128 for this curve.
    val first = der[3].toInt()
    val r = der.copyOfRange(4, 4 + first)
    val s = der.copyOfRange(6 + first, 6 + first + der[5 + first].toInt())
    return fixed(r) + fixed(s)
}

/** The payload signed with ES256, carrying its public key both ways the standard asks for. */
fun reviewToken(keys: KeyPair, payload: JSONObject): String {
    val public = keys.public as ECPublicKey
    val pem = "-----BEGIN PUBLIC KEY-----" + Base64.getEncoder().encodeToString(public.encoded) + "-----END PUBLIC KEY-----"
    val jwk = JSONObject().put("crv", "P-256").put("kty", "EC").put("key_ops", JSONArray(listOf("verify")))
        .put("x", base64(fixed(public.w.affineX.toByteArray())))
        .put("y", base64(fixed(public.w.affineY.toByteArray())))
    val header = JSONObject().put("alg", "ES256").put("typ", "JWT").put("kid", pem).put("jwk", jwk.toString())
    val body = base64(header.toString().toByteArray()) + "." + base64(payload.toString().toByteArray())
    val signature = Signature.getInstance("SHA256withECDSA").run {
        initSign(keys.private)
        update(body.toByteArray())
        sign()
    }
    return body + "." + base64(sideBySide(signature))
}

/** A review written on this phone, with the name of the key that can change or remove it. */
data class OwnReview(val key: String, val review: Review)

/** Reviews of places, as far as they have been asked for, and the ones written here. */
class Reviews(context: Context) {
    private val prefs = context.getSharedPreferences("reviews", Context.MODE_PRIVATE)

    var fetched by mutableStateOf<List<Review>>(emptyList())
        private set
    var own by mutableStateOf(loadOwn())
        private set
    private var reported by mutableStateOf(prefs.getStringSet("reported", emptySet())!!.toSet())
    var publishing by mutableStateOf(false)
        private set
    /** Whether the next review is to be tied to the others, as last chosen; and the name those are signed with. */
    var linked by mutableStateOf(prefs.getBoolean("linked", false))
        private set
    var linkedName by mutableStateOf(prefs.getString("name", "").orEmpty())
        private set

    /** The reviews of this place to show, newest first, with the one written here ahead of them. */
    fun of(place: Place): List<Review> {
        val mine = own(place)?.review
        val others = fetched.filter { about(it, place) && it.signature != mine?.signature && it.signature !in reported }
        return listOfNotNull(mine) + others
    }

    fun own(place: Place): OwnReview? = own.firstOrNull { about(it.review, place) }

    /** Fetches what has been written around these points: one small area, the one around the first. */
    suspend fun load(points: List<Point>) {
        val first = points.firstOrNull() ?: return
        val near = points.filter { kotlin.math.abs(it.lat - first.lat) < 0.1 && kotlin.math.abs(it.lon - first.lon) < 0.1 }
        val margin = 0.003
        val east = margin / cos(Math.toRadians(first.lat)).coerceAtLeast(0.1)
        // Rounded, so that the area says no more about where the places in it stand than it must.
        val area = "%.3f,%.3f,%.3f,%.3f".format(
            Locale.ROOT, near.minOf { it.lon } - east, near.minOf { it.lat } - margin,
            near.maxOf { it.lon } + east, near.maxOf { it.lat } + margin,
        )
        try {
            val answer = Backend.ask("/v1/reviews?bbox=$area") {
                http("$SERVICE/reviews?bbox=$area&latest_edits_only=true&limit=1000")
            }
            val found = withContext(Dispatchers.Default) { parseReviews(answer) }
            val seen = found.mapTo(HashSet()) { it.signature }
            fetched = found + fetched.filterNot { it.signature in seen }.take(KEPT)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("unoMaps", "no reviews", error)
        }
    }

    /**
     * Publishes a review of `place`, or the new form of the one written before, which keeps its key. A new one is signed
     * with the key shared by all linked reviews if `link`, else with one of its own. False if it did not get through.
     */
    suspend fun publish(place: Place, stars: Int, opinion: String, nickname: String, link: Boolean): Boolean {
        val before = own(place)
        val alias = before?.key ?: if (link) SHARED_KEY else "review-${UUID.randomUUID()}"
        val now = System.currentTimeMillis() / 1000
        val words = opinion.trim().take(LONGEST_OPINION)
        val name = nickname.trim().take(LONGEST_NICKNAME)
        val payload = JSONObject().put("iat", now).put("rating", rating(stars))
        if (before == null) {
            payload.put("sub", geoSubject(place.name, place.point))
        } else {
            payload.put("sub", "urn:maresi:${before.review.signature}").put("action", "edit")
        }
        if (words.isNotEmpty()) payload.put("opinion", words)
        if (name.isNotEmpty()) payload.put("metadata", JSONObject().put("nickname", name))
        val token = send(alias, payload) ?: return false
        // A change keeps the first signature: it is what later changes and a removal have to name.
        val signature = before?.review?.signature ?: token.substringAfterLast('.')
        val written = Review(
            signature, stars, words, name.ifEmpty { null }, now,
            before?.review?.place ?: place.name, before?.review?.point ?: place.point, OUR_RADIUS.toDouble(),
        )
        // Many places share the linked key: only what was written of this one is replaced.
        keep(own.filterNot { it.review.signature == signature } + OwnReview(alias, written))
        if (before == null) {
            linked = link
            prefs.edit().putBoolean("linked", link).apply()
        }
        if (alias == SHARED_KEY) {
            linkedName = name
            prefs.edit().putString("name", name).apply()
        }
        return true
    }

    /** Asks for our review to be removed everywhere it can be; copies others have made stay theirs. */
    suspend fun delete(mine: OwnReview): Boolean {
        val payload = JSONObject().put("iat", System.currentTimeMillis() / 1000)
            .put("sub", "urn:maresi:${mine.review.signature}").put("action", "delete")
        send(mine.key, payload) ?: return false
        keep(own - mine)
        fetched = fetched.filterNot { it.signature == mine.review.signature }
        // The linked key stays: it is who the writer is in their other reviews, and in those to come.
        if (mine.key != SHARED_KEY) withContext(Dispatchers.IO) { runCatching { keyStore().deleteEntry(mine.key) } }
        return true
    }

    /** Tells Mangrove a review is abusive, and hides it on this phone whether or not that gets through. */
    suspend fun report(review: Review) {
        reported = reported + review.signature
        prefs.edit().putStringSet("reported", reported).apply()
        val payload = JSONObject().put("iat", System.currentTimeMillis() / 1000)
            .put("sub", "urn:maresi:${review.signature}").put("action", "report_abuse")
            .put("opinion", "Reported as abusive by a reader")
        // A key used once: reports are not to be tied to each other either.
        send(null, payload)
    }

    /** The token sent, signed with the key of that name, or with a throwaway one; null if nobody took it. */
    private suspend fun send(alias: String?, payload: JSONObject): String? {
        publishing = true
        return try {
            val token = withContext(Dispatchers.IO) { reviewToken(alias?.let(::keys) ?: spareKeys(), payload) }
            // Only ever through a node: a review is not sent from the phone's own address.
            Backend.ask("/v1/reviews", token, "text/plain") { throw IOException("no node takes reviews") }
            // What was kept does not have it yet.
            Answers.forget("reviews")
            token
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("unoMaps", "review not published", error)
            null
        } finally {
            publishing = false
        }
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun keys(alias: String): KeyPair {
        val store = keyStore()
        (store.getKey(alias, null) as PrivateKey?)?.let { return KeyPair(store.getCertificate(alias).publicKey, it) }
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
            generateKeyPair()
        }
    }

    private fun spareKeys(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun keep(now: List<OwnReview>) {
        own = now
        val json = JSONArray()
        for ((key, r) in now) {
            json.put(
                JSONObject().put("key", key).put("signature", r.signature).put("stars", r.stars).put("opinion", r.opinion)
                    .put("nickname", r.nickname).put("at", r.at).put("place", r.place)
                    .put("lat", r.point.lat).put("lon", r.point.lon),
            )
        }
        prefs.edit().putString("own", json.toString()).apply()
    }

    private fun loadOwn(): List<OwnReview> {
        val json = JSONArray(prefs.getString("own", "[]"))
        return (0 until json.length()).map { i ->
            val o = json.getJSONObject(i)
            OwnReview(
                o.getString("key"),
                Review(
                    o.getString("signature"), o.getInt("stars"), o.getString("opinion"),
                    o.optString("nickname").takeIf { it.isNotEmpty() }, o.getLong("at"), o.getString("place"),
                    Point(o.getDouble("lat"), o.getDouble("lon")), OUR_RADIUS.toDouble(),
                ),
            )
        }
    }

    companion object {
        private const val SERVICE = "https://api.mangrove.reviews"
        /** Reviews of areas looked at before that are kept in memory. */
        private const val KEPT = 2000
    }
}
