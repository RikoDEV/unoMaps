package pl.unomaps

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import org.json.JSONObject

/*
 * Other servers than the built-in ones. Nothing finds them by itself: a driver takes one from a list its publisher
 * signed, or from a link somebody gave them, and is asked before it is used.
 */

/** A node and the issuer whose tokens it is to take, offered together. The words are whoever offers them. */
data class ServerPair(
    val node: String, val issuer: String, val name: String = "", val region: String = "", val contact: String = "",
)

private val pin = Regex("[0-9a-fA-F]{64}")

/**
 * An address fit to be saved from somebody else's words: one address and no more, over TLS, and through a relay only
 * with the server's key pinned. `development` also takes plain HTTP and relays without a pin, as such a build does.
 */
fun acceptableAddress(address: String, development: Boolean): Boolean {
    // A comma or a new line would slip a second address into the list.
    if (address.length > 300 || address.any { it == ',' || it.isWhitespace() || it.isISOControl() }) return false
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    if (uri.scheme != "https" && !(development && uri.scheme == "http")) return false
    if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || uri.rawQuery != null) return false
    val key = uri.rawFragment
    if (key != null && !pin.matches(key)) return false
    return development || key != null || uri.path.orEmpty().trimEnd('/').endsWith("/ohttp")
}

private fun label(text: String) = text.filterNot { it.isISOControl() }.trim().take(80)

private fun pairOf(node: String, issuer: String, name: String, region: String, contact: String, development: Boolean) =
    if (acceptableAddress(node, development) && acceptableAddress(issuer, development)) {
        ServerPair(node, issuer, label(name), label(region), label(contact))
    } else {
        null
    }

/** What `unomaps://server?node=…&issuer=…` offers, or null if it is not such a link. */
fun serverLink(link: String, development: Boolean): ServerPair? {
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    if (uri.scheme != "unomaps" || uri.host != "server") return null
    val asked = uri.rawQuery.orEmpty().split('&').mapNotNull { part ->
        val value = runCatching { URLDecoder.decode(part.substringAfter('=', ""), "UTF-8") }.getOrNull()
        value?.let { part.substringBefore('=') to it }
    }.toMap()
    return pairOf(
        asked["node"].orEmpty(), asked["issuer"].orEmpty(), asked["name"].orEmpty(), "", "", development,
    )
}

fun linkTo(node: String, issuer: String): String =
    "unomaps://server?node=${URLEncoder.encode(node, "UTF-8")}&issuer=${URLEncoder.encode(issuer, "UTF-8")}"

/** A published list, once its signature has been checked. */
class ServerList(val updated: Long, val servers: List<ServerPair>)

/** Entries that are not fit to be saved are left out. */
fun parseServerList(json: String, development: Boolean): ServerList {
    val list = JSONObject(json)
    val entries = list.getJSONArray("servers")
    val servers = (0 until minOf(entries.length(), 50)).mapNotNull { i ->
        val entry = entries.optJSONObject(i) ?: return@mapNotNull null
        pairOf(
            entry.optString("node"), entry.optString("issuer"), entry.optString("name"), entry.optString("region"),
            entry.optString("contact"), development,
        )
    }
    return ServerList(list.getLong("updated"), servers)
}

/** Whether a node takes an issuer's tokens. */
enum class Takes {
    Yes, No,
    /** One of them did not answer, or the node is too old to say. */
    Unknown,
}

/** `trusted` is what the node says it takes, `published` the names of the issuer's keys; null for no answer. */
fun takes(trusted: Collection<String>?, published: Collection<String>?): Takes = when {
    trusted == null || published.isNullOrEmpty() -> Takes.Unknown
    // Today's keys are enough: a node may not have heard of tomorrow's.
    published.any { it in trusted } -> Takes.Yes
    else -> Takes.No
}
