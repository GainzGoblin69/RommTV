package com.swordfish.lemuroid.lib.romm

import java.io.File

/**
 * Updates and DLC for Switch games, which RomM keeps with the game (in its "update" and "dlc" folders). They're
 * kept beside the downloaded game, never mixed with it, and the Switch add-on reads them from there.
 */
object RommExtras {
    const val UPDATE = "update"
    const val DLC = "dlc"

    private val PLAYABLE = setOf("nsp", "nsz", "xci", "xcz")
    private val TITLE_ID = Regex("""\[([0-9A-Fa-f]{16})]""")
    private val TAG = Regex("""[\[(](UPD|UPDATE|DLC)[\])]""", RegexOption.IGNORE_CASE)
    private val NUMBER = Regex("""\[v(\d+)]""", RegexOption.IGNORE_CASE)
    private val DOTTED = Regex("""(?<![\d.])v?(\d+(?:\.\d+){1,3})(?![\d.])""", RegexOption.IGNORE_CASE)

    /** [UPDATE], [DLC], or null for the game itself. Goes by RomM's folder first, then by how such files are usually named. */
    fun kind(file: RommRomFile): String? {
        when (file.category?.lowercase()) {
            UPDATE -> return UPDATE
            DLC -> return DLC
        }
        TAG.find(file.fileName)?.let { return if (it.groupValues[1].equals("DLC", true)) DLC else UPDATE }
        // A game's id ends in 000, its update's in 800, and anything else is DLC
        val id = TITLE_ID.find(file.fileName)?.groupValues?.get(1) ?: return null
        return if (id.endsWith("000")) null else if (id.endsWith("800")) UPDATE else DLC
    }

    fun isExtra(file: RommRomFile) = kind(file) != null

    /** The files to have for a game: all of its DLC, and only its newest update when their names say which that is. */
    fun wanted(files: List<RommRomFile>): List<Pair<String, RommRomFile>> {
        val extras = files.filter { it.size > 0 && File(it.fileName).extension.lowercase() in PLAYABLE }.mapNotNull { f -> kind(f)?.let { it to f } }
        val (updates, dlc) = extras.partition { it.first == UPDATE }
        return newest(updates) + dlc
    }

    private fun newest(updates: List<Pair<String, RommRomFile>>): List<Pair<String, RommRomFile>> {
        if (updates.size < 2) return updates
        val numbers = updates.map { (_, f) -> NUMBER.find(f.fileName)?.groupValues?.get(1)?.toLongOrNull() }
        if (numbers.none { it == null }) return listOf(updates[numbers.indexOf(numbers.maxByOrNull { it!! })])
        val versions = updates.map { (_, f) -> DOTTED.find(f.fileName.substringBeforeLast('.'))?.groupValues?.get(1)?.split('.')?.map { it.toInt() } }
        if (versions.none { it == null }) {
            val best =
                versions.indices.maxWithOrNull { a, b ->
                    (0 until 4).map { (versions[a]!!.getOrElse(it) { 0 }).compareTo(versions[b]!!.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0
                }!!
            return listOf(updates[best])
        }
        // Can't tell: the add-on reads the version inside each one, and uses the newest
        return updates
    }

    private fun folder(game: File) = File(game, "extras")

    private fun safe(name: String) = name.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_").trimEnd('.', ' ')

    /** The updates ([UPDATE]) or DLC ([DLC]) downloaded for the game in [game]. */
    fun have(
        game: File,
        kind: String,
    ): List<File> =
        File(folder(game), kind).listFiles().orEmpty().filter { it.isFile && it.extension.lowercase() in PLAYABLE }.sortedBy { it.name }

    fun folder(
        game: File,
        kind: String,
    ) = File(folder(game), kind)

    /**
     * Gets what's missing for the game in [game], and clears out what's no longer on the server (an older update,
     * once the newer one is here). Without a connection, what's there is used. Blocking.
     */
    fun sync(
        client: RommClient,
        romId: Int,
        game: File,
        onProgress: (Long, Long) -> Unit,
    ) {
        val wanted = wanted(client.romFiles(romId)).map { (kind, f) -> f to File(File(folder(game), kind), safe(f.fileName)) }
        val missing = wanted.filter { (f, dest) -> dest.length() != f.size }
        val total = missing.sumOf { it.first.size }
        val needed = total - missing.sumOf { (_, dest) -> File(dest.path + ".part").length() }
        if (missing.isNotEmpty() && game.usableSpace < needed + 100_000_000) {
            throw RommException("not enough space: the update and DLC need about ${(needed + 100_000_000) / 1_000_000} MB free")
        }
        var before = 0L
        for ((f, dest) in missing) {
            dest.parentFile!!.mkdirs()
            client.downloadResuming(client.romFileUrl(f.id, f.fileName), dest, f.size) { done, _ -> onProgress(before + done, total) }
            if (dest.length() != f.size) {
                dest.delete()
                throw RommException("${f.fileName} came back incomplete")
            }
            before += f.size
        }
        val keep = wanted.map { it.second }.toSet()
        folder(game).walkTopDown().filter { it.isFile && it !in keep }.toList().forEach { it.delete() }
    }
}
