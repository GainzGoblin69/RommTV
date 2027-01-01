package rommtv

import com.sun.jna.Library
import com.sun.jna.Native
import timber.log.Timber
import java.io.File

/**
 * The Steam Controller, Switch and PlayStation controllers, without Steam or a driver: see pad/xinput.c. The same files go beside
 * RetroArch, and only while such a controller is in use, so every other one works exactly as it did.
 */
object SteamPad {
    interface Pad : Library {
        @Suppress("FunctionName")
        fun RommSteamPad(): Int

        @Suppress("FunctionName")
        fun RommPadPause(on: Int)

        /** Everything it reads itself: 68 bytes each (an id, maker, model, what's pressed, a name). Returns how many. */
        @Suppress("FunctionName")
        fun RommPads(out: com.sun.jna.Pointer, most: Int): Int

        /** One of Windows' own places: 1 if there's a controller. */
        @Suppress("FunctionName")
        fun RommReal(index: Int, pad: com.sun.jna.Pointer, ids: com.sun.jna.Pointer?): Int
    }

    private val files = listOf("SDL3.dll", "xinput1_4.dll", "dinput8.dll")
    private val folder get() = File(Dirs.base, "pad")

    /** Puts the files on disk. Null if this copy of the app was built without them. */
    fun library(): File? =
        runCatching {
            for (name in files) {
                val bytes = (javaClass.getResourceAsStream("/pad/$name") ?: return null).use { it.readBytes() }
                val file = File(folder.apply { mkdirs() }, name)
                if (!file.exists() || !file.readBytes().contentEquals(bytes)) file.writeBytes(bytes)
            }
            File(folder, "xinput1_4.dll")
        }.onFailure { Timber.w(it, "Couldn't set up Steam Controller support") }.getOrNull()

    fun load(file: File): Pad = Native.load(file.path, Pad::class.java)

    /** Gets a program's folder ready for (or clears it of) such a controller, called [name]. True if it's ready. */
    fun prepare(program: File, on: Boolean, name: String = "Steam Controller"): Boolean =
        runCatching {
            if (on && library() != null) {
                files.forEach { File(folder, it).copyTo(File(program, it), overwrite = true) }
                nameIt(program, name)
                true
            } else {
                files.forEach { File(program, it).delete() }
                false
            }
        }.onFailure { Timber.w(it, "Couldn't set the Steam Controller up for games") }.getOrDefault(false)

    /** RetroArch's button settings for an Xbox 360 controller, under the Steam Controller's name. */
    private fun nameIt(program: File, name: String) {
        val settings = File(program, "autoconfig/xinput")
        val mine = File(settings, "Steam Controller (RomM TV).cfg")
        val xbox = File(settings, "Xbox 360 Wired Controller.cfg").takeIf { it.exists() } ?: return
        mine.writeText(
            xbox.readText()
                .replace(Regex("(?m)^input_device = .*$"), "input_device = \"Steam Controller (RomM TV)\"")
                .replace(Regex("(?m)^input_device_display_name = .*$"), "input_device_display_name = \"$name\""),
        )
    }

    /** Steam turns the controller into a keyboard and mouse for every other program while it's open. */
    fun steamIsOpen(): Boolean =
        runCatching {
            ProcessHandle.allProcesses().anyMatch { it.info().command().orElse("").endsWith("\\steam.exe", ignoreCase = true) }
        }.getOrDefault(false)
}
