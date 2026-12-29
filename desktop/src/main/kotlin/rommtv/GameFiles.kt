package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommExtras
import com.swordfish.lemuroid.lib.romm.RommRom
import java.io.File

/** Downloads games from RomM into games/<id>/, following RommGameFiles in the Android app. */
class GameFiles(private val client: RommClient) {
    private fun dir(romId: Int) = File(Dirs.games, romId.toString())

    fun isInstalled(romId: Int) = primary(romId) != null

    /** The file to start, once the game is downloaded. */
    fun primary(romId: Int): File? {
        val marker = File(dir(romId), READY).takeIf { it.exists() } ?: return null
        return File(dir(romId), marker.readText().trim()).takeIf { it.isFile }
    }

    fun remove(romId: Int) {
        dir(romId).deleteRecursively()
    }

    /** A game's files whose entry was removed from RomM, so nothing else in the app shows it. */
    data class Leftover(val romId: Int, val name: String, val size: Long)

    fun leftovers(known: Set<Int>): List<Leftover> =
        Dirs.games.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { dir ->
            val id = dir.name.toIntOrNull()?.takeIf { it !in known } ?: return@mapNotNull null
            val files = dir.walkTopDown().filter { it.isFile }.toList()
            val size = files.sumOf { it.length() }.takeIf { it > 0 } ?: return@mapNotNull null
            val name =
                runCatching { File(dir, TITLE).readText().trim() }.getOrNull()?.ifBlank { null }
                    ?: files.maxByOrNull { it.length() }!!.name.removeSuffix(".part").substringBeforeLast('.')
            Leftover(id, name, size)
        }.sortedByDescending { it.size }

    /** Keeps a downloaded game's title with its files, to show it by name if it's removed from RomM later. */
    fun rememberTitle(rom: RommRom) {
        val file = File(dir(rom.id), TITLE)
        runCatching { if (isInstalled(rom.id) && (!file.exists() || file.readText() != rom.title)) file.writeText(rom.title) }
    }

    fun prepare(rom: RommRom, console: Console, onProgress: (Long, Long) -> Unit): File {
        primary(rom.id)?.let { return it }
        val dir = dir(rom.id).apply { mkdirs() }
        // A Switch game's updates and DLC are fetched apart from it (see RommExtras)
        val mine = if (console.isSwitch) rom.files.filterNot { RommExtras.isExtra(it) } else rom.files
        val files = mine.filter { it.isTopLevel }.ifEmpty { mine }.filter { it.size > 0 }
        if (files.isEmpty()) throw RommException("RomM lists no files for this game")
        val total = files.sumOf { it.size }
        val have = files.sumOf { f -> Dirs.safeName(f.fileName).let { maxOf(File(dir, it).length(), File(dir, "$it.part").length()) } }
        val packed = !console.keepZipped && files.any { File(it.fileName).extension.lowercase() in ARCHIVES }
        val needed = (if (packed) total * 2 else total) - have + 200_000_000
        if (dir.usableSpace < needed) {
            throw RommException("Not enough space on this PC: this game needs about ${needed / 1_000_000} MB free")
        }
        var before = 0L
        for (f in files) {
            val dest = File(dir, Dirs.safeName(f.fileName))
            if (dest.length() != f.size) {
                client.downloadResuming(client.romFileUrl(f.id, f.fileName), dest, f.size) { done, _ -> onProgress(before + done, total) }
            }
            check(dest, f.size)
            before += f.size
            onProgress(before, total)
        }
        if (!console.keepZipped) {
            dir.listFiles()!!.filter { it.extension.lowercase() in ARCHIVES }.forEach { archive ->
                val unpacked = File(dir, "unpacking")
                Archives.extract(archive, unpacked)
                unpacked.walkTopDown().filter { it.isFile }.toList().forEach { file ->
                    val dest = File(dir, file.name)
                    dest.delete()
                    if (!file.renameTo(dest)) throw RommException("Couldn't put ${file.name} in place")
                }
                unpacked.deleteRecursively()
                archive.delete()
            }
        }
        val primary = choose(dir, console) ?: throw RommException("None of this game's files can be played as ${console.name}")
        File(dir, READY).writeText(primary.name)
        return primary
    }

    private fun check(file: File, size: Long) {
        val head = file.inputStream().use { String(it.readNBytes(64), Charsets.ISO_8859_1) }.trimStart().lowercase()
        val problem =
            when {
                file.length() != size -> "The download of ${file.name} was incomplete. Try again."
                head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("{\"detail\"") ->
                    "The server sent a web page instead of ${file.name}. Check the RomM server address."
                else -> return
            }
        file.delete()
        throw RommException(problem)
    }

    /** A disc list or cue sheet first, else the largest file this console plays. */
    private fun choose(dir: File, console: Console): File? {
        val playable = dir.listFiles()!!.filter { it.isFile && it.extension.lowercase() in console.extensions }
        for (ext in listOf("m3u", "cue", "chd", "pbp", "iso")) playable.firstOrNull { it.extension.equals(ext, true) }?.let { return it }
        return playable.maxByOrNull { it.length() }
    }

    private companion object {
        const val READY = ".ready"
        const val TITLE = ".title"
        val ARCHIVES = setOf("zip", "7z")
    }
}
