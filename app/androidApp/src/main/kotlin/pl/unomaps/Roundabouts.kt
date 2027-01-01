package pl.unomaps

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/*
 * Valhalla counts every road a car may leave a roundabout by, the ways into car parks and yards too, so its "fourth
 * exit" is often the second one a driver sees. Here those are taken out of its count.
 */

/** The router's own words for an exit number, in the language it was asked in: see the string resources. */
data class ExitWords(val ordinals: List<String>, val phrase: String, val then: String)

private fun JSONArray?.each() = (0 until (this?.length() ?: 0)).map { this!!.getJSONObject(it) }

/** The router's question about the roads that join a stretch of a roundabout. */
fun armsRequest(arc: List<Point>): String = JSONObject()
    .put("shape", JSONArray(arc.map { JSONObject().put("lat", it.lat).put("lon", it.lon) }))
    .put("shape_match", "edge_walk")
    .put("costing", "auto")
    .put(
        "filters",
        JSONObject().put("action", "include").put(
            "attributes",
            JSONArray(listOf("road_class", "driveability").map { "node.intersecting_edge.$it" }),
        ),
    )
    .toString()

/**
 * How many of the roads passed on the way round are counted by the router and not by a driver: service roads that run
 * both ways. A one-way one is half of a divided arm, as a large car park has, and stays counted.
 */
fun minorArms(answer: String): Int {
    // The last edge ends where the route leaves: that junction is the exit itself.
    val edges = JSONObject(answer).getJSONArray("edges").each().dropLast(1)
    return edges.sumOf { edge ->
        edge.optJSONObject("end_node")?.optJSONArray("intersecting_edges").each().count {
            it.optString("road_class") == "service_other" && it.optString("driveability") == "both"
        }
    }
}

/**
 * The route answer with its exit numbers put right, as a number and in the sentences. `ask` puts a question to the
 * router; a roundabout it says nothing about in time keeps the number it had.
 */
suspend fun countExits(answer: String, words: ExitWords, ask: suspend (String) -> String): String {
    val root = try {
        JSONObject(answer)
    } catch (broken: JSONException) {
        return answer
    }
    val legs = root.optJSONArray("routes").each().flatMap { it.optJSONArray("legs").each() }.map { it.optJSONArray("steps").each() }
    // The first exit cannot be anything less.
    val arcs = legs.flatten().filter { it.optJSONObject("maneuver")?.optInt("exit") ?: 0 > 1 }
        .mapTo(LinkedHashSet()) { it.optString("geometry") }
    if (arcs.isEmpty()) return answer
    val less = HashMap<String, Int>()
    val turns = Semaphore(6)
    withTimeoutOrNull(3_000) {
        coroutineScope {
            arcs.map { arc ->
                async {
                    turns.withPermit {
                        try {
                            val found = minorArms(ask(armsRequest(decodePolyline(arc))))
                            synchronized(less) { less[arc] = found }
                        } catch (failed: java.io.IOException) {
                            // The router's number stands.
                        } catch (broken: JSONException) {
                            // The same.
                        }
                    }
                }
            }.awaitAll()
        }
    }
    var changed = false
    for (steps in legs) steps.forEachIndexed { i, step ->
        val manoeuvre = step.optJSONObject("maneuver") ?: return@forEachIndexed
        val said = manoeuvre.optInt("exit")
        val fewer = synchronized(less) { less[step.optString("geometry")] } ?: 0
        val right = (said - fewer).coerceAtLeast(1)
        if (right >= said) return@forEachIndexed
        changed = true
        manoeuvre.put("exit", right)
        val old = words.ordinals.getOrNull(said - 1) ?: return@forEachIndexed
        val from = words.phrase.format(old)
        val to = words.phrase.format(words.ordinals[right - 1])
        manoeuvre.reword("instruction", from, to)
        // The step before announces the roundabout; the one before that may name it after "then".
        steps.getOrNull(i - 1)?.let { announce(it, from, to, after = null) }
        steps.getOrNull(i - 2)?.let { announce(it, from, to, after = words.then) }
    }
    return if (changed) root.toString() else answer
}

private fun announce(step: JSONObject, from: String, to: String, after: String?) {
    step.optJSONArray("voiceInstructions").each().forEach {
        it.reword("announcement", from, to, after)
        it.reword("ssmlAnnouncement", from, to, after)
    }
    step.optJSONArray("bannerInstructions").each().forEach { banner ->
        listOf("primary", "secondary", "sub").mapNotNull(banner::optJSONObject).forEach { part ->
            part.reword("text", from, to, after)
            part.optJSONArray("components").each().forEach { it.reword("text", from, to, after) }
        }
    }
}

/** Replaces the first `from` in a text field, or the first one past the word `after`. */
private fun JSONObject.reword(key: String, from: String, to: String, after: String? = null) {
    val text = optString(key)
    val start = if (after == null) 0 else text.indexOf(after).takeIf { it >= 0 } ?: return
    val at = text.indexOf(from, start)
    if (at >= 0) put(key, text.replaceRange(at, at + from.length, to))
}
