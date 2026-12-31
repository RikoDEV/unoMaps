package pl.unomaps

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.text.Normalizer
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A line of the importer's list of places. */
data class Listed(
    val name: String,
    /** The OpenStreetMap tag, such as `amenity=fuel`, or `street`; empty for a bare address. */
    val kind: String,
    val street: String,
    val number: String,
    val town: String,
    val lat: Double,
    val lon: Double,
    val hours: String = "",
    val phone: String = "",
    val website: String = "",
    val hgv: Boolean = false,
    /** `key=value` pairs parted by the unit separator; lists made before there were any have none. */
    val extras: String = "",
) {
    fun place(): Place {
        // A number with no street is the village's: never told of on its own.
        val road = street.ifEmpty { if (number.isEmpty()) "" else town }
        val where = if (road.isEmpty()) "" else listOf(road, number).filter(String::isNotEmpty).joinToString(" ")
        // A bare address is called by its street and number.
        val title = name.ifEmpty { if (kind.isEmpty()) where else "" }
        val detail = listOf(if (title == where) "" else where, if (title == town || road == town) "" else town).filter(String::isNotEmpty)
        return Place(
            title, detail.joinToString(", "), Point(lat, lon),
            hours.ifEmpty { null }, phone.ifEmpty { null }, website.ifEmpty { null }, kind,
            extras.split('\u001f').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') },
        )
    }
}

fun parseListed(line: String): Listed? {
    val f = line.split('\t')
    if (f.size != 11 && f.size != 12) return null
    return Listed(
        f[0], f[1], f[2], f[3], f[4], f[5].toDoubleOrNull() ?: return null, f[6].toDoubleOrNull() ?: return null,
        f[7], f[8], f[9], f[10] == "hgv", f.getOrElse(11) { "" },
    )
}

private val MARKS = Regex("\\p{M}+")
private val BETWEEN_WORDS = Regex("[^\\p{L}\\p{N}]+")

/** Text as it is searched: lower case and without Polish marks, so that "lodz" finds Łódź. */
fun fold(text: String): String {
    val lower = text.lowercase()
    // Most of what is indexed has no marks to take off, and that is far quicker to see than to take them off.
    if (lower.all { it.code < 128 }) return lower
    return Normalizer.normalize(lower, Normalizer.Form.NFD).replace(MARKS, "").replace('ł', 'l')
}

fun words(text: String): List<String> = fold(text).split(BETWEEN_WORDS).filter(String::isNotEmpty)

/** A tag as one word of the index: `amenity=fuel` and `amenity:fuel` alike. */
fun tagWord(tag: String) = tag.filter(Char::isLetterOrDigit).lowercase()

/**
 * Every word begun, in any order; null for a query with nothing to look for. With `wholeNumbers`, a word with a digit in
 * it must be that word: "10" is not the beginning of a house at 100.
 */
fun matching(query: String, wholeNumbers: Boolean = false): String? = words(query).takeIf { it.isNotEmpty() }
    ?.joinToString(" ") { word -> if (wholeNumbers && word.any(Char::isDigit)) "body:$word" else "body:$word*" }

/**
 * The better answers first: a town of that name, then what is called exactly that, by name or by address, then a name
 * beginning with it; among equals the nearer.
 */
fun ranked(found: List<Listed>, query: String, near: Point): List<Listed> {
    val sought = words(query)
    val asked = sought.joinToString(" ")
    return found.sortedWith(
        compareBy<Listed> {
            val name = words(it.name).joinToString(" ")
            // Every word asked for is a whole word of the address: "10" is in "10/16" and not in "100".
            val numbered = it.number.isNotEmpty() && words("${it.street} ${it.number} ${it.town}").containsAll(sought)
            when {
                name == asked && it.kind.startsWith("place=") -> 0
                name == asked -> 1
                numbered -> 1
                name.startsWith(asked) -> 2
                else -> 3
            }
        }.thenBy { distanceMetres(near, Point(it.lat, it.lon)) },
    )
}

private const val MATCHING = "id IN (SELECT docid FROM words WHERE words MATCH ?)"

/**
 * Search, nearby and the name of a spot, from the lists downloaded with the areas. Each list gets an SQLite index of its
 * own beside it. Words are matched by how they begin; nothing corrects spelling.
 */
object PlaceIndex {
    private var folder: File? = null
    private val open = HashMap<File, SQLiteDatabase>()

    fun init(folder: File) {
        this.folder = folder
    }

    @Synchronized
    fun changed() {
        open.values.forEach(SQLiteDatabase::close)
        open.clear()
    }

    private fun indexes() = folder?.listFiles().orEmpty().filter { it.name.endsWith(".db") }

    fun holdsAny() = indexes().isNotEmpty()

