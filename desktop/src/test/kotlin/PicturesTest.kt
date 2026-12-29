import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.loadSvgPainter
import com.swordfish.lemuroid.lib.romm.RommClient
import okhttp3.Request
import rommtv.ui.Svg
import kotlin.test.assertTrue
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.sun.net.httpserver.HttpServer
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommRomDetail
import com.swordfish.lemuroid.lib.romm.RommSave
import com.swordfish.lemuroid.lib.romm.RommSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import rommtv.Activity
import rommtv.Consoles
import rommtv.Dirs
import rommtv.Gamepad
import rommtv.LastSpot
import rommtv.ui.App
import rommtv.ui.AppState
import rommtv.ui.GamePage
import rommtv.ui.Tab
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import kotlin.test.Test

/** Draws each screen to a picture (build/pictures) so its layout can be looked over. Games and art are made up. */
class PicturesTest {
    private fun art(seed: Int, w: Int, h: Int): ByteArray {
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply {
            paint = GradientPaint(0f, 0f, Color.getHSBColor(seed * 0.137f, 0.7f, 0.85f), w.toFloat(), h.toFloat(), Color.getHSBColor(seed * 0.137f + 0.2f, 0.8f, 0.35f))
            fillRect(0, 0, w, h)
            color = Color(255, 255, 255, 60)
            fillOval(w / 5, h / 4, w * 3 / 5, w * 3 / 5)
        }
        return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
    }

    /** RomM's own icon, so these pictures show what people see. */
    private fun realIcon(name: String): ByteArray? =
        runCatching {
            val request = Request.Builder().url("https://raw.githubusercontent.com/rommapp/romm/master/frontend/assets/platforms/$name").build()
            RommClient.http.newCall(request).execute().use { if (it.isSuccessful) it.body!!.bytes() else null }
        }.getOrNull()

    @Test
    fun iconsKeepTheirColors() {
        val real = listOf("nes", "snes", "gb", "gbc", "gba", "n64", "genesis", "gamegear", "psx", "lynx").mapNotNull { name -> realIcon("$name.svg")?.let { name to it } }
        println("Checked ${real.size} of RomM's icons")
        // Some controllers really are black (the Genesis one), but their buttons and labels are not
        for ((name, svg) in real + ("stand-in" to STAND_IN.toByteArray())) {
            val scene = ImageComposeScene(100, 100) { Image(loadSvgPainter(Svg.plain(svg).inputStream(), Density(2f)), null, Modifier.fillMaxSize()) }
            val picture = ImageIO.read(scene.render().encodeToData()!!.bytes.inputStream())
            scene.close()
            val dots = (0 until 100).flatMap { x -> (0 until 100).map { y -> Color(picture.getRGB(x, y), true) } }.filter { it.alpha > 200 }
            val colored = dots.count { maxOf(it.red, it.green, it.blue) > 60 }
            assertTrue(dots.isNotEmpty() && colored * 50 > dots.size, "$name is drawn black: $colored of ${dots.size}")
        }
    }

