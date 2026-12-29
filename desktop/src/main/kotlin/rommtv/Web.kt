package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.File

object Web {
    /** A plain download: RommClient's own would send your RomM sign-in along. */
    fun fetch(url: String, dest: File, what: String, onProgress: (Long, Long) -> Unit) {
        val part = File(dest.path + ".part")
        RommClient.http.newCall(Request.Builder().url(url.toHttpUrl()).build()).execute().use { r ->
            if (!r.isSuccessful) throw RommException("$what's download site answered with error ${r.code}", r.code)
            val total = r.body!!.contentLength()
            r.body!!.byteStream().use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                    if (total > 0 && done != total) throw RommException("The $what download stopped early. Try again.")
                }
            }
        }
        dest.delete()
        if (!part.renameTo(dest)) throw RommException("Couldn't save ${dest.name}")
    }
}
