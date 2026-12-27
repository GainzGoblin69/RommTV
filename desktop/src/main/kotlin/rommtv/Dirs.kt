package rommtv

import java.io.File

/** Everything the app keeps is under one folder: %LOCALAPPDATA%\RomM TV. */
object Dirs {
    val isWindows = System.getProperty("os.name").startsWith("Windows")

    @Volatile
    var base: File =
        File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "RomM TV").apply { mkdirs() }

    val games get() = File(base, "games").apply { mkdirs() }
    val saves get() = File(base, "saves").apply { mkdirs() }
    val retroArch get() = File(base, "retroarch").apply { mkdirs() }
    val temp get() = File(base, "temp").apply { mkdirs() }
    val covers get() = File(base, "covers").apply { mkdirs() }

    /** A file name Windows accepts: servers on Linux allow characters it doesn't. */
    fun safeName(name: String): String =
        name.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_").trimEnd('.', ' ').ifBlank { "game" }
}
