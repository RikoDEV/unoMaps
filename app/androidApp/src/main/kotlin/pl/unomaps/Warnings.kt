package pl.unomaps

import org.json.JSONArray
import org.json.JSONObject
import uniffi.unomaps_core.AlertSettings
import uniffi.unomaps_core.Category
import uniffi.unomaps_core.Reach

/** How one kind of warning is heard. */
enum class Sound { Voice, Chime, Silent }

/** Where speech and chimes go. */
enum class Output {
    /** With music: the car over Bluetooth if connected, else the phone. */
    Media,
    /** The phone's own speaker, whatever is connected. */
    Speaker,
    /** As a phone call, so that a car radio tuned elsewhere still plays it. */
    Call,
}

/** What the driver wants to be warned of, and how. */
data class WarningSettings(
    val off: Set<Category> = emptySet(),
    val reach: Reach = Reach.NORMAL,
    val showNext: Boolean = false,
    val sounds: Map<Category, Sound> = emptyMap(),
    /** Chimes in place of every spoken warning; turn instructions still speak. */
    val chimeOnly: Boolean = false,
    /** Answer "still there?" by swiping instead of with two buttons. */
    val swipe: Boolean = false,
    /** Percent of the phone's volume for this kind of sound. */
    val volume: Int = 100,
    val output: Output = Output.Media,
    /** Listen by radio for drones; experimental, so off until asked for. */
    val droneScan: Boolean = false,
    /** Weight limits only chime unless asked for: a town has one at every other side street. */
    val sayWeight: Boolean = false,
    /** Tell the servers when an unconfirmed report was passed and left unanswered. Off: it says where the car was. */
    val tellPassed: Boolean = false,
    /** Turn music down while something is said or sounded, by [musicCut] percent of the media volume. */
    val quietMusic: Boolean = true,
    /** At 100 the music is paused instead. */
    val musicCut: Int = 70,
    /** Chime once more when a camera or police already told of is close. */
    val closeBeep: Boolean = true,
    /** Also warn of speed cameras for the traffic coming the other way. */
    val camerasBoth: Boolean = false,
) {
    fun sound(category: Category, kind: String? = null): Sound {
        val chosen = sounds[category] ?: Sound.Voice
        val wordless = chimeOnly || kind == "weight_limit" && !sayWeight
        return if (wordless && chosen == Sound.Voice) Sound.Chime else chosen
    }

    fun alerts(heavy: Boolean) = AlertSettings(off.toList(), reach, showNext, heavy, camerasBoth)

    fun toJson(): String = JSONObject()
        .put("off", JSONArray(off.map { it.name }))
        .put("reach", reach.name).put("next", showNext)
        .put("sounds", JSONObject(sounds.entries.associate { it.key.name to it.value.name }))
        .put("chimeOnly", chimeOnly).put("sayWeight", sayWeight).put("tellPassed", tellPassed).put("swipe", swipe).put("volume", volume).put("output", output.name)
        .put("droneScan", droneScan).put("quietMusic", quietMusic).put("musicCut", musicCut).put("closeBeep", closeBeep).put("camerasBoth", camerasBoth)
        .toString()

    companion object {
        private inline fun <reified T : Enum<T>> named(name: String?) = enumValues<T>().firstOrNull { it.name == name }

        fun fromJson(json: String?): WarningSettings {
            val o = JSONObject(json ?: "{}")
            val off = o.optJSONArray("off")
            val sounds = o.optJSONObject("sounds")
            return WarningSettings(
                (0 until (off?.length() ?: 0)).mapNotNull { named<Category>(off!!.getString(it)) }.toSet(),
                named<Reach>(o.optString("reach")) ?: Reach.NORMAL,
                o.optBoolean("next"),
                sounds?.keys()?.asSequence()?.mapNotNull { key ->
                    val category = named<Category>(key)
                    val sound = named<Sound>(sounds.optString(key))
                    if (category != null && sound != null) category to sound else null
                }?.toMap().orEmpty(),
                o.optBoolean("chimeOnly"), o.optBoolean("swipe"), o.optInt("volume", 100).coerceIn(10, 100),
                named<Output>(o.optString("output")) ?: Output.Media,
                o.optBoolean("droneScan"),
                sayWeight = o.optBoolean("sayWeight"),
                tellPassed = o.optBoolean("tellPassed"),
                quietMusic = o.optBoolean("quietMusic", true),
                musicCut = o.optInt("musicCut", 70).coerceIn(0, 100),
                closeBeep = o.optBoolean("closeBeep", true),
                camerasBoth = o.optBoolean("camerasBoth"),
            )
        }
    }
}
