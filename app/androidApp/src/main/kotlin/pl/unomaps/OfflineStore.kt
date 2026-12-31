package pl.unomaps

import java.io.File
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.tan
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A box on the map, in degrees. */
data class Box(val south: Double, val west: Double, val north: Double, val east: Double)

/** The most detailed zoom the map tiles go to; closer ones are drawn from these. */
const val OFFLINE_ZOOM = 14

/** The biggest area one download may be: the largest voivodeship, with some to spare. */
const val OFFLINE_TILES = 50_000

/** How many map tiles a box takes, from the whole world down to streets. */
fun tileCount(box: Box): Long = (0..OFFLINE_ZOOM).sumOf { zoom ->
    val n = 1 shl zoom
    fun x(lon: Double) = floor((lon + 180) / 360 * n).toInt().coerceIn(0, n - 1)
    fun y(lat: Double) = floor((1 - asinh(tan(lat.coerceIn(-85.0, 85.0) * PI / 180)) / PI) / 2 * n).toInt().coerceIn(0, n - 1)
    (x(box.east) - x(box.west) + 1L) * (y(box.south) - y(box.north) + 1L)
}

/** An area the driver keeps on the phone. */
data class Region(
    val id: String,
    val name: String,
    val box: Box,
    /** The map cells that cover it: what cameras and truck limits were asked for. */
    val cells: List<String>,
    /** When it was last fetched whole, in milliseconds; 0 until it has been. */
    val saved: Long = 0,
    /** What it takes on the phone, the map and the rest. */
    val bytes: Long = 0,
    /** The router's tiles it needs, by their names; none if the node hands none out. */
    val tiles: List<String> = emptyList(),
    /** Its lists of places, likewise. */
    val places: List<String> = emptyList(),
    /** What of `bytes` is the map, which the map library keeps apart. */
    val mapBytes: Long = 0,
    /** Stopped by the driver until they say to go on. */
    val paused: Boolean = false,
    /** The area this one takes the place of once it is whole. */
    val replaces: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name)
        .put("box", JSONArray(listOf(box.south, box.west, box.north, box.east)))
        .put("cells", JSONArray(cells)).put("saved", saved).put("bytes", bytes).put("tiles", JSONArray(tiles))
        .put("places", JSONArray(places)).put("mapBytes", mapBytes).put("paused", paused).putOpt("replaces", replaces)

    companion object {
        fun of(o: JSONObject): Region {
            val box = o.getJSONArray("box")
            val cells = o.getJSONArray("cells")
            val tiles = o.optJSONArray("tiles") ?: JSONArray()
            val places = o.optJSONArray("places") ?: JSONArray()
            return Region(
                o.getString("id"), o.getString("name"),
                Box(box.getDouble(0), box.getDouble(1), box.getDouble(2), box.getDouble(3)),
                List(cells.length(), cells::getString), o.optLong("saved"), o.optLong("bytes"),
                List(tiles.length(), tiles::getString),
                List(places.length(), places::getString),
                o.optLong("mapBytes"), o.optBoolean("paused"), o.optString("replaces").ifEmpty { null },
            )
        }
    }
}

/** What of the node's answers is kept in a file. */
enum class Kept { Cameras, Limits }

/** The node's files a phone keeps to manage by itself; areas share them. */
enum class Held(val folder: String, internal val pattern: Regex) {
    /** The router's tiles, named by level and number. */
    Tiles("tiles", Regex("""[012](/\d{3}){1,3}\.gph""")),

    /** Lists of places, named by their square. */
    Places("places", Regex("""\d{1,4}_\d{1,4}\.tsv\.gz""")),
}

/** The index the phone builds beside a list of places. */
fun indexFile(list: File) = File(list.parentFile, list.name.removeSuffix(".tsv.gz") + ".db")

/** A node takes this many cells in one question; answers are kept a question each. */
const val CELLS_ASKED = 19

/**
 * The downloaded areas and the road's warnings in them, as files under `dir`: a folder an area. The map itself is kept by
 * the map library. A file that cannot be read counts as not there.
 */
class OfflineStore(private val dir: File) {
    fun regions(): List<Region> = dir.listFiles().orEmpty().mapNotNull { folder ->
        readable { Region.of(JSONObject(File(folder, "region.json").readText())) }
    }.sortedBy { it.name }

    fun save(region: Region) = write(File(folder(region.id), "region.json"), region.toJson().toString())

