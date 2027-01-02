import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.loadSvgPainter
import com.swordfish.lemuroid.lib.romm.RommClient
import okhttp3.Request
import com.swordfish.lemuroid.app.tv.romm.Holiday
import com.swordfish.lemuroid.app.tv.romm.Holidays
import rommtv.ui.Svg
import kotlin.test.assertTrue
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.sun.net.httpserver.HttpServer
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommAchievement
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
import rommtv.GameFiles
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import com.swordfish.lemuroid.lib.romm.Contracts
import rommtv.Gamepad
import rommtv.ui.ContractView
import rommtv.LastSpot
import rommtv.RaAccount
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

    /** A game removed from RomM can still be found, by name, and deleted. */
    @Test
    fun findsGamesRemovedFromRomm() {
        Dirs.base = java.nio.file.Files.createTempDirectory("romm leftovers").toFile()
        val session = RommSession().apply { signIn("http://127.0.0.1:9", "x", "pc") }
        val state = AppState(CoroutineScope(Dispatchers.Default), session)
        fun rom(id: Int) = RommRom(id, 1, "switch", "switch", "Game $id", "$id.nsp", 1_000L, null, null, emptyList())
        for (id in 1..3) {
            File(Dirs.games, "$id").mkdirs()
            File(Dirs.games, "$id/file$id.nsp").writeText("x".repeat(100 * id))
            if (id != 3) File(Dirs.games, "$id/.ready").writeText("file$id.nsp")
        }
        kotlinx.coroutines.runBlocking {
            state.findInstalled()
            assertTrue(state.leftovers.isEmpty(), "Before the library is here nothing counts as gone")
            state.show(listOf(rom(1), rom(2)))
            state.findInstalled()
            assertTrue(state.leftovers.map { it.name } == listOf("file3"), "A download without a title: ${state.leftovers}")
            state.show(listOf(rom(1)))
            state.findInstalled()
            assertTrue(state.leftovers.map { it.romId to it.name }.toSet() == setOf(2 to "Game 2", 3 to "file3"), "${state.leftovers}")
            state.remove(state.leftovers.first { it.romId == 2 })
            repeat(50) { if (state.leftovers.size != 1) Thread.sleep(50) }
        }
        assertTrue(!File(Dirs.games, "2").exists() && File(Dirs.games, "1/file1.nsp").exists() && state.leftovers.size == 1)
    }

    /** With nothing but a controller's buttons (which arrive as keys, see Gamepad): every tab can be used, and left again. */
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun controllerReachesEverything() {
        Dirs.base = java.nio.file.Files.createTempDirectory("romm keys").toFile()
        rommtv.Settings.holidays = false
        val session = RommSession().apply { signIn("http://127.0.0.1:9", "x", "pc") }
        val slugs = Consoles.all.map { it.slugs.first() }
        val roms = (0 until 60).map { i -> slugs[i % slugs.size].let { p -> RommRom(i, 1, p, p, "Game $i", "$i.zip", 1_000L, null, null, emptyList()) } }
        val state =
            AppState(CoroutineScope(Dispatchers.Default), session).apply {
                show(roms)
                lists = Activity.Lists((4..9).map { Activity.Play(it, 1_000_000L * it) }, listOf(20, 21), listOf(2, 9))
                installed = setOf(4, 7, 12)
            }
        // Everything the pages do waits here for its turn, so it's one thread's work, as it is in the real window
        val turns = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        val window =
            object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                    turns.add(block)
                }
            }
        ImageComposeScene(1360, 850, Density(1f), window) { App(state) }.use { scene ->
            var time = 0L

            fun wait() =
                repeat(6) {
                    time += 60_000_000L
                    while (true) (turns.poll() ?: break).run()
                    scene.render(time)
                    Thread.sleep(50)
                }

            fun press(keys: List<Key>) =
                keys.forEach { key ->
                    for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) scene.sendKeyEvent(androidx.compose.ui.input.key.KeyEvent(key, type))
                    wait()
                }

            fun look() = scene.render(time).let { image -> org.jetbrains.skia.Bitmap.makeFromImage(image).readPixels()!! }
            wait()
            press(listOf(Key.DirectionDown, Key.Enter))
            assertTrue(state.open != null, "Home: a game opens")
            repeat(4) { wait() }
            val top = look()
            press(List(5) { Key.DirectionDown })
            assertTrue(!top.contentEquals(look()), "A game's page scrolls down")
            press(List(7) { Key.DirectionUp })
            repeat(6) { wait() }
            val again = look()
            val same = top.indices.step(4).count { top[it] == again[it] } * 4.0 / top.size
            println("Back at the top: $same the same")
            assertTrue(same > 0.97, "And all the way up again: $same")
            press(listOf(Key.Escape, Key.DirectionRight, Key.Enter))
            assertTrue(state.open != null, "Home: another game opens after coming back")
            press(listOf(Key.Escape))

            press(listOf(Key.PageDown))
            assertTrue(state.tab == Tab.PLATFORMS)
            press(listOf(Key.DirectionDown, Key.DirectionRight, Key.Enter))
            val console = state.console
            assertTrue(console != null, "Platforms: a platform opens")
            press(listOf(Key.Enter))
            assertTrue(state.open != null, "Platform: its first game is selected straight away")
            press(listOf(Key.Escape, Key.Escape))
            assertTrue(state.open == null && state.console == null, "Back at the platforms")
            press(listOf(Key.Enter))
            assertTrue(state.console === console, "The platform you came from is still selected")
            press(listOf(Key.Escape))

            press(listOf(Key.PageDown))
            assertTrue(state.tab == Tab.INSTALLED)
            press(listOf(Key.DirectionDown, Key.Enter))
            assertTrue(state.open != null, "Installed: a game opens")
            press(listOf(Key.Escape))

            press(listOf(Key.PageDown))
            assertTrue(state.tab == Tab.SETTINGS)
            val before = look()
            press(listOf(Key.DirectionDown))
            val down = look()
            press(listOf(Key.DirectionDown))
            assertTrue(!before.contentEquals(down) && !down.contentEquals(look()), "Settings: the selection moves")

            press(listOf(Key.PageDown))
            assertTrue(state.tab == Tab.SEARCH)
            press(listOf(Key.DirectionDown, Key.DirectionDown, Key.Enter))
            assertTrue(state.open != null, "Search: a game opens")
            // The shoulder buttons work from a game's page too
            press(listOf(Key.PageDown, Key.PageDown, Key.DirectionDown, Key.Enter))
            assertTrue(state.console != null, "From a game's page to Platforms, two tabs on")

            // The profile: from your name at the top, into a game and back, and through the tabs to a friend
            val before2 = RaWeb.site
            val ra = FakeRa()
            RaWeb.site = ra.url
            try {
                RaAccount.set(RaAccount.Account("Tester", "t", webKey = "web-key"))
                press(listOf(Key.Escape, Key.PageUp))
                assertTrue(state.tab == Tab.HOME)
                wait()
                press(listOf(Key.DirectionLeft, Key.Enter))
                assertTrue(state.ra != null, "Your name opens your profile")

                fun waitFor(what: String, ready: () -> Boolean) {
                    repeat(60) { if (!ready()) wait() }
                    assertTrue(ready(), "$what. ${state.ra?.run { "$user $game tab $tab, problem: $problem, ${progress?.achievements}" }}, asked ${ra.pages}, " + Thread.getAllStackTraces().values.filter { s -> s.any { "RaWeb" in it.className } }.joinToString { s -> s.take(12).joinToString(" < ") })
                    wait()
                }
                waitFor("The profile loads") { state.ra?.profile != null }
                press(listOf(Key.DirectionDown, Key.DirectionDown, Key.Enter))
                assertTrue(state.ra?.game == 56, "The second game opens: ${state.ra?.game}")
                waitFor("The game loads") { state.ra?.progress?.achievements?.size == 3 }
                press(listOf(Key.DirectionRight, Key.Enter))
                waitFor("Its leaderboards load") { state.ra?.boards?.size == 1 }
                press(listOf(Key.Escape))
                assertTrue(state.ra?.game == null && state.ra?.profile != null, "Back on the profile")
                press(listOf(Key.Enter))
                assertTrue(state.ra?.game == 56, "The game you came from is still selected")
                press(listOf(Key.Escape, Key.DirectionUp, Key.DirectionUp))
                press(List(6) { Key.DirectionLeft } + List(4) { Key.DirectionRight } + Key.Enter)
                waitFor("Friends load") { state.ra?.friends?.size == 2 }
                press(listOf(Key.DirectionDown, Key.Enter))
                assertTrue(state.ra?.user == "Friendly", "A friend's profile opens: tab ${state.ra?.tab}, ${state.ra?.user}")
                press(listOf(Key.Escape, Key.Escape))
                assertTrue(state.ra == null, "And out again")
            } finally {
                RaAccount.set(null)
                RaWeb.site = before2
            }
        }
    }

    @Test
    fun draw() {
        Dirs.base = Files.createTempDirectory("rommtv").toFile()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { x ->
            val path = x.requestURI.path
            if (path == "/api/collections" || path.endsWith("/notes")) {
                val answer = (if (path.endsWith("/notes")) contractNotes(path) else contractCollections("http://127.0.0.1:${server.address.port}")).toByteArray()
                x.sendResponseHeaders(200, answer.size.toLong())
                x.responseBody.use { it.write(answer) }
                return@createContext
            }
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
        Contracts.romm = { RommClient(session) }
        Contracts.folder = { Dirs.base }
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
                listOf(com.swordfish.lemuroid.lib.romm.RommState(8, "Turbo Fox - phone autosave.state", 400_000, "mgba", "2026-12-29T04:00:00Z")),
                "gba", "gba", null, 6_000_000,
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
        rommtv.Settings.holidays = false
        picture("1-signin") { signedIn = false }
        for (holiday in Holiday.entries) {
            Holidays.preview = holiday
            picture("h${holiday.ordinal + 1}-${holiday.name.lowercase()}") { if (holiday.ordinal % 2 == 1) tab = Tab.PLATFORMS }
        }
        Holidays.preview = null
        picture("2-home", pad = true) { update = 99 }
        picture("3-platforms") { tab = Tab.PLATFORMS }
        picture("4-console") { console = Consoles.all[4] }
        picture("5-installed") { tab = Tab.INSTALLED }
        picture("5a-leftovers") {
            tab = Tab.INSTALLED
            leftovers = listOf(GameFiles.Leftover(900, "Test Game 900", 15_700_000_000), GameFiles.Leftover(901, "abc-test", 2_300_000_000))
        }
        picture("6-settings") { tab = Tab.SETTINGS }
        picture("7-search") {
            tab = Tab.SEARCH
            search = "fox"
        }
        picture("8-game", page = { GamePage(it, roms[4], detail to history) }) { results = mapOf(4 to "Your save was synced to RomM.") }
        picture("9-pick", page = { GamePage(it, roms[4], detail to history, startPicking = true) })
        val switch = roms.first { it.platformSlug == "switch" }
        picture("9a-graphics", page = { GamePage(it, switch, detail to history, startGraphics = true) })
        val extra = { name: String, kind: String -> com.swordfish.lemuroid.lib.romm.RommRomFile(1, name, 5, false, null, kind) }
        val withExtras = detail.copy(files = listOf(extra("Test Game v1.4.0.nsp", "update"), extra("Winter Island.nsp", "dlc"), extra("Hero Costumes.nsp", "dlc")))
        picture("9a-switch", page = { GamePage(it, switch, withExtras to history) })
        picture("9a-versions", page = { GamePage(it, switch, withExtras to history, startVersions = true) })
        picture("9a-frames", page = { GamePage(it, switch, detail to history, startFrames = true) })
        val wii = RommRom(91, 1, "wii", "wii", "Test Wii game", "w.iso", 4_000_000_000L, null, null, emptyList())
        picture("9a-wii", page = { GamePage(it, wii, detail to history, startControls = true) })
        val ds = RommRom(92, 1, "nds", "nds", "Test DS game", "d.nds", 64_000_000L, null, null, emptyList())
        picture("9a-ds", page = { GamePage(it, ds, detail to history, startScreens = true) })
        val threeDs = RommRom(93, 1, "3ds", "3ds", "Test 3DS game", "t.3ds", 1_800_000_000L, null, null, emptyList())
        picture("9a-3ds", page = { GamePage(it, threeDs, detail to history, startGraphics = true) })
        val achievements =
            listOf("First Steps" to "Finish World 1", "Moon Shot" to "Reach the moon without losing a life", "Collector" to "Find every hidden room in the whole game, including the ones behind the waterfall", "Speedy" to "Finish World 1 in under two minutes")
                .mapIndexed { i, (title, text) -> RommAchievement(101 + i, "b$i", title, text, 5 * (i + 1), "http://127.0.0.1:${server.address.port}/$i.jpg", "http://127.0.0.1:${server.address.port}/${i + 5}.jpg", null, null, i, 100, if (i == 0) "progression" else null) }
        val before = RaWeb.site
        RaWeb.site = FakeRa().url
        val withRa = detail.copy(raId = 55, achievements = achievements, screenshots = emptyList())
        picture("9c-achievements", page = { GamePage(it, roms[4], withRa to history) }) { unlocked = mapOf(4 to setOf(101, 104)) }
        picture("9d-ra-signin") { openRa() }
        RaAccount.set(RaAccount.Account("Tester", "t"))
        picture("9e-ra-key") { openRa() }
        RaAccount.set(RaAccount.Account("Tester", "t", webKey = "web-key"))
        picture("9f-home") { }
        picture("9g-profile") { openRa() }
        picture("9h-friends") {
            openRa()
            ra!!.tab = 4
        }
        picture("9i-account") {
            openRa()
            ra!!.tab = 5
        }
        picture("9j-game") { openRa(game = 55) }
        picture("9k-contracts") {
            openRa()
            ra!!.tab = 3
        }
        val contract = kotlinx.coroutines.runBlocking { Contracts.fetch() }
        println("Contracts: ${contract.map { it.game + " " + it.started }}")
        picture("9l-contract") { openContracts(ContractView.One(contract.first { it.started })) }
        picture("9m-invited") { openContracts(ContractView.One(contract.first { it.pending })) }
        picture("9n-new-people") { openContracts(ContractView.New("Friendly")) }
        picture("9o-new-time") {
            openContracts(ContractView.New("Friendly"))
            ra!!.draft.step = 2
            ra!!.draft.custom = true
        }
        picture("9p-new-payout") {
            openContracts(ContractView.New("Friendly"))
            ra!!.draft.rom = roms[4]
            ra!!.draft.step = 3
        }
        picture("9q-game-contract", page = { GamePage(it, roms[4], withRa to history) }) { news = null }
        picture("9q2-label") { gayGuy = true }
        picture("9r-news") { news = com.swordfish.lemuroid.lib.romm.ContractNews.Notice("k", 50, "Friendly challenged you to a contract", "Star Courier for 1 week. Payout: Loser buys a pitcher. Open it to accept or decline.") }
        val over = contract.first { it.started }
        val lines = listOf(rommtv.Receipt.Line(over, listOf(Contracts.Standing("Tester", 9, 12, "milestones", 1L, ""), Contracts.Standing("Friendly", 6, 12, "milestones", 1L, ""))))
        ImageIO.write(rommtv.Receipt.draw(lines, "Tester", "https://romm.example.com"), "png", File("build/pictures/9s-receipt.png"))
        rommtv.Settings.setText("johnny:url", "https://music.example.com/johnny/")
        picture("9t-panel", page = { state ->
            androidx.compose.foundation.layout.Box(Modifier.width(400.dp).fillMaxSize()) {
                rommtv.ui.PanelContent(state, rommtv.ui.Panel(roms[4], true, rommtv.Front.Screen(java.awt.Rectangle(0, 0, 1360, 850), 1.0), rommtv.Guide("Turbo Fox", "gba", 4)))
            }
        })
        picture("9u-music") { music = true }
        val some = listOf(
            rommtv.Pad("1", "S1", rommtv.PadKind.STEAM, pressed = true), rommtv.Pad("2", "X0", rommtv.PadKind.JOYCONS),
            rommtv.Pad("3", "X1", rommtv.PadKind.XBOX), rommtv.Pad("4", "S2", rommtv.PadKind.PRO), rommtv.Pad("5", "X3", rommtv.PadKind.PLAYSTATION, on = false),
        )
        rommtv.Players.pretend(*some.toTypedArray())
        picture("9x-players") { players = true }
        RaAccount.set(RaAccount.Account("Tester", "t", webKey = "web-key"))
        picture("9x-players-bar") { tab = Tab.HOME }
        rommtv.Players.pretend(*rommtv.PadKind.entries.mapIndexed { i, k -> rommtv.Pad("$i", "S$i", k) }.toTypedArray())
        picture("9y-all-pads") { players = true }
        rommtv.Players.pretend(*some.toTypedArray())
        picture("9t2-panel-players", page = { state ->
            androidx.compose.foundation.layout.Box(Modifier.width(400.dp).fillMaxSize()) {
                rommtv.ui.PanelContent(state, rommtv.ui.Panel(roms[4], true, rommtv.Front.Screen(java.awt.Rectangle(0, 0, 1360, 850), 1.0), rommtv.Guide("Turbo Fox", "gba", 4)))
            }
        })
        rommtv.Players.pretend()
        RaAccount.set(null)
        RaWeb.site = before
        picture("9b-choice") { conflict = CompletableDeferred() }
        server.stop(0)
    }
}

