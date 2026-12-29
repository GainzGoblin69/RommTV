package rommtv

import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommRom
import java.io.File
import java.io.RandomAccessFile

/** PSP and 3DS: played in RetroArch like most consoles, but their saves are folders, like the console's own memory. */
class FolderGames(private val retroArch: RetroArch) : OwnProgram {
    override val note: String? = null

    private fun console(rom: RommRom) = Consoles.find(rom.platformSlug, rom.platformFsSlug)!!

    override fun ensure(rom: RommRom, onStep: (String, Long, Long) -> Unit) = retroArch.ensure(console(rom), onStep)

    /** Every game has a save folder of its own on this PC, so everything in it is this game's. */
    private fun saveDir(rom: RommRom) = File(Dirs.saves, rom.id.toString())

    private fun root(rom: RommRom) = File(saveDir(rom), console(rom).folder!!.path)

    private fun saves(rom: RommRom): Map<String, File> {
        val root = root(rom)
        val allowed = console(rom).folder!!.saves
        return root.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(root).invariantSeparatorsPath }.filterKeys { allowed.matches(it) }
    }

    override fun pack(rom: RommRom, game: File, bundle: File) = FolderPack.pack(saves(rom), bundle)

    override fun unpack(rom: RommRom, game: File, bundle: File) =
        FolderPack.unpack(bundle, root(rom), saves(rom), console(rom).folder!!.saves, File(Dirs.base, "save-backups/${rom.id}"))

    override fun controllers(rom: RommRom): String? = null

    override fun run(rom: RommRom, game: File, whilePlaying: (Process) -> Unit) {
        val started = System.currentTimeMillis()
        try {
            retroArch.run(console(rom), game, saveDir(rom), whilePlaying)
        } catch (e: RommException) {
            if (System.currentTimeMillis() - started < 30_000 && runCatching { isLocked(game) }.getOrDefault(false)) {
                throw RommException("This 3DS file is still encrypted, and the emulator only plays decrypted ones")
            }
            throw e
        }
    }

    companion object {
        /** Whether a 3DS game is encrypted, as its header says. */
        fun isLocked(game: File): Boolean =
            RandomAccessFile(game, "r").use { f ->
                fun text(at: Long) = ByteArray(4).also { f.seek(at); f.readFully(it) }.toString(Charsets.US_ASCII)

                fun number(at: Long): Long {
                    f.seek(at)
                    return Integer.reverseBytes(f.readInt()).toLong() and 0xFFFFFFFFL
                }
                val start = if (text(0x100) == "NCSD") number(0x120) * 0x200 else 0L
                if (text(start + 0x100) != "NCCH") return false
                f.seek(start + 0x18F)
                f.read() and 4 == 0
            }
    }
}
