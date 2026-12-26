package pl.unomaps

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** What a place is, as far as its mark goes: a colour and a sign, the same on the map and in lists. */
enum class PlaceLook(val icon: Int, val colour: Color, val label: Int? = null) {
    Fuel(R.drawable.ic_fuel, Color(0xFF1967D2), R.string.look_fuel),
    Parking(R.drawable.ic_parking, Color(0xFF1A73E8), R.string.look_parking),
    Charging(R.drawable.ic_charging, Color(0xFF188038), R.string.look_charging),
    Food(R.drawable.ic_food, Color(0xFFE8710A), R.string.look_food),
    Cafe(R.drawable.ic_p_cafe, Color(0xFFC26401), R.string.look_cafe),
    Shop(R.drawable.ic_p_shop, Color(0xFF4285F4), R.string.look_shop),
    Money(R.drawable.ic_atm, Color(0xFF5C6BC0), R.string.look_money),
    Pharmacy(R.drawable.ic_pharmacy, Color(0xFFD93025), R.string.look_pharmacy),
    Health(R.drawable.ic_p_health, Color(0xFFD93025), R.string.look_health),
    Workshop(R.drawable.ic_workshop, Color(0xFF5F6368), R.string.look_workshop),
    Stay(R.drawable.ic_p_stay, Color(0xFFD81B60), R.string.look_stay),
    Sight(R.drawable.ic_p_sight, Color(0xFF00838F), R.string.look_sight),
    Park(R.drawable.ic_p_park, Color(0xFF188038), R.string.look_park),
    Transit(R.drawable.ic_p_train, Color(0xFF00796B), R.string.look_transit),
    Airport(R.drawable.ic_p_flight, Color(0xFF00796B), R.string.look_airport),
    School(R.drawable.ic_p_school, Color(0xFF795548), R.string.look_school),
    Town(R.drawable.ic_p_town, Color(0xFF5F6368), R.string.look_town),
    Saved(R.drawable.ic_saved, Color(0xFF006A60)),
    Spot(R.drawable.ic_p_spot, Color(0xFFD93025)),
}

/** The mark for an OpenStreetMap tag such as `amenity=fuel`; a plain spot for what has none of its own. */
fun lookOf(kind: String): PlaceLook {
    val key = kind.substringBefore('=')
    return when (kind.substringAfter('=', "")) {
        "fuel" -> PlaceLook.Fuel
        "parking", "parking_entrance", "parking_space", "rest_area", "services" -> PlaceLook.Parking
        "charging_station" -> PlaceLook.Charging
        "restaurant", "fast_food", "food_court", "bar", "pub", "biergarten" -> PlaceLook.Food
        "cafe", "ice_cream", "bakery" -> PlaceLook.Cafe
        "atm", "bank", "bureau_de_change" -> PlaceLook.Money
        "pharmacy", "chemist" -> PlaceLook.Pharmacy
        "hospital", "clinic", "doctors", "dentist", "veterinary" -> PlaceLook.Health
        "car_repair", "car", "tyres", "car_wash", "vehicle_inspection" -> PlaceLook.Workshop
        "hotel", "hostel", "motel", "guest_house", "apartment", "camp_site" -> PlaceLook.Stay
        "park", "garden", "nature_reserve", "forest", "playground" -> PlaceLook.Park
        "school", "university", "college", "kindergarten" -> PlaceLook.School
        "station", "halt", "bus_stop", "bus_station", "tram_stop" -> PlaceLook.Transit
        "aerodrome", "terminal" -> PlaceLook.Airport
        else -> when (key) {
            "shop" -> PlaceLook.Shop
            "tourism", "historic" -> PlaceLook.Sight
            "healthcare" -> PlaceLook.Health
            "railway", "public_transport" -> PlaceLook.Transit
            "aeroway" -> PlaceLook.Airport
            "place" -> PlaceLook.Town
            else -> PlaceLook.Spot
        }
    }
}

/** The sign and the name of a place on the black map, where only what matters is in colour. */
internal val GreyInk = Color(0xFFB0B0B0)

/**
 * A round pin: the look's colour, a white rim and its sign in white. On the dark map that would glare, so there it is
 * the other way round: a pale shade of the colour with a dark sign, in a rim of the night.
 */
private class PinPainter(
    private val colour: Color, private val sign: Painter, private val dark: Boolean, private val grey: Boolean,
) : Painter() {
    override val intrinsicSize = Size.Unspecified

    override fun DrawScope.onDraw() {
        val radius = size.minDimension / 2
        val ink = if (grey) GreyInk else if (dark) lerp(colour, Color.Black, 0.7f) else Color.White
        if (grey) {
            drawCircle(Color.Black, radius)
            drawCircle(Color(0xFF303030), radius * 0.86f)
        } else if (dark) {
            drawCircle(Color(0xFF17191D), radius)
            drawCircle(lerp(colour, Color.White, 0.45f), radius * 0.86f)
        } else {
            // A faint ring outside the white keeps it apart from a pale map.
            drawCircle(Color(0x33000000), radius)
            drawCircle(Color.White, radius * 0.94f)
            drawCircle(colour, radius * 0.8f)
        }
        val inner = size.minDimension * 0.52f
        translate((size.width - inner) / 2, (size.height - inner) / 2) {
            with(sign) { draw(Size(inner, inner), colorFilter = ColorFilter.tint(ink)) }
        }
    }
}

@Composable
fun pinPainter(
    look: PlaceLook, dark: Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f, grey: Boolean = false,
): Painter {
    val sign = painterResource(look.icon)
    return remember(look, sign, dark, grey) { PinPainter(look.colour, sign, dark, grey) }
}

/** The pin beside a place in a list. */
@Composable
fun PlaceBadge(look: PlaceLook, size: Dp = 36.dp) {
    val pin = pinPainter(look)
    Canvas(Modifier.size(size)) { with(pin) { draw(this@Canvas.size) } }
}
