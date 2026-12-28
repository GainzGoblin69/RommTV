package rommtv

import com.sun.jna.Library
import com.sun.jna.Native
import timber.log.Timber
import java.io.File

/**
 * The Steam Controller, without Steam or a driver: see pad/xinput.c. The same files go beside RetroArch, and only
 * while that controller is in use, so every other controller works exactly as it did.
 */
object SteamPad {
    interface Pad : Library {
        @Suppress("FunctionName")
        fun RommSteamPad(): Int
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

    /** Gets a program's folder ready for (or clears it of) the Steam Controller. True if it's ready. */
    fun prepare(program: File, on: Boolean): Boolean =
        runCatching {
            if (on && library() != null) {
                files.forEach { File(folder, it).copyTo(File(program, it), overwrite = true) }
                nameIt(program)
                true
            } else {
                files.forEach { File(program, it).delete() }
                false
            }
        }.onFailure { Timber.w(it, "Couldn't set the Steam Controller up for games") }.getOrDefault(false)

    /** RetroArch's button settings for an Xbox 360 controller, under the Steam Controller's name. */
    private fun nameIt(program: File) {
        val settings = File(program, "autoconfig/xinput")
        val mine = File(settings, "Steam Controller (RomM TV).cfg")
        if (mine.exists()) return
        val xbox = File(settings, "Xbox 360 Wired Controller.cfg").takeIf { it.exists() } ?: return
        mine.writeText(
            xbox.readText()
                .replace(Regex("(?m)^input_device = .*$"), "input_device = \"Steam Controller (RomM TV)\"")
                .replace(Regex("(?m)^input_device_display_name = .*$"), "input_device_display_name = \"Steam Controller\""),
        )
    }

    /** Steam turns the controller into a keyboard and mouse for every other program while it's open. */
    fun steamIsOpen(): Boolean =
        runCatching {
            ProcessHandle.allProcesses().anyMatch { it.info().command().orElse("").endsWith("\\steam.exe", ignoreCase = true) }
        }.getOrDefault(false)
}
