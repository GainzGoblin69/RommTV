package rommtv

import com.swordfish.lemuroid.app.tv.romm.Holidays
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File

/** Choices kept in settings.json. */
object Settings {
    private val file get() = File(Dirs.base, "settings.json")
    private val json by lazy { runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()) }

    private var sounds by mutableStateOf(json.optBoolean("sounds", true))
    private var goOn by mutableStateOf(json.optBoolean("continue", true))
    private var full by mutableStateOf(json.optBoolean("fullscreen", false))

    var holidays: Boolean
        get() = Holidays.on
        set(value) {
            Holidays.on = value
            save("holidays", value)
        }

    init {
        Holidays.on = json.optBoolean("holidays", true)
    }

    var menuSounds: Boolean
        get() = sounds
        set(value) {
            sounds = value
            save("sounds", value)
        }

    /** Whether games go on exactly where you stopped, or start at their title screen. */
    var continuePlaying: Boolean
        get() = goOn
        set(value) {
            goOn = value
            save("continue", value)
        }

    var fullScreen: Boolean
        get() = full
        set(value) {
            full = value
            save("fullscreen", value)
        }

    fun text(key: String, default: String): String = json.optString(key).ifBlank { default }

    fun setText(key: String, value: String) = save(key, value)

    private fun save(key: String, value: Any) {
        json.put(key, value)
        runCatching { file.writeText(json.toString()) }
    }
}
