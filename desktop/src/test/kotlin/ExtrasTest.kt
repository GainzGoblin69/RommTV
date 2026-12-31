import com.sun.net.httpserver.HttpServer
import com.swordfish.lemuroid.lib.romm.Contracts
import com.swordfish.lemuroid.lib.romm.ContractNews
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommSession
import org.junit.jupiter.api.Assumptions.assumeTrue
import rommtv.Dirs
import rommtv.Edge
import rommtv.GameSound
import rommtv.Guide
import rommtv.MenuMusic
import rommtv.MusicFolder
import java.awt.Rectangle
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Contracts, the game guide and music, each against a stand-in for the place it gets things from. */
class ExtrasTest {
    private fun server(answer: (path: String, query: String, password: String?) -> Triple<Int, String, ByteArray>): HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/") { x ->
                val (code, kind, bytes) = answer(x.requestURI.path, x.requestURI.query.orEmpty(), x.requestHeaders.getFirst("PW"))
                x.responseHeaders.set("Content-Type", kind)
                x.sendResponseHeaders(code, bytes.size.toLong())
                x.responseBody.use { it.write(bytes) }
            }
            start()
        }

    private fun until(what: String, seconds: Int = 30, state: () -> Any? = { "" }, ready: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ready()) {
            assertTrue(System.currentTimeMillis() < end, "$what. Now: ${state()}")
            Thread.sleep(100)
        }
    }

    /** From the challenge to the end, by the same rules as on the phone. */
    @Test
    fun contractsFollowTheRules() {
        Dirs.base = Files.createTempDirectory("romm contracts").toFile()
        val romm = FakeRomm(ByteArray(10))
        val ra = FakeRa()
        val before = RaWeb.site
        RaWeb.site = ra.url
        try {
            val client = RommClient(RommSession().apply { signIn(romm.url, "secret", "pc-1") })
            Contracts.romm = { client }
            Contracts.folder = { Dirs.base }
            val starting = Contracts.startingProgress("web-key", 55, listOf("Tester", "Friendly"))
            assertEquals(1, starting.getValue("Tester").earned)
            Contracts.create("Tester", listOf("Friendly"), 7, 55, "Turbo Fox", "Game Boy", null, Contracts.DAY, "Loser buys a pitcher", starting)
            var c = Contracts.fetch().single()
            assertTrue(c.pending && c.awaitingAnswerFrom("friendly") && !c.started)
            assertEquals(listOf("Tester challenged you to a contract"), ContractNews.fresh("popup", "Friendly", listOf(c), null).map { it.title })
            assertEquals(c.collectionId, Contracts.forGame(7, "Tester")?.collectionId)
            Contracts.answer(c, "Friendly", true, starting.getValue("Friendly"))
            c = Contracts.fetch().single()
            assertTrue(c.active, "The clock starts with the last answer")
            assertEquals(1, c.startingOf("friendly")?.earned)
            assertEquals(listOf("Contract on: Turbo Fox"), ContractNews.fresh("popup", "Friendly", listOf(c), "web-key").map { it.title }, "Each thing is told once")
            val standings = Contracts.standings("web-key", c)
            assertEquals(listOf(0, 0), standings.map { it.score }, "What was earned before doesn't count")
            assertEquals("Running through World 3", standings.first().presence)
            Contracts.cancel(c, "Friendly")
            c = Contracts.fetch().single()
            assertEquals("Friendly", c.cancelledBy)
            assertTrue(Contracts.isGayGuy(listOf(c), "friendly"), "Called off while it ran")
            assertFalse(Contracts.isGayGuy(listOf(c), "Tester"))
            Contracts.create("Tester", listOf("Fan"), 7, 55, "Turbo Fox", "Game Boy", null, Contracts.HOUR, "A round")
            val second = Contracts.fetch().first { !it.cancelled }
            Contracts.cancel(second, "Tester")
            assertEquals(1, Contracts.fetch().size, "Called off before anyone answered: it's gone")
        } finally {
            RaWeb.site = before
        }
    }

    /** The real Edge finds the guide on a stand-in for the site, remembers the place, and finds where you are. */
    @Test
    fun guideFindsItself() {
        assumeTrue(Dirs.isWindows && Edge.program() != null)
        Dirs.base = Files.createTempDirectory("romm guide é").toFile()
        val asked = CopyOnWriteArrayList<String>()

        fun page(title: String, body: String) = Triple(200, "text/html", "<!doctype html><title>$title</title><body>$body".toByteArray())
        val long = (1..400).joinToString("\n") { "Line $it of walking about" }
        val site =
            server { path, _, _ ->
                asked += path
                when (path) {
                    "/search" -> page("Search", "<a href=/snes/99-other-thing>Other</a><a href='/gba/123-turbo-fox-2'>Turbo Fox 2</a><a href='/gba/122-turbo-fox'>Turbo Fox</a>")
                    "/gba/122-turbo-fox/faqs" -> page("Turbo Fox guides", "<a href='/gba/122-turbo-fox/faqs/1'>Item FAQ</a><a href='/gba/122-turbo-fox/faqs/2'>Full Walkthrough by Someone</a><a href='/gba/500-else/faqs/9'>Not this game</a>")
                    "/gba/122-turbo-fox/faqs/2" -> page("Turbo Fox Walkthrough", "<div id=menu>Menu of the site</div><div id=faqwrap><pre>TURBO FOX\n$long\n\n===============\n4. GLASS CAVERN\n===============\nJump over the crystals.\n$long</pre></div>")
                    "/gba/122-turbo-fox/faqs/1" -> page("Turbo Fox Item FAQ", "<div id=faqwrap><pre>ITEMS\n$long</pre></div>")
                    else -> page("Nothing", "")
                }
            }
        val url = "http://127.0.0.1:${site.address.port}"
        val area = Rectangle(0, 0, 900, 700)
        val guide = Guide("Turbo Fox", "gba", 4, url)
        try {
            guide.open(area)
            until("The guide opens", 60, { "${guide.status}, asked $asked" }) { guide.status == "Guide ready" }
            assertEquals(listOf("/search", "/gba/122-turbo-fox/faqs", "/gba/122-turbo-fox/faqs/2"), asked.filterNot { "favicon" in it })
            Thread.sleep(500)
            File("build/pictures").mkdirs()
            javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(Rectangle(0, 0, 1024, 768)), "png", File("build/pictures/9v-guide.png"))
            assertEquals(area, guide.shown, "Its window is where it should be")
            val shot = javax.imageio.ImageIO.read(File("build/pictures/9v-guide.png"))
            val dark = (0 until 40).count { i -> java.awt.Color(shot.getRGB(20 + i * 20, 650)).let { it.red < 60 && it.green < 60 && it.blue < 70 } }
            val words = (0 until 880).sumOf { x -> (0 until 690 step 3).count { y -> java.awt.Color(shot.getRGB(x, y)).green > 200 } }
            assertTrue(java.awt.Color(shot.getRGB(450, 4)).let { it.red < 60 && it.blue < 70 }, "No title bar")
            println("Guide window: $dark of 40 dark, $words bright")
            assertTrue(dark > 25 && words > 200, "The guide can be seen: $dark dark, $words bright")
            guide.places = listOf("Glass Cavern")
            guide.jump()
            until("It finds the part you're at", 20, { guide.status }) { "GLASS CAVERN" in guide.status }
            guide.find("crystals")
            until("Finds words", 20, { guide.status }) { "Found" in guide.status }
            guide.others()
            until("The other guides", 20, { guide.status }) { guide.choices.size == 2 }
            assertEquals("Item FAQ", guide.choices.first().first)
            guide.choose(guide.choices.first().second)
            until("Another guide opens", 20, { guide.status }) { guide.choices.isEmpty() && guide.status == "Guide ready" }
            guide.page(1)
            Thread.sleep(1500)
            guide.close()
            Thread.sleep(3000)
            val again = Guide("Turbo Fox", "gba", 4, url)
            again.open(area)
            until("Back at the same place, in the guide you chose", 60, { again.status }) { again.status == "Back where you left off" }
            assertEquals("/gba/122-turbo-fox/faqs/1", asked.last { "favicon" !in it })
            again.close()
            Thread.sleep(2500)
        } finally {
            guide.close()
            site.stop(0)
        }
    }

    /** Songs from a stand-in for the music server, in the real Edge. The password never shows up anywhere it could be read. */
    @Test
    fun musicPlays() {
        assumeTrue(Dirs.isWindows && Edge.program() != null)
        println("Windows' sound: ${GameSound.works()}")
        Dirs.base = Files.createTempDirectory("romm music é").toFile()
        val format = AudioFormat(22050f, 16, 1, true, false)
        val samples = ByteArray(22050 * 2 * 2)
        val song = ByteArrayOutputStream().also { AudioSystem.write(AudioInputStream(samples.inputStream(), format, 22050L * 2), AudioFileFormat.Type.WAVE, it) }.toByteArray()
        val songs = CopyOnWriteArrayList<String>()
        val music =
            server { path, query, password ->
                if (password != "open sesame") return@server Triple(403, "text/plain", "no".toByteArray())
                when {
                    path == "/music/" && query.startsWith("ls") -> Triple(200, "application/json", """{"dirs":[{"href":"First%20Album/"}],"files":[{"href":"01%20-%20Overture.wav"},{"href":"cover.jpg"}]}""".toByteArray())
                    path == "/music/First Album/" -> Triple(200, "application/json", """{"dirs":[],"files":[{"href":"02_Long%20Road.wav?k=1"}]}""".toByteArray())
                    path.endsWith(".wav") -> Triple(200, "audio/wav", song).also { songs += path }
                    else -> Triple(404, "text/plain", ByteArray(0))
                }
            }
        val url = "http://127.0.0.1:${music.address.port}/music"
        try {
            assertTrue("refused" in runCatching { MenuMusic.save(url, "wrong") }.exceptionOrNull()?.message.orEmpty())
            assertFalse(MenuMusic.isSet)
            assertEquals("Found 2 songs. Saved: music starts shortly.", MenuMusic.save(url, "open sesame"))
            assertFalse("open sesame" in File(Dirs.base, "settings.json").takeIf { it.exists() }?.readText().orEmpty())
            assertEquals("Long Road", MusicFolder.titleOf("02_Long%20Road.wav?k=1"))
            MenuMusic.resume()
            // Two seconds each: getting to the next one means the first one played to its end
            until("Both songs play, one after the other", 60, { "$songs, ${MenuMusic.playing}" }) { songs.distinct().size == 2 }
            assertTrue(MenuMusic.playing in listOf("Overture", "Long Road"))
            MenuMusic.pause()
            Thread.sleep(3500)
            val many = songs.size
            Thread.sleep(4000)
            assertEquals(many, songs.size, "Paused while you play")
            MenuMusic.forget()
            assertFalse(MenuMusic.isSet)
        } finally {
            MenuMusic.forget()
            Thread.sleep(2000)
            music.stop(0)
        }
    }
}
