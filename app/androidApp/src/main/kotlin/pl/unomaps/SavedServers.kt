package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject

/*
 * The servers a driver has added, to switch between. The one in use is what stands in `ownNodes` and `ownIssuers`,
 * which everything else reads; none there means the built-in ones.
 */

/** A server as the driver keeps it. Each of the two may be several addresses, by comma or line, tried in turn. */
data class SavedServer(val name: String, val nodes: String, val issuers: String)

/** The protocol this app speaks, as `API` in server/relay. */
const val SERVER_API = 1

fun savedToJson(servers: List<SavedServer>): String = JSONArray().apply {
    servers.forEach { put(JSONObject().put("name", it.name).put("nodes", it.nodes).put("issuers", it.issuers)) }
}.toString()

/** What cannot be read is left out. */
fun savedFromJson(json: String): List<SavedServer> {
    val list = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
    return (0 until list.length()).mapNotNull { i ->
        val entry = list.optJSONObject(i) ?: return@mapNotNull null
        SavedServer(entry.optString("name"), entry.optString("nodes"), entry.optString("issuers"))
            .takeIf { it.nodes.isNotBlank() || it.issuers.isNotBlank() }
    }
}

private fun SavedServer.isAt(nodes: String, issuers: String) =
    addresses(this.nodes, "") == addresses(nodes, "") && addresses(this.issuers, "") == addresses(issuers, "")

/** Which of these is in use; null for the built-in ones. */
fun inUse(servers: List<SavedServer>, nodes: String, issuers: String): SavedServer? =
    if (nodes.isBlank() && issuers.isBlank()) null else servers.firstOrNull { it.isAt(nodes, issuers) }

/** The saved ones, and the one in use if it is not among them: typed in before there was a list, or restored. */
fun withInUse(saved: List<SavedServer>, nodes: String, issuers: String): List<SavedServer> =
    if (nodes.isBlank() && issuers.isBlank() || inUse(saved, nodes, issuers) != null) saved
    else saved + SavedServer("", nodes, issuers)

/** Whether a server and this app go together. */
enum class Fit {
    Same, ServerOlder, AppOlder,
    /** A server from before there was anything to say it by. */
    Unsaid,
}

fun fit(api: Int?): Fit = when {
    api == null -> Fit.Unsaid
    api < SERVER_API -> Fit.ServerOlder
    api > SERVER_API -> Fit.AppOlder
    else -> Fit.Same
}
