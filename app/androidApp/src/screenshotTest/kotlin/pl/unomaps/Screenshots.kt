package pl.unomaps

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import android.content.res.Configuration.UI_MODE_NIGHT_YES
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest

@Preview(name = "light", widthDp = 400)
@Preview(name = "dark", widthDp = 400, uiMode = UI_MODE_NIGHT_YES)
private annotation class LightAndDark

@Composable
private fun Shown(content: @Composable () -> Unit) {
    AppTheme(isSystemInDarkTheme()) {
        // The colour of the map is not ours; a plain ground shows where each piece ends.
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
    }
}

private val lanes = listOf(
    Lane(arrows = listOf("left"), good = false, arrow = null),
    Lane(arrows = listOf("through"), good = true, arrow = "through"),
    Lane(arrows = listOf("right"), good = false, arrow = null),
)

@PreviewTest
@LightAndDark
@Composable
fun banner() = Shown {
    TurnBanner(
        angle = 90f, distance = "300 m", road = "Aleje Ujazdowskie", note = "Centrum", exit = "Exit 3",
        lanes = lanes, shield = "A2", blueShield = true,
    )
}

@PreviewTest
@LightAndDark
@Composable
fun speed() = Shown {
    SpeedPill(48, Limit(50, estimated = false), SpeedColour.Normal)
    SpeedPill(56, Limit(50, estimated = false), SpeedColour.Amber, noOvertaking = true)
    SpeedPill(72, Limit(50, estimated = true), SpeedColour.Red)
    SpeedPill(null, null, SpeedColour.Normal)
}

@PreviewTest
@LightAndDark
@Composable
fun ahead() = Shown {
    val station = Place("Orlen", "", Point(52.0, 21.0))
    val coming = listOf(
        Upcoming(AheadKind.Fuel, station, 1_200.0),
        Upcoming(AheadKind.Rest, Place("MOP Polesie", "", Point(52.0, 21.1)), 18_000.0),
        Upcoming(AheadKind.Toll, Place("Toll gate", "", Point(52.0, 21.2)), 42_000.0),
    )
    AheadButton(coming.first(), Modifier) {}
    AheadCard(coming, canAdd = { true }, onAdd = {}, onClose = {})
}

@PreviewTest
@LightAndDark
@Composable
fun positions() = Shown {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) { Car(Modifier.size(34.dp, 58.dp)) }
}

/** Places as the map database describes them; open round the clock, so that the picture does not change by the hour. */
private val eateries = listOf(
    Place(
        "Taoki Sushi", "Rynek 4, Skierniewice", Point(51.96, 20.14), hours = "24/7", phone = "+48 46 000 00 00",
        website = "https://example.org", kind = "amenity=restaurant",
        extras = mapOf("cuisine" to "sushi;japanese", "takeaway" to "yes", "menu" to "https://example.org/menu"),
    ),
    Place("Sushi In House", "Widok 2, Skierniewice", Point(51.97, 20.15), hours = "24/7", kind = "amenity=restaurant"),
)

@PreviewTest
@LightAndDark
@Composable
fun results() = Shown {
    ResultsList(
        eateries, saved = emptyList(), distance = { "7.0 km" }, action = R.string.directions,
        onClick = {}, onRoute = {}, onSave = { _, _ -> },
    )
}

@PreviewTest
@LightAndDark
@Composable
fun placePage() = Shown {
    PlaceDetails(eateries.first(), from = null, kept = null, onSave = {}, onRoute = {}, today = java.time.DayOfWeek.MONDAY, onStart = {}, drive = 900.0)
}

@PreviewTest
@LightAndDark
@Composable
fun routePlan() = Shown {
    WaypointCard(
        listOf("Skierniewice", "Żyrardów", "Warszawa").map { Place(it, "", Point(52.2, 21.0)) }, onEdit = {}, onRemove = {}, onMove = { _, _ -> },
        onBack = {}, onAdd = {}, total = "Whole trip: 1 h 30 min (88 km)", onDone = {},
    )
    RouteSummary("2 h 25 min", "128 km", quickest = true, why = "Fastest route · via A2", arrival = "Arrive at 18:55")
}

