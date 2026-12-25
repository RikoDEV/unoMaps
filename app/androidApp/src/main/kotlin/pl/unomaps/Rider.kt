package pl.unomaps

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Motorcycle mode, on while the vehicle is a motorcycle: colours that read through a visor in sun, speech to the helmet
 * intercom, and nothing that needs a gloved tap. Held here because every screen's colours ask it.
 */
object Rider {
    var on by mutableStateOf(false)
}
