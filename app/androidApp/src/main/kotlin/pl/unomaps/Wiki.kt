package pl.unomaps

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

/** What Wikipedia says of a place: a few sentences, its page to read on, and a picture where it has one. */
data class Article(val extract: String, val url: String, val picture: ImageBitmap? = null)

/** The text, the page's address and the picture's, from a page summary; null where there is nothing to read. */
fun parseArticle(json: String): Triple<String, String, String?>? {
    val page = JSONObject(json)
    val extract = page.optString("extract").trim()
    val url = page.optJSONObject("content_urls")?.optJSONObject("mobile")?.optString("page").orEmpty()
    if (extract.isEmpty() || !url.startsWith("https://")) return null
    val picture = page.optJSONObject("thumbnail")?.optString("source")?.takeIf { it.startsWith("https://") }
    return Triple(extract, url, picture)
}

/**
 * The article OpenStreetMap links the place to, `pl:Title`, in the reader's language where it has one. Only ever
 * through a node: what is being looked at is not told to Wikipedia from the phone's own address.
 */
suspend fun article(page: String, language: String): Article? = try {
    val answer = Backend.ask("/v1/wiki?lang=$language&page=${Uri.encode(page)}") { throw IOException("no node has it") }
    parseArticle(answer)?.let { (extract, url, picture) -> Article(extract, url, picture?.let { pictured(it) }) }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Log.w("unoMaps", "no article", error)
    null
}

/** A photo of a place from Wikimedia Commons, whose licence asks for its author to be named and its page linked. */
data class Photo(val image: ImageBitmap, val credit: String, val page: String)

/**
 * The photo OpenStreetMap links the place to, by its name on Commons or by the place's Wikidata item, best first.
 * Pictures kept anywhere else are left out: nothing says they may be shown.
 */
fun photosOf(extras: Map<String, String>): List<String> = listOfNotNull(
    extras["wikimedia_commons"]?.let(::commonsFile),
    extras["image"]?.let(::commonsFile),
    extras["wikidata"]?.substringBefore(';')?.trim()?.takeIf { Regex("Q[0-9]{1,12}").matches(it) },
).distinct()

private val COMMONS_PAGE = Regex("https?://commons\\.(?:m\\.)?wikimedia\\.org/wiki/([^?#]+)")
private val COMMONS_FILE = Regex("https?://upload\\.wikimedia\\.org/wikipedia/commons/(?:thumb/)?[0-9a-f]/[0-9a-f]{2}/([^/?#]+).*")

/** `File:Name.jpg` from that or from an address on Commons; null for a category or another site. */
private fun commonsFile(value: String): String? {
    val direct = COMMONS_FILE.matchEntire(value)?.let { "File:" + percentDecoded(it.groupValues[1]) }
    val name = direct ?: COMMONS_PAGE.find(value)?.let { percentDecoded(it.groupValues[1]) } ?: value
    return name.replace('_', ' ').takeIf { it.startsWith("File:") && it.length > 5 && '|' !in it && ';' !in it }
}

// A plus is a plus in a path, not a space.
private fun percentDecoded(path: String): String =
    runCatching { java.net.URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrDefault(path)

/** The picture's address, its credit and its page; null without a licence to show it by. */
fun parsePhoto(json: String): Triple<String, String, String>? {
    val photo = JSONObject(json)
    val licence = photo.optString("licence").ifEmpty { return null }
    val url = photo.optString("url").takeIf { it.startsWith("https://") } ?: return null
    val page = photo.optString("page").takeIf { it.startsWith("https://") } ?: return null
    val author = if (photo.isNull("author")) "" else photo.optString("author")
    return Triple(url, listOf(author, licence).filter(String::isNotEmpty).joinToString(" · "), page)
}

/** The first photo to be had; through a node only, as with the article. */
suspend fun photo(place: Place): Photo? {
    for (of in photosOf(place.extras)) {
        val answer = try {
            Backend.ask("/v1/photo?of=${Uri.encode(of)}") { throw IOException("no node has it") }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("unoMaps", "no photo", error)
            continue
        }
        val (url, credit, page) = parsePhoto(answer) ?: continue
        pictured(url)?.let { return Photo(it, credit, page) }
    }
    return null
}

/** The article is worth showing without its picture, so a failure here is no more than that. */
private suspend fun pictured(url: String): ImageBitmap? = try {
    val answer = Backend.fetch("/v1/wiki/picture?url=${Uri.encode(url)}")
    if (answer.status != 200) null
    else withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(answer.body, 0, answer.body.size)?.asImageBitmap() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Log.w("unoMaps", "no picture", error)
    null
}
