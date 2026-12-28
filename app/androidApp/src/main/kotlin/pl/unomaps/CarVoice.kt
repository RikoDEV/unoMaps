package pl.unomaps

import android.content.Context
import java.util.Date
import uniffi.ferrostar.TripState
import uniffi.unomaps_core.Kind

// What is asked of a navigation app aloud, beside where to go: the assistant sends it as `geo.action:?act=…`.

/** The parameters of a spoken request, or null if it is not one. */
fun spokenAct(address: String): Map<String, String>? {
    if (!address.startsWith("geo.action:")) return null
    return address.substringAfter('?', "").split('&').filter { '=' in it }
        .associate { it.substringBefore('=').lowercase() to it.substringAfter('=').lowercase() }
        .takeIf { !it["act"].isNullOrEmpty() }
}

/** What a spoken report is of. Without a kind the driver is asked which of the group it is. */
data class SpokenReport(val group: ReportGroup, val kind: Kind?, val otherSide: Boolean)

/** Null if it is no report, or of something the app has no kind for. */
fun spokenReport(act: Map<String, String>): SpokenReport? {
    val other = act["road_direction"] == "other_side"
    fun of(group: ReportGroup, kind: Kind?) = SpokenReport(group, kind, other)
    return when (act["act"]) {
        "report_police" -> of(ReportGroup.Police, Kind.POLICE)
        "report_crash" -> of(ReportGroup.Crash, if (act["accident_type"] == "major") Kind.CRASH_MAJOR else Kind.CRASH)
        "report_traffic" -> of(ReportGroup.Traffic, if (act["traffic_type"] == "standstill") Kind.STANDSTILL else Kind.JAM)
        // A closed road turns other drivers away, so it is sent only where that was said.
        "report_road_closure" -> of(
            ReportGroup.Closure,
            when (act["road_closure_type"]) {
                "full" -> Kind.ROAD_CLOSED
                "partial" -> Kind.LANE_BLOCKED
                else -> null
            },
        )
        "report_hazard" -> of(
            ReportGroup.Hazard,
            when (act["hazard_type"]) {
                "animal" -> Kind.ANIMAL
                "object_on_road", "roadkill" -> Kind.OBJECT
                "pothole" -> Kind.POTHOLE
                "ice" -> Kind.ICE
                "fog" -> Kind.FOG
                "flooding" -> Kind.FLOOD
                "vehicle" -> Kind.STOPPED_CAR
                null, "weather" -> null
                else -> return null
            },
        )
        else -> null
    }
}

/** What is left for the screen to do about a spoken request. */
sealed interface Spoken {
    data object Done : Spoken
    data object Back : Spoken
    data object Follow : Spoken
    /** To be shown; it has been said already. */
    data class Words(val text: String) : Spoken
    /** The driver has to say which of the group it is, seen from `at`. */
    data class Which(val report: SpokenReport, val at: Fix) : Spoken
}

/** Does what was asked aloud, as far as it can be done without a screen. What cannot be done is said to be so. */
fun Navigator.spoken(context: Context, act: Map<String, String>): Spoken {
    fun words(text: String): Spoken {
        answer(text)
        return Spoken.Words(text)
    }
    fun cannot() = words(context.getString(R.string.car_cannot))
    spokenReport(act)?.let { report ->
        val at = watcher.current() ?: return words(context.getString(R.string.report_no_gps))
        val kind = report.kind ?: return Spoken.Which(report, at)
        watcher.report(kind, at, report.otherSide)
        return Spoken.Done
    }
    /** Planning again would end a drive, so the ways to keep off are for before it. */
    fun avoid(now: Boolean, wanted: Boolean, toggle: () -> Unit): Spoken {
        if (driving) return cannot()
        if (now != wanted) toggle()
        return Spoken.Done
    }
    val name = act["act"]
    when (name) {
        "mute" -> { choose(SoundMode.Muted); return Spoken.Done }
        "unmute" -> { if (muted) toggleMute(); return Spoken.Done }
        "show_traffic" -> { showTraffic(true); return Spoken.Done }
        "hide_traffic" -> { showTraffic(false); return Spoken.Done }
        "avoid_tolls" -> return avoid(avoidTolls, true, ::toggleAvoidTolls)
        "allow_tolls" -> return avoid(avoidTolls, false, ::toggleAvoidTolls)
        "avoid_highways" -> return avoid(avoidMotorways, true, ::toggleAvoidMotorways)
        "allow_highways" -> return avoid(avoidMotorways, false, ::toggleAvoidMotorways)
        "avoid_ferries" -> return avoid(avoidFerries, true, ::toggleAvoidFerries)
        "allow_ferries" -> return avoid(avoidFerries, false, ::toggleAvoidFerries)
        "go_back" -> return Spoken.Back
        "follow_mode" -> return Spoken.Follow
        "query_current_road" -> {
            val road = roadName
            return if (road.isNullOrBlank()) cannot() else words(road)
        }
    }
    if (name !in aboutTheDrive) return cannot()
    val trip = state.tripState as? TripState.Navigating
    if (!driving || trip == null) return words(context.getString(R.string.car_no_drive))
    val seconds = trip.progress.durationRemaining + routeWatch.delayAhead
    val turnIn = formatDistance(trip.progress.distanceToNextManeuver)
    return when (name) {
        "exit_navigation" -> { leave(); Spoken.Done }
        "eta" -> words(
            android.text.format.DateFormat.getTimeFormat(context)
                .format(Date(System.currentTimeMillis() + (seconds * 1000).toLong())),
        )
        "time_to_destination" -> words(formatDuration(seconds))
        "distance_to_destination" -> words(formatDistance(trip.progress.distanceRemaining))
        "time_to_next_turn" -> words(formatDuration(trip.progress.durationToNextManeuver()))
        "distance_to_next_turn" -> words(turnIn)
        "query_next_turn" -> words(listOfNotNull(turnIn, trip.visualInstruction?.primaryContent?.text).joinToString(", "))
        else -> destination?.name?.let(::words) ?: cannot()
    }
}

private val aboutTheDrive = setOf(
    "exit_navigation", "eta", "time_to_destination", "distance_to_destination", "time_to_next_turn",
    "distance_to_next_turn", "query_next_turn", "query_destination",
)