@PreviewTest
@LightAndDark
@Composable
fun reviews() = Shown {
    val at = eateries.first().point
    val written = listOf(
        Review("a", 5, "Fresh fish and a quiet room.", "Ola", 1_796_000_000, "Taoki Sushi", at, 30.0),
        Review("b", 3, "", null, 1_790_000_000, "Taoki Sushi", at, 30.0),
    )
    ReviewsSection(
        "Taoki Sushi", written, own = null, publishing = false,
        linked = false, linkedName = "", onPublish = { _, _, _, _, _ -> }, onDelete = {}, onReport = {},
    )
}

@PreviewTest
@Preview(name = "light", widthDp = 400, heightDp = 800)
@Preview(name = "dark", widthDp = 400, heightDp = 800, uiMode = UI_MODE_NIGHT_YES)
@Composable
fun writeReview() = AppTheme(isSystemInDarkTheme()) {
    WriteReview(
        "Taoki Sushi", before = null, opening = 4, publishing = false, linked = false, linkedName = "",
        onClose = {}, onPublish = { _, _, _, _, _ -> },
    )
}

@PreviewTest
@LightAndDark
@Composable
fun markers() = Shown {
    Group(R.string.marker_title) {
        row { MarkerRow(it, MarkerStyle.Santa) {} }
    }
    Row(Modifier.padding(16.dp), Arrangement.spacedBy(32.dp)) {
        MarkerStyle.shown.forEach { Car(Modifier.size(68.dp, 116.dp), it) }
    }
    // The arrow in each colour, over the light map's ground.
    Row(Modifier.background(Color(0xFFF2F3F4)).padding(16.dp), Arrangement.spacedBy(32.dp)) {
        MarkerColour.entries.forEach { Canvas(Modifier.size(56.dp, 96.dp)) { drawMarker(MarkerStyle.Arrow, it) } }
    }
}

@PreviewTest
@LightAndDark
@Composable
fun brands() = Shown {
    Column(Modifier.padding(12.dp), Arrangement.spacedBy(10.dp)) { Brands(3, back = {}) {} }
}

@PreviewTest
@LightAndDark
@Composable
fun chargingStation() = Shown {
    ChargingPills(
        Charging(
            listOf(Connector("CCS (Type 2)", 150.0, 2), Connector("Type 2 (Socket Only)", 22.0, 4)), points = 6,
            operator = null, cost = null, down = true, checked = null, source = "", licence = null, page = "",
        ),
    )
    ChargingCard(
        Charging(
            listOf(Connector("CCS (Type 2)", 150.0, 2), Connector("Type 2 (Socket Only)", 22.0, 4)), points = 6,
            operator = "GreenWay Polska", cost = "2,89 PLN/kWh", down = false, checked = "2026-03-09",
            source = "Open Charge Map Contributors", licence = "Licensed under Creative Commons Attribution 4.0 International",
            page = "https://openchargemap.org",
        ),
    )
}

@PreviewTest
@LightAndDark
@Composable
fun openingHours() = Shown {
    HoursLine("24/7", week("24/7")!!, java.time.DayOfWeek.MONDAY)
    val shop = "Mo-Fr 08:00-12:00,13:00-18:00; Sa 10:00-14:00"
    HoursLine(shop, week(shop)!!, java.time.DayOfWeek.MONDAY)
    HoursLine(shop, week(shop)!!, java.time.DayOfWeek.MONDAY, unfolded = true)
}

@PreviewTest
@LightAndDark
@Composable
fun routeObstacles() = Shown {
    fun on(kind: String, along: Double) = Obstacle(Heard(kind, kind, Point(52.0, 21.0), null, true), along)
    ObstacleChips(
        Obstacles(
            listOf("road_closed", "crash", "lane_blocked", "jam", "pothole", "police", "police", "camera")
                .mapIndexed { i, kind -> on(kind, i * 1000.0) },
            listOf(Jam(0.0, 1000.0, 360.0)),
        ),
    )
    FasterWay(420.0, {}, {})
}