    /** `alsoNeeded` are files that a download under way has a claim on, before its area says so. */
    fun delete(id: String, alsoNeeded: Set<String> = emptySet()) {
        folder(id).deleteRecursively()
        // The node's files are shared between areas: only what no area needs any more goes.
        val regions = regions()
        for (held in Held.entries) {
            val needed = regions.flatMapTo(HashSet(alsoNeeded)) { if (held == Held.Tiles) it.tiles else it.places }
            if (held == Held.Places) needed.toList().forEach { needed.add(indexFile(File(it)).name) }
            val root = root(held)
            root.walk().filter { it.isFile && it.relativeTo(root).invariantSeparatorsPath !in needed }.toList()
                .forEach(File::delete)
        }
    }

    /** Where one kind of the node's files lies, the tiles as the router expects them. */
    fun root(held: Held) = File(dir, held.folder)

    /** A file by its name from the node; null for a name that is not of its kind, which could lead out of the folder. */
    fun file(held: Held, name: String): File? = if (held.pattern.matches(name)) File(root(held), name) else null

    /** The build the files of a kind are from. Those of different builds do not go together. */
    fun build(held: Held): String? = readable { File(dir, "${held.folder}-build").readText().takeIf { it.isNotBlank() } }

    fun setBuild(held: Held, build: String) = write(File(dir, "${held.folder}-build"), build)

    /** The node's answer to the `n`th question about a region's cells. */
    fun keep(id: String, kept: Kept, n: Int, answer: String) {
        val text = if (kept == Kept.Cameras) camerasOnly(answer) else answer
        write(File(folder(id), "${kept.name}-$n.json"), text)
    }

    fun size(id: String): Long = folder(id).listFiles().orEmpty().sumOf { it.length() }

    /** Everything kept here, the shared files once. */
    fun size(): Long = dir.walk().filter { it.isFile }.sumOf { it.length() }

    /** The kept answers about any of these cells, and the cells they answer for. */
    private fun answers(kept: Kept, cells: Collection<String>): Pair<List<String>, Set<String>> {
        val wanted = cells.toSet()
        val texts = ArrayList<String>()
        val covered = HashSet<String>()
        for (region in regions()) {
            region.cells.chunked(CELLS_ASKED).forEachIndexed { n, asked ->
                if (asked.none(wanted::contains)) return@forEachIndexed
                readable { File(folder(region.id), "${kept.name}-$n.json").readText() }?.let {
                    texts.add(it)
                    covered.addAll(asked)
                }
            }
        }
        return texts to covered
    }

    /** The truck limits held for these cells; null unless every one of them is covered, since a gap is not a clear road. */
    fun limits(cells: Collection<String>): List<String>? {
        val (texts, covered) = answers(Kept.Limits, cells)
        return texts.takeIf { covered.containsAll(cells) }
    }

    /**
     * What the node would have said about these cells, from the areas and from its last answer: cameras and sections of
     * the downloaded areas, and the reports of the last answer that have not run out by `now`, in seconds.
     */
    fun around(cells: Collection<String>, now: Long): String {
        val cameras = LinkedHashMap<String, JSONObject>()
        val sections = LinkedHashMap<String, JSONObject>()
        val markers = JSONArray()
        fun take(answer: JSONObject) {
            answer.optJSONArray("cameras").objects().forEach { cameras[it.optString("id")] = it }
            answer.optJSONArray("sections").objects().forEach { sections[it.optString("id")] = it }
        }
        readable { JSONObject(File(dir, "last.json").readText()) }?.let { last ->
            take(last)
            last.optJSONArray("markers").objects().filter { it.optLong("expires") > now }.forEach(markers::put)
        }
        answers(Kept.Cameras, cells).first.forEach { text -> readable { JSONObject(text) }?.let(::take) }
        return JSONObject().put("markers", markers).put("cameras", JSONArray(cameras.values))
            .put("sections", JSONArray(sections.values)).toString()
    }

    /** Holds on to the node's last answer, so that a restart without signal still has it. */
    fun remember(answer: String) = write(File(dir, "last.json"), answer)

    /** The map's address the areas were downloaded from; null when there are none. */
    var pin: String?
        get() = readable { File(dir, "pin").readText().takeIf { it.isNotBlank() } }
        set(value) {
            if (value == null) File(dir, "pin").delete() else write(File(dir, "pin"), value)
        }

    private fun camerasOnly(answer: String): String {
        val all = JSONObject(answer)
        return JSONObject().put("cameras", all.optJSONArray("cameras") ?: JSONArray())
            .put("sections", all.optJSONArray("sections") ?: JSONArray()).toString()
    }

    private fun folder(id: String) = File(dir, id)

    private fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        // Written beside and moved over, so that a file is never half there.
        val new = File(file.path + ".new")
        new.writeText(text)
        if (!new.renameTo(file)) {
            file.delete()
            new.renameTo(file)
        }
    }

    private fun <T> readable(read: () -> T): T? = try {
        read()
    } catch (missing: java.io.IOException) {
        null
    } catch (broken: JSONException) {
        null
    }
}

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
