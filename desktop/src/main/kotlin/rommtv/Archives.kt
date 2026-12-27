package rommtv

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Unpacks .zip files with Java, and .7z files with 7-Zip's own small program (7zr.exe, included in the app). */
object Archives {
    /** Unpacks [archive] into [into], which is emptied first, keeping its folders. */
    fun extract(archive: File, into: File) {
        into.deleteRecursively()
        into.mkdirs()
        if (archive.extension.equals("7z", true)) unpack7z(archive, into) else unzip(archive, into)
    }

    private fun unzip(archive: File, into: File) {
        val root = into.canonicalPath + File.separator
        ZipFile(archive).use { zip ->
            for (entry in zip.entries()) {
                if (entry.isDirectory) continue
                val path = entry.name.replace('\\', '/').split('/').filter { it.isNotBlank() && it != "." }.joinToString("/") { if (it == "..") it else Dirs.safeName(it) }
                val file = File(into, path).canonicalFile
                if (!file.path.startsWith(root)) throw IOException("${archive.name} has a file with an unsafe name")
                file.parentFile.mkdirs()
                zip.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
            }
        }
    }

    private fun unpack7z(archive: File, into: File) {
        val log = File(Dirs.temp, "7z.txt")
        val process =
            ProcessBuilder(tool().path, "x", "-y", "-bd", "-o${into.path}", "--", archive.path)
                .redirectErrorStream(true).redirectOutput(log).start()
        process.outputStream.close()
        val code = process.waitFor()
        // 1 is only a warning
        if (code > 1) throw IOException("Couldn't unpack ${archive.name} (7-Zip error $code)")
    }

    private fun tool(): File {
        val bytes = Archives::class.java.getResource("/7zr.exe")!!.readBytes()
        val file = File(Dirs.base, "7zr.exe")
        if (file.length() != bytes.size.toLong()) file.writeBytes(bytes)
        return file
    }
}