    @Test
    fun draw() {
        Dirs.base = Files.createTempDirectory("rommtv").toFile()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { x ->
            val path = x.requestURI.path
            val icon = path.endsWith(".svg")
            val bytes =
                if (icon) {
                    realIcon(path.substringAfterLast("/")) ?: STAND_IN.toByteArray()
                } else {
                    art(path.filter { it.isDigit() }.toIntOrNull() ?: 3, if ("shot" in path) 640 else 300, if ("shot" in path) 360 else 400)
                }
            x.responseHeaders.add("Content-Type", if (icon) "image/svg+xml" else "image/jpeg")
            x.sendResponseHeaders(200, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }
        }
        server.start()
        val session = RommSession()
        session.signIn("http://127.0.0.1:${server.address.port}", "x", "pc")

        val names = listOf("Star Courier", "Maple Quest", "Block Party", "Night Harbor", "Turbo Fox", "The Very Long Adventure of a Small Hero", "Moon Garden", "Rail Dash")
        val slugs = Consoles.all.map { it.slugs.first() }
        val roms =
            (0 until 95).map { i ->
                val p = slugs[i % slugs.size]
                RommRom(i, 1, p, p, names[i % names.size] + if (i >= names.size) " ${i / names.size + 1}" else "", "$i.zip", 1_500_000L * (i + 1), "art/$i.jpg", null, emptyList())
            }
        val now = System.currentTimeMillis()
        LastSpot.file(4).writeBytes(art(9, 960, 540))
        val lists = Activity.Lists((4..14).map { Activity.Play(it, now - it * 3_000_000L) }, (40..52).toList(), listOf(2, 9, 17, 23))
        val detail =
            RommRomDetail(
                4, null, "Turbo Fox", "Game Boy Advance",
                "A fast fox runs through eight made-up worlds to win back the moon. Find hidden rooms, race the clock and rescue friends along the way.",
                listOf("Platform", "Adventure"), listOf("Pretend Games"), emptyList(), 1_014_854_400_000, null, "1-2", listOf("USA"),
                18_000, 32_400, 61_200, listOf("shot1.jpg", "shot2.jpg", "shot3.jpg", "shot4.jpg"), emptyList(),
                listOf(
                    RommSave(3, "Turbo Fox.srm", 32_768, "mgba", "autosave", "2026-12-28T04:00:00Z"),
                    RommSave(2, "Turbo Fox before the last boss.srm", 32_768, "mgba", null, "2026-12-20T04:00:00Z"),
                ),
                emptyList(), "gba", "gba", null, 6_000_000,
            )
        val history =
            Activity.History(19_800_000, listOf(Activity.Session(now - 9_000_000, 3_900_000, "RomM TV on DESKTOP"), Activity.Session(now - 95_000_000, 7_200_000, "Phone"), Activity.Session(now - 190_000_000, 8_700_000, "Living room TV")))

        fun picture(name: String, pad: Boolean = false, page: (@Composable (AppState) -> Unit)? = null, set: AppState.() -> Unit = {}) {
            Gamepad.connected = pad
            val state =
                AppState(CoroutineScope(Dispatchers.Default), session).apply {
                    show(roms)
                    this.lists = lists
                    installed = setOf(4, 7, 12)
                }.apply(set)
            ImageComposeScene(1360, 850, Density(1f)) { if (page != null) page(state) else App(state) }.use { scene ->
                for (i in 0..12) {
                    scene.render(i * 250_000_000L)
                    Thread.sleep(150)
                }
                val image = scene.render(4_000_000_000)
                File("build/pictures").mkdirs()
                File("build/pictures/$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            }
        }
        picture("1-signin") { signedIn = false }
        picture("2-home", pad = true) { update = 99 }
        picture("3-platforms") { tab = Tab.PLATFORMS }
        picture("4-console") { console = Consoles.all[4] }
        picture("5-installed") { tab = Tab.INSTALLED }
        picture("6-settings") { tab = Tab.SETTINGS }
        picture("7-search") {
            tab = Tab.SEARCH
            search = "fox"
        }
        picture("8-game", page = { GamePage(it, roms[4], detail to history) }) { results = mapOf(4 to "Your save was synced to RomM.") }
        picture("9-pick", page = { GamePage(it, roms[4], detail to history, startPicking = true) })
        val switch = roms.first { it.platformSlug == "switch" }
        picture("9a-graphics", page = { GamePage(it, switch, detail to history, startGraphics = true) })
        picture("9a-frames", page = { GamePage(it, switch, detail to history, startFrames = true) })
        picture("9b-choice") { conflict = CompletableDeferred() }
        server.stop(0)
    }
}

/** Colored the way RomM's icons are: by a style sheet inside the file. */
private const val STAND_IN =
    """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48"><defs><style>.cls-1, .cls-2 { fill: #000; } .cls-1 { fill: #8FDC4E; }</style></defs><rect class="cls-1" x="6" y="12" width="36" height="24" rx="8"/></svg>"""
