package pl.unomaps

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/** The choice is saved by ordinal, so new shapes go at the end; [shown] is the order they are offered in. */
enum class MarkerStyle(val label: Int) {
    Car(R.string.marker_car),
    Arrow(R.string.marker_arrow),
    Suv(R.string.marker_suv),
    Santa(R.string.marker_santa),
    ;

    /** Santa's sleigh has its own colours. */
    val painted get() = this != Santa

    companion object {
        val shown = listOf(Arrow, Car, Suv, Santa)
    }
}

/** `body` is the car or the arrow itself; `trim` what has to show on it. */
enum class MarkerColour(val label: Int, val body: Color, val trim: Color) {
    White(R.string.colour_white, Color(0xFFFFFFFF), Color(0xFF3A6EA5)),
    Blue(R.string.colour_blue, Color(0xFF1A73E8), Color(0xFFD2E3FC)),
    Red(R.string.colour_red, Color(0xFFD93025), Color(0xFFFCE8E6)),
    Black(R.string.colour_black, Color(0xFF202124), Color(0xFF8AB4F8)),
}

/**
 * How the driver's own position is drawn. One choice for every map there is, the car's screen included, so it is held
 * here rather than handed down to each.
 */
object Marker {
    var style by mutableStateOf(MarkerStyle.Car)
        private set
    var colour by mutableStateOf(MarkerColour.White)
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(context: Context) {
        val saved = prefs(context)
        style = MarkerStyle.entries.getOrElse(saved.getInt("markerStyle", 0)) { MarkerStyle.Car }
        colour = MarkerColour.entries.getOrElse(saved.getInt("markerColour", 0)) { MarkerColour.White }
    }

    fun choose(context: Context, style: MarkerStyle = this.style, colour: MarkerColour = this.colour) {
        this.style = style
        this.colour = colour
        prefs(context).edit().putInt("markerStyle", style.ordinal).putInt("markerColour", colour.ordinal).apply()
    }
}
