package rommtv

import com.swordfish.lemuroid.lib.romm.RommDisc
import com.swordfish.lemuroid.lib.romm.RommException
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A save that's several files, as the one file RomM keeps. Packed the way FolderSaves does it in the Android app. */
object FolderPack {
    /** The same time for every file, so the same saves always make the same bundle. */
    private const val ZIP_TIME = 1_262_304_000_000L

    private fun contents(files: Map<String, File>) = files.mapValues { (_, f) -> CRC32().apply { update(f.readBytes()) }.value }

    /** Packs [files] (by their names in the bundle) into [bundle], or deletes it when there are none. */
    fun pack(files: Map<String, File>, bundle: File) {
        if (files.isEmpty()) {
            bundle.delete()
            return
        }
        // Left alone when nothing changed, so the same save stays the same file everywhere
        if (bundle.exists() && runCatching { RommDisc.contents(bundle) }.getOrNull() == contents(files)) return
        val temp = File(bundle.path + ".tmp").apply { parentFile.mkdirs() }
        ZipOutputStream(temp.outputStream().buffered()).use { zip ->
            for ((name, file) in files.toSortedMap()) {
                zip.putNextEntry(ZipEntry(name).apply { time = ZIP_TIME })
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        temp.copyTo(bundle, overwrite = true)
        temp.delete()
        bundle.setLastModified(files.values.maxOf { it.lastModified() })
    }

    /** Puts what's in [bundle] in [root] in place of [mine], which go to [backup]. Names that aren't [allowed] are left out. */
    fun unpack(bundle: File, root: File, mine: Map<String, File>, allowed: Regex, backup: File) {
        if (bundle.length() == 0L) return
        val incoming = RommDisc.contents(bundle).filterKeys { allowed.matches(it) && ".." !in it }
        if (incoming.isEmpty()) throw RommException("The save from RomM isn't one for this game")
        if (incoming == contents(mine)) return
        // Read completely first: a broken file must never touch the save that's there
        val fresh = ZipFile(bundle).use { z -> incoming.keys.associateWith { z.getInputStream(z.getEntry(it)).readBytes() } }
        backup.deleteRecursively()
        mine.forEach { (name, file) -> file.copyTo(File(backup, name).apply { parentFile.mkdirs() }, overwrite = true) }
        mine.values.forEach { it.delete() }
        fresh.forEach { (name, bytes) -> File(root, name).apply { parentFile.mkdirs() }.writeBytes(bytes) }
    }
}
