package com.swordfish.lemuroid.app.tv.romm

import android.content.Context
import com.swordfish.lemuroid.lib.library.SystemID
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.romm.RommGameFiles
import com.swordfish.lemuroid.lib.storage.DirectoriesManager
import timber.log.Timber
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * GameCube, Wii and 3DS saves for RomM sync: their emulators keep saves in folders, not one save file per game.
 *
 * 3DS: Citra keeps a copy of the 3DS's SD card in saves/Citra/sdmc. A game's saves are in title/<id>/data, plus
 * extdata/00000000/<id> for games that keep extra data (towns, StreetPass); the id comes from the .3ds file.
 *
 * GameCube: Dolphin keeps its memory card as a folder of .gci files, one per save, under
 * saves/User/GC/<region>/Card A. A game's own saves are the .gci files whose header carries the game's code
 * (the first four letters of its disc ID). They're packed into one zip, so RomM syncs them like any other
 * game's save, and unpacked back into the card folder when a newer copy comes from RomM.
 */
object FolderSaves {
    private const val PREFS = "gamecube_saves"

    /** A fixed time for zip entries, so the same saves always make the same zip (and RomM sees no change). */
    private const val ZIP_TIME = 1_262_304_000_000L

    fun isGameCube(game: Game) = game.systemId == SystemID.GAMECUBE.dbname

    fun isWii(game: Game) = game.systemId == SystemID.WII.dbname

    fun is3ds(game: Game) = game.systemId == SystemID.NINTENDO_3DS.dbname

    /** Games whose saves are handled here instead of as one save file. */
    fun handles(game: Game) = isGameCube(game) || isWii(game) || is3ds(game) || SwitchAddon.isSwitch(game)

    /** Citra's SD card, where 3DS saves live (it uses all-zero console ids). */
    private fun sdRoot(context: Context) =
        File(
            DirectoriesManager(context.applicationContext).getSavesDirectory(),
            "Citra/sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000",
        )

