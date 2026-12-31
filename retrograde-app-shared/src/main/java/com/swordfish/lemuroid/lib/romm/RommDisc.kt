package com.swordfish.lemuroid.lib.romm

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.ZipInputStream

/** Reads which game a GameCube, Wii, 3DS or PSP file is, to find its saves. Used by both the Android and the Windows app. */
object RommDisc {
    private val GC_MAGIC = byteArrayOf(0xC2.toByte(), 0x33, 0x9F.toByte(), 0x3D)
    private val WII_MAGIC = byteArrayOf(0x5D, 0x1C, 0x9E.toByte(), 0xA3.toByte())
    private val GCZ_MAGIC = byteArrayOf(0x01, 0xC0.toByte(), 0x0B, 0xB1.toByte())

    /** The four-letter code of a GameCube or Wii disc, in any of the formats the apps play. */
    fun code(file: File): String? =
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
                    magic.contentEquals(GCZ_MAGIC) -> gczHeader(raf)
                    else -> readAt(raf, 0, 0x20)
                } ?: return null
            val isGc = header.copyOfRange(0x1C, 0x20).contentEquals(GC_MAGIC)
            val isWii = header.copyOfRange(0x18, 0x1C).contentEquals(WII_MAGIC)
            if (!isGc && !isWii) return null
            String(header, 0, 4, Charsets.US_ASCII).takeIf { code -> code.all { it.isLetterOrDigit() } }
        }

    /** The title id of a .3ds (NCSD) file, from its first partition's NCCH header. */
    fun titleId(file: File): String? =
        RandomAccessFile(file, "r").use { raf ->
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

    private val PSP_DISC = Regex("([A-Z]{4})-(\\d{5})\\|")
    private val PSP_ID = Regex("[A-Z]{4}\\d{5}")

    /** A PSP game's ID (like ULUS10041), which its save folders' names start with. Null when the file doesn't say. */
    fun pspId(file: File): String? =
        RandomAccessFile(file, "r").use { raf ->
            val magic = String(readAt(raf, 0, 4) ?: return null, Charsets.ISO_8859_1)
            if (magic == "\u0000PBP") {
                // Its description, between two of the addresses at the start
                val from = le(readAt(raf, 8, 4) ?: return null, 0, 4)
                val to = le(readAt(raf, 12, 4) ?: return null, 0, 4)
                val about = readAt(raf, from, (to - from).coerceIn(0, 65_536).toInt()) ?: return null
                return PSP_ID.find(String(about, Charsets.ISO_8859_1))?.value
            }
            // A disc says it near its start, in the volume's description and in UMD_DATA.BIN
            val start = if (magic == "CISO") csoStart(raf) else readAt(raf, 0, minOf(PSP_START.toLong(), raf.length()).toInt())
            PSP_DISC.find(String(start ?: return null, Charsets.ISO_8859_1))?.let { it.groupValues[1] + it.groupValues[2] }
        }

    /** The game's title in a PSP save folder's PARAM.SFO: a list of names and values. Null when it can't be read. */
    fun pspSaveTitle(sfo: File): String? =
        runCatching {
            val b = sfo.readBytes()
            if (b.size > 1_000_000 || le(b, 0, 4) != 0x46535000L) return null
            val names = le(b, 8, 4).toInt()
            val values = le(b, 12, 4).toInt()
            for (i in 0 until le(b, 16, 4).toInt()) {
                val at = 20 + 16 * i
                val name = names + le(b, at, 2).toInt()
                if (String(b, name, 6, Charsets.US_ASCII) != "TITLE\u0000") continue
                val from = values + le(b, at + 12, 4).toInt()
                return String(b, from, le(b, at + 4, 4).toInt(), Charsets.UTF_8).trimEnd('\u0000').trim()
            }
            null
        }.getOrNull()

    /** Whether two spellings of a game's title are the same, whatever the capitals, spaces and signs. */
    fun sameTitle(
        a: String,
        b: String,
    ): Boolean {
        fun plain(t: String) = t.replace(Regex("\\([^)]*\\)|\\[[^]]*]"), "").lowercase().filter { it.isLetterOrDigit() }
        return plain(a).let { it.isNotEmpty() && it == plain(b) }
    }

    private const val PSP_START = 1024 * 1024

    /** The start of a CSO, unpacked: blocks compressed one by one, after a list of where each begins. */
    private fun csoStart(raf: RandomAccessFile): ByteArray? {
        val head = readAt(raf, 0, 0x18) ?: return null
        val block = le(head, 16, 4).toInt().takeIf { it in 512..65_536 } ?: return null
        val shift = head[21].toInt() and 0x1F
        val count = minOf(PSP_START.toLong(), le(head, 8, 8)).toInt() / block
        val index = readAt(raf, 0x18, 4 * (count + 1)) ?: return null
        val out = java.io.ByteArrayOutputStream()
        for (i in 0 until count) {
            val at = le(index, 4 * i, 4)
            val from = (at and 0x7FFFFFFF) shl shift
            val size = (((le(index, 4 * i + 4, 4) and 0x7FFFFFFF) shl shift) - from).coerceIn(0L, 2L * block).toInt()
            val data = readAt(raf, from, size) ?: return null
            if (at and 0x80000000L != 0L) {
                out.write(data, 0, minOf(size, block))
                continue
            }
            val inflater = Inflater(true)
            try {
                inflater.setInput(data)
                val plain = ByteArray(block)
                var got = 0
                while (got < block && !inflater.finished()) {
                    val n = inflater.inflate(plain, got, block - got)
                    if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                    got += n
                }
                out.write(plain)
            } finally {
                inflater.end()
            }
        }
        return out.toByteArray()
    }

    /** What's in a zip, whichever program packed it: the same files come out as different zips on different devices. */
    fun contents(zip: File): Map<String, Long> =
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            val found = mutableMapOf<String, Long>()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val entry = z.nextEntry ?: break
                if (entry.isDirectory) continue
                val crc = CRC32()
                while (true) {
                    val n = z.read(buffer)
                    if (n < 0) break
                    crc.update(buffer, 0, n)
                }
                found[entry.name] = crc.value
            }
            found
        }

    private fun le(
        bytes: ByteArray,
        at: Int,
        n: Int,
    ): Long = (0 until n).fold(0L) { acc, i -> acc or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }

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
