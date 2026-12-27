package rommtv.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jetbrains.skia.Image
import rommtv.Dirs
import java.io.File
import java.util.Collections

/** Cover art, kept on disk after the first look. */
object Covers {
    private val slots = Semaphore(6)
    private val recent: MutableMap<String, ImageBitmap> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>) = size > 150
            },
        )

    fun cached(url: String) = recent[url]

    suspend fun load(session: RommSession, url: String): ImageBitmap? =
        recent[url] ?: slots.withPermit {
            withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(Dirs.covers, url.hashCode().toUInt().toString(16) + "-" + url.length)
                    if (file.length() == 0L) {
                        val request = Request.Builder().url(url)
                        // Your sign-in only ever goes to your own server
                        if (url.startsWith(session.serverUrl + "/")) session.token?.let { request.header("Authorization", "Bearer $it") }
                        val bytes = RommClient.http.newCall(request.build()).execute().use { if (it.isSuccessful) it.body!!.bytes() else null }
                        file.writeBytes(bytes ?: return@runCatching null)
                    }
                    Image.makeFromEncoded(file.readBytes()).toComposeImageBitmap().also { recent[url] = it }
                }.getOrNull()
            }
        }
}

@Composable
fun Cover(session: RommSession, url: String?, modifier: Modifier) {
    val image by produceState(url?.let { Covers.cached(it) }, url) { value = url?.let { Covers.load(session, it) } }
    image?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) }
}