/** Two contracts: one running, and one waiting for your answer. */
private fun contractCollections(server: String): String {
    fun one(id: Int, creator: String, other: String, rom: Int, game: String, reward: String, days: Int): org.json.JSONObject {
        val terms =
            org.json.JSONObject().put("v", 2).put("creator", creator).put("players", org.json.JSONArray(listOf(creator, other))).put("romId", rom).put("raGameId", 55).put("game", game).put("platform", "Game Boy Advance")
                .put("cover", "$server/cover$rom.jpg").put("created", System.currentTimeMillis() - 3 * 86_400_000L).put("duration", days * 86_400_000L).put("reward", reward)
                .put("starting", org.json.JSONObject().put("tester", org.json.JSONObject().put("earned", 1).put("total", 3).put("points", 5).put("totalPoints", 30)).put("friendly", org.json.JSONObject().put("earned", 0).put("total", 3).put("points", 0).put("totalPoints", 30)))
        return org.json.JSONObject().put("id", id).put("name", "Contract").put("owner_username", "me").put("rom_ids", org.json.JSONArray()).put("description", "Summary [romm-tv-contract]$terms")
    }
    return org.json.JSONArray(listOf(one(50, "Tester", "Friendly", 4, "Turbo Fox", "Loser buys a pitcher", 14), one(51, "Friendly", "Tester", 9, "Star Courier", "Loser buys the next round", 7))).toString()
}

private fun contractNotes(path: String): String =
    if ("/4/" !in path) "[]"
    else org.json.JSONArray(listOf(org.json.JSONObject().put("id", 1).put("title", "").put("username", "x").put("created_at", java.time.Instant.now().minusSeconds(4 * 86_400).toString()).put("content", "Accepted [romm-tv-contract]" + org.json.JSONObject().put("contract", 50).put("user", "Friendly").put("answer", "accept")))).toString()

/** Colored the way RomM's icons are: by a style sheet inside the file. */
private const val STAND_IN =
    """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48"><defs><style>.cls-1, .cls-2 { fill: #000; } .cls-1 { fill: #8FDC4E; }</style></defs><rect class="cls-1" x="6" y="12" width="36" height="24" rx="8"/></svg>"""
