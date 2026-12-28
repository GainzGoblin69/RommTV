package rommtv

import java.io.File

/**
 * Everything the app keeps is under one folder: %LOCALAPPDATA%\RomM TV Data. Not "RomM TV": that's where Windows
 * installs the program itself, and updating or uninstalling may clear it.
 */
object Dirs {
    val isWindows = System.getProperty("os.name").startsWith("Windows")

    private val home = File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"))

    @Volatile
    var base: File = File(home, "RomM TV Data").apply { mkdirs() }

    /** The first versions kept everything beside the program. Moves it over, once. */
    fun moveOldData(from: File = File(home, "RomM TV")) {
        for (name in listOf("saves", "states", "pending.json", "session.json", "library.json", "games", "retroarch", "covers")) {
            val old = File(from, name)
            val new = File(base, name)
            if (!old.exists()) continue
            // The folders are made on first use, so an empty one doesn't count as already moved
            if (new.isDirectory && new.list().isNullOrEmpty()) new.delete()
            if (!new.exists() && !old.renameTo(new)) old.copyRecursively(new, overwrite = false)
        }
    }

    val games get() = File(base, "games").apply { mkdirs() }
    val saves get() = File(base, "saves").apply { mkdirs() }
    val retroArch get() = File(base, "retroarch").apply { mkdirs() }
    val temp get() = File(base, "temp").apply { mkdirs() }
    val spots get() = File(base, "spots").apply { mkdirs() }
    val covers get() = File(base, "covers").apply { mkdirs() }

    /** A file name Windows accepts: servers on Linux allow characters it doesn't. */
    fun safeName(name: String): String =
        name.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_").trimEnd('.', ' ').ifBlank { "game" }
}
