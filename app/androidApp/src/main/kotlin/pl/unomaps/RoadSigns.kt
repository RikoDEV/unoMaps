package pl.unomaps

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/** The plates road numbers stand on. The colours are those of the signs, the same by day and by night. */
enum class Plate(val fill: Color, val ink: Color, val hexagon: Boolean = false) {
    Red(Color(0xFFC8102E), Color.White),
    Green(Color(0xFF00703C), Color.White),
    Blue(Color(0xFF0B4EA2), Color.White),
    BlueHexagon(Color(0xFF0B4EA2), Color.White, hexagon = true),
    Yellow(Color(0xFFFFD100), Color.Black),
    GreenYellow(Color(0xFF00573F), Color(0xFFFFD100)),
    BlueYellow(Color(0xFF0B4EA2), Color(0xFFFFD100)),
    White(Color.White, Color.Black),
}

data class RoadSign(val number: String, val plate: Plate)

/** "S8", "E 67", "719", "SS 16", "CM-4000", "A1(M)"; not "3 Maja". */
private val NUMBER = Regex("(\\p{Lu}{0,4})[ -]?(\\d{1,5})(\\p{L}{1,2}|\\(M\\)|[./-]\\d{1,3})?")

/** Where the European routes are, with their green signs. In Cyprus an E is a road of its own. */
private val EUROPEAN = setOf(
    "AD", "AL", "AT", "BA", "BE", "BG", "BY", "CH", "CZ", "DE", "DK", "EE", "ES", "FI", "FR", "GB", "GR", "HR", "HU", "IE",
    "IT", "LT", "LU", "LV", "MD", "ME", "MK", "NL", "NO", "PL", "PT", "RO", "RS", "RU", "SE", "SI", "SK", "TR", "UA", "XK",
)

/**
 * The plate a road's number stands on in a country, or null where `name` is not a number. White, the commonest one, is
 * also for what is not known: a number is better on a plain plate than on a wrong one.
 */
