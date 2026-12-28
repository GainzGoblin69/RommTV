package rommtv.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.loadSvgPainter
import androidx.compose.ui.unit.Density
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

/** Pictures from RomM (covers, screenshots, console icons), kept on disk after the first look. */
object Covers {
    private val slots = Semaphore(8)
    private val recent: MutableMap<String, Painter> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Painter>(64, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Painter>) = size > 160
            },
        )

    /** Addresses that gave no picture, so scrolling past doesn't ask again and again. */
    private val missing: MutableSet<String> = Collections.synchronizedSet(HashSet())

    fun cached(url: String) = recent[url]

    /** The first of [urls] that has a picture. */
    suspend fun load(session: RommSession, urls: List<String>): Painter? = urls.firstNotNullOfOrNull { load(session, it) }

    private suspend fun load(session: RommSession, url: String): Painter? =
        recent[url] ?: if (url in missing) null else slots.withPermit {
            withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(Dirs.covers, url.hashCode().toUInt().toString(16) + "-" + url.length)
                    if (file.length() == 0L) {
                        val request = Request.Builder().url(url)
                        // Your sign-in only ever goes to your own server
                        if (url.startsWith(session.serverUrl + "/")) session.token?.let { request.header("Authorization", "Bearer $it") }
                        val bytes =
                            RommClient.http.newCall(request.build()).execute().use { r ->
                                // A missing file can come back as RomM's web page
                                val page = r.header("Content-Type").orEmpty().startsWith("text/html")
                                if (r.isSuccessful && !page) r.body!!.bytes() else null.also { if (r.code == 404 || page) missing += url }
                            }
                        file.writeBytes(bytes ?: return@runCatching null)
                    }
                    runCatching { decode(file, url.endsWith(".svg")) }.onFailure { file.delete() }.getOrThrow().also { recent[url] = it }
                }.getOrNull()
            }
        }

    private fun decode(file: File, svg: Boolean): Painter =
        if (svg) loadSvgPainter(Svg.plain(file.readBytes()).inputStream(), Density(2f)) else BitmapPainter(bitmap(file))

    fun bitmap(file: File): ImageBitmap = Image.makeFromEncoded(file.readBytes()).toComposeImageBitmap()
}

@Composable
fun Picture(session: RommSession, urls: List<String>, modifier: Modifier, scale: ContentScale = ContentScale.Crop, alpha: Float = 1f) {
    val image by produceState(urls.firstNotNullOfOrNull { Covers.cached(it) }, urls) { value = Covers.load(session, urls) }
    image?.let { Image(it, null, modifier, Alignment.Center, scale, alpha) }
}

@Composable
fun Cover(session: RommSession, url: String?, modifier: Modifier) = Picture(session, listOfNotNull(url), modifier)
