package pl.unomaps

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MapViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val reviews = Reviews(app)

    val theme get() = Appearance.mode

    /** Where sunrise and sunset are worked out for. Rounded: the sun does not care about streets. */
    var sunAt by mutableStateOf(Point(52.0, 21.0))
        private set
    var query by mutableStateOf("")
        private set
    var category by mutableStateOf<Category?>(null)
        private set
    var showingSaved by mutableStateOf(false)
        private set
    var results by mutableStateOf<List<Place>>(emptyList())
        private set
    var selected by mutableStateOf<Place?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    var saved by mutableStateOf(stored("saved"))
        private set
    var recent by mutableStateOf(stored("recent"))
        private set
    /** Words searched for before, the latest first. */
    var queries by mutableStateOf(prefs.getString("queries", "")!!.split('\n').filter(String::isNotEmpty))
        private set
    /** The search page is open over the map. */
    var searching by mutableStateOf(false)
        private set
    /** What is in the search page's field, which is not yet what the map shows. */
    var typed by mutableStateOf("")
        private set
    var suggestions by mutableStateOf<List<Place>>(emptyList())
        private set
    var suggesting by mutableStateOf(false)
        private set
    var filters by mutableStateOf(emptySet<ResultFilter>())
        private set
    var order by mutableStateOf(ResultOrder.Relevance)
        private set
    /** A spot is being chosen by moving the map under a pin. */
    var picking by mutableStateOf(false)
        private set

    private var job: Job? = null
    private var suggestion: Job? = null
    private var detail: Job? = null

    init {
        publishShortcuts(app, saved)
    }

    /** The road ahead while a stop is being picked: the kinds of place are then looked for along it. */
    var corridor = emptyList<Point>()

    private fun stored(key: String) = placesFromJson(prefs.getString(key, "[]")!!)

    private fun store(key: String, places: List<Place>) = prefs.edit().putString(key, placesToJson(places)).apply()

    private fun text(id: Int) = getApplication<Application>().getString(id)

    fun choose(mode: ThemeMode) {
        Appearance.choose(getApplication(), mode = mode)
    }

    fun cycleTheme() = choose(ThemeMode.shown[(ThemeMode.shown.indexOf(theme) + 1) % ThemeMode.shown.size])

    fun moveSun(to: Point) {
        sunAt = Point(to.lat.roundToInt().toDouble(), to.lon.roundToInt().toDouble())
    }

    fun openSearch() {
        searching = true
        picking = false
        type(query, sunAt)
    }

    fun closeSearch() {
        searching = false
        suggestion?.cancel()
        suggesting = false
    }

    /** Each letter typed on the search page. */
    fun type(text: String, near: Point) {
        typed = text
        suggestion?.cancel()
        suggesting = false
        if (text.trim().length < 3) {
            suggestions = emptyList()
            return
        }
        // Waits for a pause in typing, so the search server sees one request, not one per letter.
        suggestion = viewModelScope.launch {
            delay(400)
            suggesting = true
            try {
                suggestions = PlaceApi.search(text.trim(), near)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "no suggestions", failed)
                suggestions = emptyList()
            }
            suggesting = false
        }
    }

    /** Searches for the words and shows what was found on the map. */
    fun submit(text: String, near: Point) {
        val words = text.trim()
        if (words.isEmpty()) return
        closeSearch()
        clear()
        query = words
        queries = (listOf(words) + queries.filterNot { it.equals(words, ignoreCase = true) }).take(20)
        prefs.edit().putString("queries", queries.joinToString("\n")).apply()
        load(empty = R.string.no_places) {
            results = PlaceApi.find(words, near, text(R.string.unnamed_place)) { first ->
                results = first
                // Their hours too, without waiting for the rest of the search.
                viewModelScope.launch {
                    val fuller = listedDetails(first)
                    if (results === first) results = fuller
                }
            }
            results = listedDetails(results)
        }
    }

    fun filter(filter: ResultFilter) {
        filters = if (filter in filters) filters - filter else filters + filter
    }

    fun order(by: ResultOrder) {
        order = by
    }

    fun pickOnMap() {
        closeSearch()
        clear()
        picking = true
    }

    fun stopPicking() {
        picking = false
    }

    fun nearby(wanted: Category, near: Point) {
        val again = category == wanted
        clear()
        if (again) return
        category = wanted
        val line = corridor
        if (line.size > 1) {
            load(empty = R.string.nothing_along) { results = listedDetails(PlaceApi.alongRoute(wanted, line, text(wanted.label))) }
        } else {
            load(empty = R.string.nothing_nearby) { results = listedDetails(PlaceApi.nearby(wanted, near, text(wanted.label))) }
        }
    }

    /** Chosen on the search page: always looked for, also where it is on the map already. Null: the saved places. */
    fun shortcut(wanted: Category?, near: Point) {
        closeSearch()
        clear()
        if (wanted == null) showSaved(near) else nearby(wanted, near)
    }

    fun showSaved(near: Point) {
        val again = showingSaved
        clear()
        if (again) return
        showingSaved = true
        // Home and work first, then each list, the nearer first.
        results = saved.sortedWith(compareBy<Place> { it.list }.thenBy { distanceMetres(near, it.point) })
        if (results.isEmpty()) message = R.string.nothing_saved
    }

    /** Puts the place on a list, or takes it off them all where that is null. */
    fun save(place: Place, list: SavedList?) {
        saved = putOnList(saved, place, list)
        store("saved", saved)
        publishShortcuts(getApplication(), saved)
        if (showingSaved) results = saved
    }

    /** A place the user picked from a list, as opposed to a marker they tapped. */
    fun choose(place: Place) {
        recent = remember(recent, place, limit = 8)
        store("recent", recent)
        select(place)
    }

    fun forgetRecent() {
        Answers.forget()
        recent = emptyList()
        store("recent", recent)
        queries = emptyList()
        prefs.edit().remove("queries").apply()
    }

    fun dropPin(point: Point) {
        clear()
        picking = false
        selected = Place(text(R.string.dropped_pin), "", point)
        load {
            PlaceApi.reverse(point)?.let { selected = Place(it.name, it.detail, point) }
        }
    }

    /** Shows a place's page, and fetches what more the map says of it. */
    // In the model's own scope: closing the sheet must not lose track of what has been sent.
    fun publishReview(place: Place, stars: Int, opinion: String, nickname: String, link: Boolean, done: (Boolean) -> Unit) {
        viewModelScope.launch { done(reviews.publish(place, stars, opinion, nickname, link)) }
    }

    fun deleteReview(mine: OwnReview) {
        viewModelScope.launch { if (!reviews.delete(mine)) message = R.string.review_failed }
    }

    fun reportReview(review: Review) {
        viewModelScope.launch { reviews.report(review) }
    }

    /** What Wikipedia says of the selected place, once it has been fetched. */
    var article by mutableStateOf<Article?>(null)
        private set

    /** A photo of the selected place, where the map links to one. */
    var photo by mutableStateOf<Photo?>(null)
        private set

    /** What is at the selected charging station, once a server has said; stays null where none offers that. */
    var charging by mutableStateOf<Charging?>(null)
        private set

    /** The stations around the charging results of a search, to say in the list what each has. */
    var stations by mutableStateOf<List<ChargingSpot>>(emptyList())
        private set

    suspend fun loadStations(places: List<Place>) {
        val found = places.filter { lookOf(it.kind) == PlaceLook.Charging }
        if (found.isEmpty()) return
        // The middle of what was found, which is what the one question reaches furthest from.
        val answer = stationsNear(Point(found.map { it.point.lat }.average(), found.map { it.point.lon }.average()))
        if (answer.isNotEmpty()) stations = answer
    }

    fun select(place: Place?) {
        detail?.cancel()
        article = null
        photo = null
        charging = null
        selected = place
        if (place == null) return
        detail = viewModelScope.launch {
            if (lookOf(place.kind) == PlaceLook.Charging) {
                launch { charging = stationAt(stations, place.point) ?: chargingAt(place.point) }
            }
            // The node's lists first, which answer at once; the map database for what they did not have.
            val listed = listedDetails(listOf(place)).first()
            if (selected == place) selected = listed
            val fuller = PlaceApi.details(listed)
            if (selected == listed) selected = fuller
            // Much of the countryside is mapped with no address: the town it lies in is said instead.
            if (fuller.detail.isEmpty()) launch {
                val town = try {
                    PlaceApi.town(fuller.point)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    null
                }
                if (town != null && town != fuller.name && selected == fuller) selected = fuller.copy(detail = town)
            }
            launch { photo = photo(fuller) }
            val page = fuller.extras["wikipedia"] ?: return@launch
            article = article(page, getApplication<Application>().resources.configuration.locales[0].language)
        }
    }

    fun clear() {
        job?.cancel()
        detail?.cancel()
        filters = emptySet()
        order = ResultOrder.Relevance
        query = ""
        category = null
        showingSaved = false
        results = emptyList()
        selected = null
        article = null
        photo = null
        loading = false
        message = null
    }

    private fun load(delayMillis: Long = 0, empty: Int? = null, work: suspend () -> Unit) {
        job = viewModelScope.launch {
            delay(delayMillis)
            loading = true
            message = null
            try {
                work()
                if (results.isEmpty()) message = empty
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "request failed", failed)
                message = R.string.server_unreachable
            }
            loading = false
        }
    }
}
