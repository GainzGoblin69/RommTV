package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import java.io.File
import java.io.RandomAccessFile

/** The DS's own system files. Most games don't need them (the emulator has replacements), but encrypted ones do. */
object DsSystem {
    const val CORE = "melondsds"
    const val FIRMWARE = "nds_firmware.bin"

    /** Gets them from RomM's firmware for the platform, whatever they're called there. */
    fun fetch(client: RommClient, platformId: Int, system: File) {
        if (complete(system)) return
        val files = client.firmware(platformId)
        val found =
            mapOf(
                "bios7.bin" to files.firstOrNull { it.size == 16_384L },
                "bios9.bin" to files.firstOrNull { it.size == 4_096L },
                FIRMWARE to files.firstOrNull { it.size in listOf(131_072L, 262_144L, 524_288L) && "dsi" !in it.fileName.lowercase() },
            )
        // The emulator wants all of them or none
        if (found.values.any { it == null }) return
        found.forEach { (name, file) -> client.download(client.firmwareUrl(file!!), File(system, name)) }
    }

    fun complete(system: File) = listOf("bios7.bin", "bios9.bin", FIRMWARE).all { File(system, it).length() > 0 }

    /** Whether the first part of the game is still encrypted, as on the cartridge. */
    fun isLocked(game: File): Boolean =
        RandomAccessFile(game, "r").use { f ->
            fun number(at: Long): Int {
                f.seek(at)
                return Integer.reverseBytes(f.readInt())
            }
            val start = number(0x20).toLong()
            start >= 0x4000 && number(0x0C) != 0x23232323 && !(number(start) == OPEN && number(start + 0x10) != OPEN)
        }

    /** What decrypted games have there instead. */
    private const val OPEN = -0x18002101
}