    /** Indexes a list, unless it has been. Takes a while. */
    fun build(list: File) {
        val made = indexFile(list)
        if (made.exists()) return
        val new = File(made.path + ".new")
        new.delete()
        SQLiteDatabase.openOrCreateDatabase(new, null).use { db ->
            // A half-made index is thrown away whole, so nothing needs to be able to undo a part of it.
            db.rawQuery("PRAGMA journal_mode = OFF", null).use { it.moveToFirst() }
            db.execSQL(
                "CREATE TABLE places(id INTEGER PRIMARY KEY, name TEXT, kind TEXT, street TEXT, number TEXT, " +
                    "town TEXT, lat REAL, lon REAL, hours TEXT, phone TEXT, website TEXT, hgv INTEGER, extras TEXT)",
            )
            db.execSQL("CREATE VIRTUAL TABLE words USING fts4(content=\"\", body, kind)")
            db.beginTransaction()
            try {
                val row = db.compileStatement("INSERT INTO places VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)")
                val indexed = db.compileStatement("INSERT INTO words(docid, body, kind) VALUES (?,?,?)")
                var id = 0L
                GZIPInputStream(list.inputStream()).bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val p = parseListed(line) ?: continue
                        row.bindLong(1, ++id)
                        listOf(p.name, p.kind, p.street, p.number, p.town).forEachIndexed { i, text -> row.bindString(2 + i, text) }
                        row.bindDouble(7, p.lat)
                        row.bindDouble(8, p.lon)
                        listOf(p.hours, p.phone, p.website).forEachIndexed { i, text -> row.bindString(9 + i, text) }
                        row.bindLong(12, if (p.hgv) 1 else 0)
                        row.bindString(13, p.extras)
                        row.executeInsert()
                        indexed.bindLong(1, id)
                        indexed.bindString(2, words("${p.name} ${p.street} ${p.number} ${p.town}").joinToString(" "))
                        val cooked = p.extras.split('\u001f').firstOrNull { it.startsWith("cuisine=") }
                        val kinds = listOf(tagWord(p.kind)) + cooked?.substringAfter('=')?.split(';').orEmpty().map { tagWord("cuisine=$it") }
                        indexed.bindString(3, kinds.joinToString(" ") + if (p.hgv) " hgv" else "")
                        indexed.executeInsert()
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            db.execSQL("CREATE INDEX places_at ON places(lat)")
        }
        // SQLite can leave an empty journal under the old name.
        File(new.path + "-journal").delete()
        check(new.renameTo(made)) { "index not kept" }
    }

    /** Runs one query on every index and gathers the rows, the nearest of each first. */
    @Synchronized
    private fun all(where: String, args: List<String>, near: Point, limit: Int): List<Listed> = indexes().flatMap { file ->
        val db = open.getOrPut(file) { SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY) }
        // A degree of longitude is about six tenths of one of latitude here.
        val order = "(lat-${near.lat})*(lat-${near.lat})+(lon-${near.lon})*(lon-${near.lon})*0.4"
        db.rawQuery(
            // An index made by an older build has no such column.
            "SELECT name, kind, street, number, town, lat, lon, hours, phone, website, hgv" +
                (if (hasExtras(db)) ", extras" else "") + " FROM places " +
                "WHERE $where ORDER BY $order LIMIT $limit",
            args.toTypedArray(),
        ).use(::rows)
    }

    private fun hasExtras(db: SQLiteDatabase) = db.rawQuery("SELECT * FROM places LIMIT 0", null).use { "extras" in it.columnNames }

    /** Places of a kind asked for by a word, the nearest first. */
    suspend fun ofType(type: PlaceType, near: Point): List<Place> = withContext(Dispatchers.IO) {
        type.values.flatMap { all(MATCHING, listOf("kind:${tagWord("${type.key}=$it")}"), near, 50) }
            .sortedBy { distanceMetres(near, Point(it.lat, it.lon)) }.map { it.place() }.filter { it.name.isNotEmpty() }.take(50)
    }

    private fun rows(c: Cursor): List<Listed> = buildList {
        while (c.moveToNext()) {
            add(
                Listed(
                    c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getDouble(5),
                    c.getDouble(6), c.getString(7), c.getString(8), c.getString(9), c.getInt(10) != 0,
                    if (c.columnCount > 11) c.getString(11) else "",
                ),
            )
        }
    }

    suspend fun search(query: String, near: Point): List<Place> = withContext(Dispatchers.IO) {
        val match = matching(query) ?: return@withContext emptyList()
        // A town far off must not be crowded out by all that is named after it nearby.
        val towns = all("$MATCHING AND kind LIKE 'place=%'", listOf(match), near, 20)
        // Likewise a house number among all the longer ones that begin with it.
        val whole = matching(query, wholeNumbers = true)!!
        val numbered = if (whole == match) emptyList() else all(MATCHING, listOf(whole), near, 50)
        val found = towns + numbered + all(MATCHING, listOf(match), near, 200)
        ranked(found.distinct(), query, near).map { it.place() }.filter { it.name.isNotEmpty() }
            .distinctBy { it.name to it.detail }.take(10)
    }

    suspend fun near(category: Category, near: Point): List<Place> = withContext(Dispatchers.IO) {
        val truck = if (category.truck) " kind:hgv" else ""
        val tags = if (category == Category.TruckParking) category.tags + "amenity:parking" else category.tags
        tags.flatMap { all(MATCHING, listOf("kind:${tagWord(it)}$truck"), near, 50) }
            .sortedBy { distanceMetres(near, Point(it.lat, it.lon)) }.map { it.place() }.take(50)
    }

    /** What is within about `reach` degrees of a spot, the nearest. */
    private fun around(point: Point, reach: Double, also: String) = all(
        "lat BETWEEN ${point.lat - reach} AND ${point.lat + reach} AND " +
            "lon BETWEEN ${point.lon - 1.6 * reach} AND ${point.lon + 1.6 * reach} AND $also",
        emptyList(), point, 1,
    ).minByOrNull { distanceMetres(point, Point(it.lat, it.lon)) }

    /** The address or named thing right at a spot, else what is close by. */
    suspend fun at(point: Point): Place? = withContext(Dispatchers.IO) {
        (around(point, 0.0005, "kind != 'street' AND (name != '' OR number != '')") ?: around(point, 0.002, "name != ''"))
            ?.place()?.takeIf { it.name.isNotEmpty() }
    }

    suspend fun town(point: Point): String? = withContext(Dispatchers.IO) { around(point, 0.02, "town != ''")?.town }
}