    /** A 3DS game's save folder and extra data folder (titleId: 16 hex digits, e.g. 0004000000086300). */
    private fun threeDsSaves(
        context: Context,
        titleId: String,
    ): List<File> {
        val high = titleId.substring(0, 8)
        val low = titleId.substring(8)
        val extdata = "%08x".format(low.toLong(16) shr 8)
        return listOf(File(sdRoot(context), "title/$high/$low/data"), File(sdRoot(context), "extdata/00000000/$extdata"))
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile }.toList() }
    }

    private fun cardRoot(context: Context) = File(DirectoriesManager(context.applicationContext).getSavesDirectory(), "User/GC")

    /** Dolphin's Wii system memory: saves are in title/<type>/<game code in hex>/data. */
    private fun wiiRoot(context: Context) = File(DirectoriesManager(context.applicationContext).getSavesDirectory(), "User/Wii")

    /** Where a game's saves are packed from and unpacked to. */
    private fun rootFor(
        context: Context,
        game: Game,
    ) = when {
        is3ds(game) -> sdRoot(context)
        isWii(game) -> wiiRoot(context)
        else -> cardRoot(context)
    }

    /**
     * A Wii game's save folders: its code as hex (RMGE -> 524d4745) under disc titles (00010000), and under
     * 00010004 for the few games that install a channel.
     */
    private fun wiiSaves(
        context: Context,
        code: String,
    ): List<File> {
        val hex = code.toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it) }
        return listOf("00010000", "00010004")
            .map { File(wiiRoot(context), "title/$it/$hex/data") }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile }.toList() }
    }

    /** The game's four-letter code, read from its disc (remembered after the first time). */
    fun gameCode(
        context: Context,
        game: Game,
    ): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(game.fileUri, null)?.let { return it }
        val romId = RommSync.romId(game) ?: return null
        val file = RommGameFiles(context).primaryFile(romId) ?: return null
        val code = runCatching { if (is3ds(game)) readTitleId(file) else readCode(file) }.onFailure { Timber.w(it, "Couldn't read the disc ID") }.getOrNull()
        if (code != null) prefs.edit().putString(game.fileUri, code).apply()
        return code
    }

    /** This game's .gci files in the memory card folders, any region. */
    private fun saves(
        context: Context,
        code: String,
    ): List<File> =
        cardRoot(context).walkTopDown().maxDepth(3)
            .filter { it.isFile && it.extension.equals("gci", true) && it.parentFile?.name?.startsWith("Card ") == true }
            .filter { f ->
                runCatching {
                    val head = ByteArray(4)
                    f.inputStream().use { input -> if (input.read(head) == 4) String(head, Charsets.US_ASCII) else null }
                }.getOrNull() == code
            }
            .toList()

    /**
     * Packs this game's saves into [bundle] (its path inside the card root, e.g. "USA/Card A/01-GALE-....gci").
     * Returns false, and removes [bundle], when the game has no saves yet.
     */
    fun pack(
        context: Context,
        game: Game,
        bundle: File,
    ): Boolean {
        if (SwitchAddon.isSwitch(game)) return SwitchAddon.packSave(context, game, bundle)
        val code = gameCode(context, game) ?: return false.also { bundle.delete() }
        val root = rootFor(context, game)
        val files =
            when {
                is3ds(game) -> threeDsSaves(context, code)
                isWii(game) -> wiiSaves(context, code)
                else -> saves(context, code)
            }.sortedBy { it.relativeTo(root).path }
        if (files.isEmpty()) {
            bundle.delete()
            return false
        }
        bundle.parentFile?.mkdirs()
        val temp = File(bundle.parentFile, bundle.name + ".tmp")
        ZipOutputStream(temp.outputStream().buffered()).use { zip ->
            files.forEach { f ->
                val entry = ZipEntry(f.relativeTo(root).path.replace(File.separatorChar, '/'))
                entry.time = ZIP_TIME
                zip.putNextEntry(entry)
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        // Only replace the bundle when the saves actually changed, so its date means "last saved"
        if (!bundle.exists() || !temp.readBytes().contentEquals(bundle.readBytes())) {
            temp.copyTo(bundle, overwrite = true)
            bundle.setLastModified(files.maxOf { it.lastModified() })
        }
        temp.delete()
        return true
    }

    /** Puts saves from a RomM bundle back where Dolphin looks for them (overwriting this game's older copies). */
    fun unpack(
        context: Context,
        game: Game,
        bundle: File,
    ) {
        if (SwitchAddon.isSwitch(game)) return SwitchAddon.unpackSave(context, game, bundle)
        val wii = isWii(game)
        val threeDs = is3ds(game)
        val root = rootFor(context, game)
        val rootPath = root.canonicalPath + File.separator
        ZipInputStream(bundle.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                // GameCube bundles hold only memory card saves; Wii bundles only a game's save folder
                val allowed =
                    when {
                        threeDs -> Regex("^(title/[0-9a-f]{8}/[0-9a-f]{8}/data|extdata/00000000/[0-9a-f]{8})/.+").matches(entry.name)
                        wii -> Regex("^title/0001000[04]/[0-9a-f]{8}/data/.+").matches(entry.name)
                        else -> entry.name.endsWith(".gci", true)
                    }
                if (!allowed) continue
                val dest = File(root, entry.name)
                // Nothing may land outside the card folders
                if (!dest.canonicalPath.startsWith(rootPath)) continue
                dest.parentFile?.mkdirs()
                if (dest.exists()) dest.copyTo(File(dest.parentFile, dest.name + ".bak"), overwrite = true)
                dest.outputStream().use { zip.copyTo(it) }
            }
        }
    }

    // ---- the 3DS title id, from a .3ds (NCSD) file: its first partition's NCCH header

    private fun readTitleId(file: File): String? =
        RandomAccessFile(file, "r").use { raf ->
            fun le(
                bytes: ByteArray,
                at: Int,
                n: Int,
            ): Long = (0 until n).fold(0L) { acc, i -> acc or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }
            val ncsd = readAt(raf, 0, 0x200) ?: return null
            val id: Long? =
                if (String(ncsd, 0x100, 4, Charsets.US_ASCII) == "NCSD") {
                    val partition = le(ncsd, 0x120, 4) * 0x200
                    val ncch = readAt(raf, partition, 0x200)
                    if (ncch != null && String(ncch, 0x100, 4, Charsets.US_ASCII) == "NCCH") le(ncch, 0x118, 8) else le(ncsd, 0x108, 8)
                } else if (String(ncsd, 0x100, 4, Charsets.US_ASCII) == "NCCH") {
                    le(ncsd, 0x118, 8)
                } else {
                    null
                }
            id?.takeIf { it != 0L }?.let { "%016x".format(it) }
        }

    // ---- the disc ID, from any of the formats the app plays

    private val GC_MAGIC = byteArrayOf(0xC2.toByte(), 0x33, 0x9F.toByte(), 0x3D)
    private val WII_MAGIC = byteArrayOf(0x5D, 0x1C, 0x9E.toByte(), 0xA3.toByte())

    private fun readCode(file: File): String? =
        RandomAccessFile(file, "r").use { raf ->
            val magic = ByteArray(4).also { raf.readFully(it) }
            val text = String(magic, Charsets.ISO_8859_1)
            val header =
                when {
                    text == "CISO" -> readAt(raf, 0x8000, 0x20)
                    // WBFS: the disc's header copy starts at the second drive sector (sector size: 2^byte 8)
                    text == "WBFS" -> readAt(raf, 8, 1)?.let { shift -> readAt(raf, 1L shl (shift[0].toInt() and 0x1F), 0x20) }
                    text.startsWith("WIA") || text.startsWith("RVZ") -> readAt(raf, 0x58, 0x20)
                    // GCZ: compressed blocks; the disc header is at the start of the first one
                    magic.contentEquals(byteArrayOf(0x01, 0xC0.toByte(), 0x0B, 0xB1.toByte())) -> gczHeader(raf)
                    else -> readAt(raf, 0, 0x20)
                } ?: return null
            val isGc = header.copyOfRange(0x1C, 0x20).contentEquals(GC_MAGIC)
            val isWii = header.copyOfRange(0x18, 0x1C).contentEquals(WII_MAGIC)
            if (!isGc && !isWii) return null
            String(header, 0, 4, Charsets.US_ASCII).takeIf { code -> code.all { it.isLetterOrDigit() } }
        }

    private fun readAt(
        raf: RandomAccessFile,
        offset: Long,
        length: Int,
    ): ByteArray? {
        if (raf.length() < offset + length) return null
        raf.seek(offset)
        return ByteArray(length).also { raf.readFully(it) }
    }

    private fun gczHeader(raf: RandomAccessFile): ByteArray? {
        val head = readAt(raf, 0, 32) ?: return null
        fun le(
            bytes: ByteArray,
            at: Int,
            n: Int,
        ): Long = (0 until n).fold(0L) { acc, i -> acc or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }
        val numBlocks = le(head, 28, 4).toInt()
        if (numBlocks < 1) return null
        val pointers = readAt(raf, 32, 16.coerceAtMost(8 * numBlocks)) ?: return null
        val dataStart = 32L + numBlocks * 12L
        val first = le(pointers, 0, 8)
        val uncompressed = first and (1L shl 63) != 0L
        val start = first and (1L shl 63).inv()
        val end = if (numBlocks > 1) le(pointers, 8, 8) and (1L shl 63).inv() else le(head, 8, 8)
        val size = (end - start).coerceIn(0L, 1L shl 20).toInt()
        val block = readAt(raf, dataStart + start, size) ?: return null
        if (uncompressed) return block.copyOf(0x20)
        val inflater = Inflater()
        return try {
            inflater.setInput(block)
            val out = ByteArray(0x20)
            var got = 0
            while (got < out.size && !inflater.finished()) {
                val n = inflater.inflate(out, got, out.size - got)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                got += n
            }
            out.takeIf { got == out.size }
        } finally {
            inflater.end()
        }
    }
}