fun plateOf(name: String, country: String?, roadClass: String): Plate? {
    val (letters, digits, end) = NUMBER.matchEntire(name.trim())?.destructured ?: return null
    val long = digits.length
    val value = digits.toInt()
    if (letters == "E" && country in EUROPEAN) return Plate.Green
    return when (country) {
        "PL" -> when {
            letters == "A" || letters == "S" -> Plate.Red
            letters.isEmpty() && long <= 2 -> Plate.Red
            letters.isEmpty() && long == 3 -> Plate.Yellow
            else -> null
        }
        "DE" -> when (letters) { "A" -> Plate.BlueHexagon; "B" -> Plate.Yellow; else -> null }
        "CZ", "SK" -> when {
            letters == "D" || letters == "R" -> Plate.Red
            letters.isEmpty() && long <= 3 -> Plate.Blue
            else -> null
        }
        "AT" -> Plate.Blue.takeIf { letters == "A" || letters == "S" || letters == "B" }
        "HU" -> when {
            letters == "M" -> Plate.Blue
            letters.isEmpty() && long <= 3 -> Plate.Green
            else -> null
        }
        "LT" -> Plate.Red.takeIf { letters == "A" }
        "LV" -> when (letters) { "A" -> Plate.Red; "P" -> Plate.Blue; else -> null }
        "EE" -> Plate.Red.takeIf { letters.isEmpty() && value <= 11 }
        "BY" -> Plate.Red
        "UA", "RU", "SE" -> Plate.Blue
        "FI" -> when {
            value < 40 -> Plate.Red
            value < 100 -> Plate.Yellow
            value >= 1000 -> Plate.Blue
            else -> null
        }
        "NO" -> Plate.Green.takeIf { roadClass == "motorway" || roadClass == "trunk" }
        "DK" -> Plate.Yellow.takeIf { letters.isEmpty() && long <= 2 }
        "NL" -> when (letters) { "A" -> Plate.Red; "N" -> Plate.Yellow; else -> null }
        "BE" -> Plate.Blue.takeIf { letters == "N" }
        "LU" -> when (letters) { "A", "B" -> Plate.Blue; "N" -> Plate.Red; "CR" -> Plate.Yellow; else -> null }
        "FR" -> when (letters) { "A", "N" -> Plate.Red; "D" -> Plate.Yellow; "M" -> Plate.Blue; else -> null }
        "ES" -> when (letters) { "A", "AP" -> Plate.Blue; "N" -> Plate.Red; else -> null }
        "PT" -> Plate.Blue.takeIf { letters == "A" }
        "CH" -> if (letters == "A") Plate.Red else Plate.Blue.takeIf { letters.isEmpty() }
        "IT" -> when (letters) { "A" -> Plate.Green; "SS", "SR", "SP" -> Plate.Blue; else -> null }
        "GB" -> when {
            letters == "M" || end == "(M)" -> Plate.Blue
            roadClass == "motorway" || roadClass == "trunk" -> Plate.GreenYellow
            else -> null
        }
        "IE" -> when (letters) { "M" -> Plate.Blue; "N" -> Plate.GreenYellow; else -> null }
        "RO" -> when (letters) { "A" -> Plate.Green; "DN" -> Plate.Red; "DJ" -> Plate.Blue; else -> null }
        "BG", "GR" -> if (letters == "A") Plate.Green else Plate.Blue.takeIf { letters.isEmpty() }
        "HR" -> when (letters) { "A" -> Plate.Green; "D" -> Plate.Blue; "Ž" -> Plate.Yellow; else -> null }
        "BA", "ME" -> when (letters) { "A" -> Plate.Green; "M" -> Plate.Blue; else -> null }
        "SI", "RS", "MK", "AL" -> Plate.Green.takeIf { letters == "A" }
        "TR" -> when (letters) { "O" -> Plate.Green; "D" -> Plate.Blue; else -> null }
        "CY" -> if (letters == "A") Plate.GreenYellow else Plate.BlueYellow.takeIf { letters in setOf("B", "E", "F") }
        else -> null
    } ?: Plate.White
}

/**
 * The number a road goes by, as its signs show it; null where it has a street's name, which then says more. Of several,
 * the country's own: a European route's is shown only on a road that has no other.
 */
fun signOf(names: List<String>, country: String?, roadClass: String): RoadSign? {
    val signs = names.map { name -> plateOf(name, country, roadClass)?.let { RoadSign(name.trim(), it) } }
        .takeWhile { it != null }.filterNotNull()
    return signs.firstOrNull { country !in EUROPEAN || !it.number.startsWith("E") } ?: signs.firstOrNull()
}

/** The sign of one edge of the routing server's answer, which lists the countries apart. */
fun signOf(answer: JSONObject, edge: JSONObject): RoadSign? {
    val names = edge.optJSONArray("names") ?: return null
    val country = answer.optJSONArray("admins")
        ?.optJSONObject(edge.optJSONObject("end_node")?.optInt("admin_index", -1) ?: -1)?.optString("country_code")
    return signOf((0 until names.length()).map(names::optString), country, edge.optString("road_class"))
}

/** What the routing server is to be asked for, for [signOf]. */
val SIGN_ATTRIBUTES = listOf("admin.country_code", "node.admin_index")

/** A road's number on its plate, with the line signs have along their edge. */
@Composable
fun RoadPlate(sign: RoadSign) {
    val plate = sign.plate
    val outer = if (plate.hexagon) CutCornerShape(8.dp) else RoundedCornerShape(7.dp)
    val inner = if (plate.hexagon) CutCornerShape(7.dp) else RoundedCornerShape(5.dp)
    Surface(shape = outer, color = plate.fill, contentColor = plate.ink, shadowElevation = 4.dp) {
        Text(
            sign.number,
            Modifier.padding(2.dp).border(1.5.dp, plate.ink, inner)
                .padding(horizontal = if (plate.hexagon) 11.dp else 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
        )
    }
}
