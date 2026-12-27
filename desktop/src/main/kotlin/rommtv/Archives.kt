package rommtv

import net.sf.sevenzipjbinding.ExtractAskMode
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IArchiveExtractCallback
import net.sf.sevenzipjbinding.IInArchive
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/** Unpacks .zip and .7z files. */
object Archives {
    /** [target] says where an entry (its path inside the archive) goes, or null to leave it out. */
    fun extract(archive: File, target: (String) -> File?) {
        // 7-Zip's own code needs far more stack than Java threads have: on a normal one, RetroArch's archive crashes it
        var problem: Throwable? = null
        val worker = Thread(null, { runCatching { unpack(archive, target) }.onFailure { problem = it } }, "unpack", 256L * 1024 * 1024)
        worker.start()
        worker.join()
        problem?.let { throw IOException("Couldn't unpack ${archive.name}: ${it.message}", it) }
    }

    private fun unpack(archive: File, target: (String) -> File?) {
        RandomAccessFile(archive, "r").use { raf ->
            SevenZip.openInArchive(null, RandomAccessFileInStream(raf)).use { open ->
                val out = Extractor(open, target)
                open.extract(null, false, out)
                out.failed?.let { throw IOException("Couldn't unpack $it from ${archive.name}") }
            }
        }
    }

    private class Extractor(val archive: IInArchive, val target: (String) -> File?) : IArchiveExtractCallback {
        var failed: String? = null
        private var current: OutputStream? = null
        private var name = ""

        override fun getStream(index: Int, mode: ExtractAskMode): ISequentialOutStream? {
            if (mode != ExtractAskMode.EXTRACT || archive.getProperty(index, PropID.IS_FOLDER) == true) return null
            name = archive.getStringProperty(index, PropID.PATH).orEmpty()
            val file = target(name) ?: return null
            file.parentFile.mkdirs()
            val stream = file.outputStream().buffered(256 * 1024)
            current = stream
            return ISequentialOutStream { data ->
                stream.write(data)
                data.size
            }
        }

        override fun prepareOperation(mode: ExtractAskMode) = Unit

        override fun setOperationResult(result: ExtractOperationResult) {
            val open = current ?: return
            current = null
            open.close()
            if (result != ExtractOperationResult.OK && failed == null) failed = name
        }

        override fun setTotal(total: Long) = Unit

        override fun setCompleted(complete: Long) = Unit
    }

    /** Where [path] lands under [root], refusing names that would escape it. */
    fun inside(root: File, path: String): File? {
        val file = File(root, path.replace('\\', '/').trimStart('/')).canonicalFile
        return file.takeIf { it.path.startsWith(root.canonicalPath + File.separator) }
    }
}
