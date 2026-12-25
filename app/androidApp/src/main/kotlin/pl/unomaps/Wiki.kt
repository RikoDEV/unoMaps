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
