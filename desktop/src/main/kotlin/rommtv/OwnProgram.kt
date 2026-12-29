package rommtv

import com.swordfish.lemuroid.lib.romm.RommRom
import java.io.File

/** What plays the consoles RetroArch doesn't: each in its own program, with saves that are folders, packed into one file for RomM. */
interface OwnProgram {
    /** Gets the program and what it needs. */
    fun ensure(rom: RommRom, onStep: (String, Long, Long) -> Unit)

    /** Gets what goes with the game: its updates and DLC. */
    fun extras(rom: RommRom, game: File, onStep: (String, Long, Long) -> Unit) {}

    /** Packs the game's save into [bundle], or deletes [bundle] if there's no save yet. */
    fun pack(rom: RommRom, game: File, bundle: File)

    /** Puts [bundle] in place as the game's save, unless it already is. */
    fun unpack(rom: RommRom, game: File, bundle: File)

    /** Has Joy-Cons be what this game wants. Returns a problem to mention, or null. */
    fun controllers(rom: RommRom): String?

    /** Runs the game and waits until you quit. */
    fun run(rom: RommRom, game: File, whilePlaying: (Process) -> Unit = {})

    /** Something to mention after the game. */
    val note: String?
}
