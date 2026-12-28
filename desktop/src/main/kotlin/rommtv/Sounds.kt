package rommtv

import timber.log.Timber
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.FloatControl
import kotlin.concurrent.thread

/** RomM TV's menu sounds. Only after a key or controller button, so using the mouse stays quiet, as touch does on a phone. */
object Sounds {
    @Volatile
    private var clips: Map<String, Clip>? = null

    @Volatile
    private var navigatedAt = 0L

    fun load() {
        thread(isDaemon = true, name = "sounds") {
            clips =
                runCatching {
                    listOf("ui_move" to 0.5f, "ui_select" to 0.8f, "ui_back" to 0.75f).associate { (name, volume) ->
                        val clip = AudioSystem.getClip()
                        clip.open(AudioSystem.getAudioInputStream(Sounds::class.java.getResource("/sounds/$name.wav")))
                        (clip.getControl(FloatControl.Type.MASTER_GAIN) as FloatControl).value = (20 * Math.log10(volume.toDouble())).toFloat()
                        name to clip
                    }
                }.onFailure { Timber.w(it, "No menu sounds") }.getOrNull()
        }
    }

    private fun play(name: String) {
        if (!Settings.menuSounds) return
        val clip = clips?.get(name) ?: return
        clip.stop()
        clip.framePosition = 0
        clip.start()
    }

    fun navigated() {
        navigatedAt = System.currentTimeMillis()
    }

    /** Something new is selected. Counts only right after an arrow key. */
    fun moved() {
        if (System.currentTimeMillis() - navigatedAt < 250) play("ui_move")
    }

    fun select() = play("ui_select")

    fun back() = play("ui_back")
}
