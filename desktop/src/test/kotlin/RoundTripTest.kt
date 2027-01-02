import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommExtras
import com.swordfish.lemuroid.lib.romm.RommSession
import com.swordfish.lemuroid.lib.romm.RommTokenPoll
import org.junit.jupiter.api.Assumptions.assumeTrue
import com.swordfish.lemuroid.app.tv.romm.Holiday
import com.swordfish.lemuroid.app.tv.romm.Holidays
import rommtv.Activity
import rommtv.Consoles
import rommtv.Dirs
import rommtv.DolphinGames
import rommtv.GameFiles
import rommtv.Gamepad
import rommtv.JoyCons
import rommtv.Library
import rommtv.Pad
import rommtv.PadKind
import rommtv.Player
import rommtv.Players
import rommtv.RaAccount
import rommtv.RetroArch
import rommtv.SteamPad
import rommtv.SwitchGames
import rommtv.Sync
import java.io.File
import com.swordfish.lemuroid.lib.romm.RommRom
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Plays a real (tiny) Game Boy game in the real RetroArch, and follows its save to the server and back. */
class RoundTripTest {
    /** A Game Boy program that adds one to the first byte of its save each time it starts, then waits. */
    private fun counterGame(): ByteArray {
        val rom = ByteArray(0x8000)
        fun put(at: Int, vararg bytes: Int) = bytes.forEachIndexed { i, b -> rom[at + i] = b.toByte() }
        put(0x100, 0x00, 0xC3, 0x50, 0x01)
        put(0x134, 'C'.code, 'O'.code, 'U'.code, 'N'.code, 'T'.code)
        put(0x147, 0x03, 0x00, 0x02) // a cartridge with 8 KB of battery-backed save memory
        put(0x150, 0x3E, 0x0A, 0xEA, 0x00, 0x00, 0xFA, 0x00, 0xA0, 0x3C, 0xEA, 0x00, 0xA0, 0xAF, 0xEA, 0x00, 0x00, 0x18, 0xFE)
        var sum = 0
        for (i in 0x134..0x14C) sum = sum - rom[i] - 1
        rom[0x14D] = sum.toByte()
        return rom
    }

    @Test
    fun savesFollowYou() {
        assumeTrue(Dirs.isWindows)
        Dirs.base = Files.createTempDirectory("romm tv é").toFile() // spaces and accents, like a real user folder
        rommtv.Settings.continuePlaying = false
        val server = FakeRomm(counterGame())
        val session = RommSession()
        val client = RommClient(session)

        val code = client.startDeviceLogin(server.url, session.clientIdentifier, "PC", "test")
        val approved = client.pollDeviceLogin(server.url, code.deviceCode) as RommTokenPoll.Approved
        session.signIn(server.url, approved.token, approved.deviceId)
        assertEquals("secret", session.token)
        assertFalse(File(Dirs.base, "session.json").readText().contains("secret"), "The sign-in is stored encrypted")

        val library = Library(client)
        val rom = library.refresh { _, _ -> }.single()
        assertEquals(rom, library.saved().single())
        val console = Consoles.find(rom.platformSlug, rom.platformFsSlug)!!

        val retroArch =
            RetroArch().apply {
                testConfig = "video_driver = \"gdi\"\naudio_enable = \"false\"\nvideo_fullscreen = \"false\"\npause_nonactive = \"false\"\n"
                testArgs = listOf("--max-frames=6000") // over a second on any computer, so that play time counts
                testSeconds = 60
            }
        val sync = Sync(session, client)
        val player = Player(client, GameFiles(client), retroArch, sync)

        fun play(choice: Boolean? = null) =
            player.play(rom, console, { text, d, t -> if (d == t || t == 0L) println("  $text") }, { choice }).also { println("-> $it") }

        play()
        assertEquals(1, server.saves.size, "First time: the new save goes up")
        assertEquals("gambatte" to "autosave", server.saves.last().let { it.emulator to it.slot })
        val size = server.saves.last().bytes.size

        val phone = ByteArray(size).also { it[0] = 0x29 }
        server.addSave(phone)
        assertTrue("synced" in play())
        assertEquals(0x2A, server.saves.last().bytes[0].toInt(), "The PC carried on from the phone's save")

        server.down = true
        assertTrue("didn't take your save" in play())
        assertEquals(setOf(7), sync.pending())
        server.down = false
        assertEquals(0, player.retryPending(listOf(rom)))
        assertEquals(0x2B, server.saves.last().bytes[0].toInt(), "A save made offline goes up later")

        // Saved on both sides
        val file = sync.saveFile(rom.id, console, GameFiles(client).primary(rom.id)!!)
        file.writeBytes(ByteArray(size).also { it[0] = 0x50 })
        server.addSave(ByteArray(size).also { it[0] = 0x60 })
        val before = server.saves.size
        assertEquals("", play(choice = null), "Cancel plays nothing")
        assertEquals(before, server.saves.size)
        play(choice = true)
        assertEquals(0x61, server.saves.last().bytes[0].toInt(), "Chose the other device's save")
        assertEquals(0x50, File(file.path + ".bak").readBytes()[0].toInt(), "This PC's stays as a backup")
        assertTrue(server.plays.isNotEmpty(), "Play time is reported")

        // Pick a save: an older one is played, and what was on this PC is in RomM first
        file.writeBytes(ByteArray(size).also { it[0] = 0x70 })
        val old = client.run { com.swordfish.lemuroid.lib.romm.RommSave(2, "phone.srm", size.toLong(), "gambatte", "autosave", "") }
        player.play(rom, console, { _, _, _ -> }, { null }, pick = old)
        assertEquals(0x2A, server.saves.last().bytes[0].toInt(), "Carried on from the picked save")
        assertTrue(server.saves.any { it.bytes[0].toInt() == 0x70 }, "The replaced save went to RomM")

        val activity = Activity(session)
        assertTrue(activity.load().favorites.isEmpty(), "Someone else's favorites aren't yours")
        activity.setFavorite(7, true)
        val lists = activity.load()
        assertEquals(listOf(7), lists.favorites)
        assertEquals(listOf(7), lists.added)
        assertEquals(lists.recent.single().at, activity.saved().recent.single().at)
        activity.setFavorite(7, false)
        assertTrue(activity.load().favorites.isEmpty())
        assertEquals("Desk" to 600_000L, activity.history(7).let { it.sessions.single().device to it.totalMillis })
    }

    /** The game adds one each time it starts, so going on where it stopped shows: the number stays. */
    @Test
    fun placesFollowYou() {
        assumeTrue(Dirs.isWindows)
        Dirs.base = Files.createTempDirectory("romm place é").toFile()
        rommtv.Settings.continuePlaying = true
        val server = FakeRomm(counterGame())
        val client = RommClient(RommSession().apply { signIn(server.url, "secret", "pc-1") })
        val retroArch =
            RetroArch().apply {
                testConfig = "video_driver = \"gdi\"\naudio_enable = \"false\"\nvideo_fullscreen = \"false\"\npause_nonactive = \"false\"\n"
                testArgs = listOf("--max-frames=600")
                testSeconds = 60
            }
        val player = Player(client, GameFiles(client), retroArch, Sync(RommSession(), client))
        val rom = Library(client).refresh { _, _ -> }.single()
        val console = Consoles.find("gb", "gb")!!

        fun play(state: com.swordfish.lemuroid.lib.romm.RommState? = null, pick: com.swordfish.lemuroid.lib.romm.RommSave? = null) =
            player.play(rom, console, { _, _, _ -> }, { error("No choice expected") }, pick, state).also {
                println("-> $it")
                File(Dirs.retroArch, "last-run.txt").readLines().filter { "[State]" in it }.forEach { l -> println("  STATE $l") }
            }

        fun number() = File(Dirs.saves, "7").listFiles()!!.single { it.extension == "srm" }.readBytes()[0].toInt()

        // The tests play faster than anyone could: what's told apart by time needs some time between
        fun aMinuteLater() = File(Dirs.base, "states/7").listFiles()!!.filter { it.isFile }.forEach { it.setLastModified(it.lastModified() - 60_000) }

        play()
        assertEquals(0, number())
        assertEquals("Counter - PC autosave.state", server.states.single().name)
        val first = server.states.single().bytes
        assertFalse(String(first, 0, 7, Charsets.ISO_8859_1).let { it == "RASTATE" || it.startsWith("#RZIP") }, "Just the game, as other devices expect")
        play()
        assertEquals(0, number(), "Went on where it stopped")
        assertEquals(1, server.states.size)

        // Without it, the game starts over with its save
        aMinuteLater()
        rommtv.Settings.continuePlaying = false
        play()
        assertEquals(1, number())
        rommtv.Settings.continuePlaying = true
        play()
        assertEquals(2, number(), "The place is older than the save, so it isn't used")
        play()
        assertEquals(2, number())

        // Another device stopped later
        Thread.sleep(1100)
        server.addState("Counter - phone autosave.state", first, java.time.Instant.now().plusSeconds(60))
        play()
        assertEquals(0, number(), "Went on from the phone")
        server.states.last().at = java.time.Instant.now().minusSeconds(3600)

        // A newer save from the website wins over the place here
        server.addSave(server.saves.last().bytes.copyOf().also { it[0] = 0x20 })
        aMinuteLater()
        play()
        assertEquals(0x21, number())

        val states = client.romDetail(7).states
        assertEquals(2, states.size)
        play(state = states.single { "phone" in it.fileName })
        assertEquals(0, number(), "Started from the picked state")
        play(pick = com.swordfish.lemuroid.lib.romm.RommSave(server.saves.last { it.bytes[0].toInt() == 0x21 }.id, "x.srm", 1, "gambatte", "autosave", ""))
        assertEquals(0x22, number(), "A picked save starts from the save")

        // A PC that never synced this game picks an old save, while the newest in RomM is another device's
        val other = RommSession().apply { signIn(server.url, "secret", "pc-2") }
        val saves = server.saves.size
        val fresh = Player(RommClient(other), GameFiles(RommClient(other)), retroArch, Sync(other, RommClient(other)))
        val old = com.swordfish.lemuroid.lib.romm.RommSave(server.saves.first().id, "x.srm", 1, "gambatte", "autosave", "")
        val said = fresh.play(rom, console, { _, _, _ -> }, { error("No choice expected") }, old)
        assertTrue("synced to RomM" in said, said)
        assertTrue(server.saves.size > saves)
        assertEquals(number(), server.saves.last().bytes[0].toInt())

        // A state from RetroArch's menu, where it used to be put
        val auto = File(Dirs.base, "states/7").listFiles()!!.single { it.name.endsWith(".state.auto") }
        auto.copyTo(File(auto.parentFile, "Gambatte/" + auto.name.removeSuffix(".auto") + "1"))
        player.retryPending(listOf(rom))
        assertEquals("Counter - PC slot 1.state", server.states.last().name)
        val sent = server.states.size
        player.retryPending(listOf(rom))
        assertEquals(sent, server.states.size)
    }

    /** The real RetroArch, signed in to a stand-in for RetroAchievements, unlocks an achievement in a real game. */
    @Test
    fun achievementsUnlock() {
        assumeTrue(Dirs.isWindows)
        Dirs.base = Files.createTempDirectory("romm ra é").toFile()
        rommtv.Settings.continuePlaying = false
        val ra = FakeRa()
        val before = RaWeb.site
        RaWeb.site = ra.url
        try {
            RaAccount.set(null)
            assertTrue("Invalid user" in runCatching { RaAccount.signIn("tester", "wrong") }.exceptionOrNull()?.message.orEmpty())
            assertEquals(null, RaAccount.current)
            RaAccount.signIn(" tester ", "right")
            assertEquals("Tester", RaAccount.current?.username)
            assertFalse("ra-token" in File(Dirs.base, "retroachievements.json").readText(), "The sign-in is stored encrypted")
            RaAccount.load()
            assertEquals("ra-token", RaAccount.current?.token)

            val server = FakeRomm(counterGame())
            val session = RommSession().apply { signIn(server.url, "secret", "pc-1") }
            val client = RommClient(session)
            val retroArch =
                RetroArch().apply {
                    testConfig =
                        "video_driver = \"gdi\"\naudio_enable = \"false\"\nvideo_fullscreen = \"false\"\npause_nonactive = \"false\"\ncheevos_custom_host = \"${ra.url}\"\n"
                    testArgs = listOf("--max-frames=900")
                    testSeconds = 60
                }
            val player = Player(client, GameFiles(client), retroArch, Sync(session, client))
            val rom = Library(client).refresh { _, _ -> }.single()

            fun play() = player.play(rom, Consoles.find("gb", "gb")!!, { _, _, _ -> }, { null }).also { println("-> $it") }

            val first = play()
            File(Dirs.retroArch, "last-run.txt").readLines().filter { "CHEEVOS" in it.uppercase() }.take(40).forEach { println("  RA $it") }
            println("  asked: " + ra.asked.map { it["r"] })
            assertEquals(listOf("101" to "0"), ra.awards().map { it["a"] to it["h"] }, "One unlock, in softcore")
            assertEquals(mapOf(101 to "First Steps"), player.unlocked)
            assertTrue("You earned an achievement: First Steps." in first, first)
            assertEquals(setOf(101), RaAccount.unlocked(55), "RetroAchievements' own notices don't count")
            val config = File(Dirs.retroArch, "retroarch.cfg").readText()
            assertFalse("ra-token" in config || "cheevos_username = \"Tester\"" in config, "The sign-in doesn't stay in RetroArch's settings")
            assertFalse(File(Dirs.retroArch, "rommtv.cfg").exists())

            assertFalse("earned" in play(), "Not twice")
            ra.unlocked.clear()
            RaAccount.set(RaAccount.current!!.copy(hardcore = true))
            play()
            assertEquals("1", ra.awards().last()["h"], "Hardcore when you chose it")
            val asked = ra.asked.size
            RaAccount.set(RaAccount.current!!.copy(enabled = false))
            play()
            assertEquals(asked, ra.asked.size, "Turned off: RetroAchievements isn't asked anything")
            RaAccount.set(RaAccount.current!!.copy(enabled = true, token = "old"))
            assertTrue("didn't accept your sign-in" in play())
        } finally {
            RaAccount.set(null)
            RaWeb.site = before
        }
    }

    /** A Game Boy program that writes 0x77 to its save once any of A, B, Select or Start is pressed. */
    private fun buttonGame(): ByteArray {
        val rom = counterGame()
        listOf(
            0x3E, 0x0A, 0xEA, 0x00, 0x00, // save memory on
            0x3E, 0x10, 0xE0, 0x00, 0xF0, 0x00, 0xF0, 0x00, 0xF0, 0x00, 0xE6, 0x0F, 0xFE, 0x0F, 0x28, 0xF0, // wait for a button
            0x3E, 0x77, 0xEA, 0x00, 0xA0, 0x18, 0xE9,
        ).forEachIndexed { i, b -> rom[0x150 + i] = b.toByte() }
        return rom
    }

    /** A made-up controller, read the way the Steam Controller is, presses a button in a real game and quits it. */
    @Test
    fun steamControllerPlaysGames() {
        assumeTrue(Dirs.isWindows)
        assertTrue(SteamPad.library() != null, "The app was built without its Steam Controller files")
        Dirs.base = Files.createTempDirectory("romm pad é").toFile()
        assertEquals(0, SteamPad.load(SteamPad.library()!!).RommSteamPad(), "No Steam Controller here")
        val console = Consoles.find("gb", "gb")!!
        val game = File(Dirs.temp, "buttons.gb").apply { writeBytes(buttonGame()) }

        fun play(steam: Boolean): Int {
            if (steam) Players.pretend(Pad("S*", "S*", PadKind.STEAM)) else Players.pretend()
            val saves = File(Dirs.base, "saves/steam-$steam")
            RetroArch().apply {
                testConfig = "video_driver = \"gdi\"\naudio_enable = \"false\"\nvideo_fullscreen = \"false\"\npause_nonactive = \"false\"\n"
                testArgs = if (steam) emptyList() else listOf("--max-frames=600")
                testSeconds = 90
                testEnv = if (steam) mapOf("ROMM_PAD_TEST" to "1") else emptyMap()
                ensure(console) { _, _, _ -> }
                run(console, game, saves)
            }
            File(Dirs.retroArch, "last-run.txt").useLines { lines -> lines.filter { "XInput" in it || "Autoconf" in it || "DInput" in it }.take(12).forEach { println("  $it") } }
            return saves.walkTopDown().first { it.extension == "srm" }.readBytes()[0].toInt()
        }
        try {
            assertEquals(0x77, play(steam = true), "The button reached the game, and Start + Select quit it")
            assertTrue(File(Dirs.retroArch, "app/xinput1_4.dll").exists())
            assertNotEquals(0x77, play(steam = false), "Nothing pressed without it")
            assertFalse(File(Dirs.retroArch, "app/xinput1_4.dll").exists(), "Its files are gone again")
        } finally {
            Players.pretend()
        }
    }

    /** Two made-up controllers, of which only the first is ever pressed: it reaches the game only as player 1. */
    @Test
    fun playerOrderReachesGames() {
        assumeTrue(Dirs.isWindows)
        Dirs.base = Files.createTempDirectory("romm order é").toFile()
        val console = Consoles.find("gb", "gb")!!
        val game = File(Dirs.temp, "buttons.gb").apply { parentFile.mkdirs(); writeBytes(buttonGame()) }

        // As pad/xinput.c numbers them, by name when they have no address
        fun id(name: String) = "S%08x".format(name.toByteArray().fold(0x811C9DC5.toInt()) { h, b -> (h xor b.toInt()) * 16777619 })
        val pressed = Pad("a", id("Pretend controller"), PadKind.STEAM)
        val quiet = Pad("b", id("Second controller"), PadKind.PRO)
        var turn = 0

        fun play(vararg order: Pad, frames: Int = 600, during: () -> Unit = {}): Int {
            Players.pretend(*order)
            val saves = File(Dirs.base, "saves/order-${turn++}")
            RetroArch().apply {
                testConfig = "video_driver = \"gdi\"\naudio_enable = \"false\"\nvideo_fullscreen = \"false\"\npause_nonactive = \"false\"\n"
                testArgs = listOf("--max-frames=$frames")
                testSeconds = 60
                testEnv = mapOf("ROMM_PAD_TEST" to "1", "ROMM_PAD_TEST2" to "1")
                ensure(console) { _, _, _ -> }
                run(console, game, saves) { kotlin.concurrent.thread { during() } }
            }
            File(Dirs.retroArch, "last-run.txt").useLines { lines -> lines.filter { "XInput" in it || "Autoconf" in it || "DInput" in it }.take(8).forEach { println("  $it") } }
            return saves.walkTopDown().first { it.extension == "srm" }.readBytes()[0].toInt()
        }
        try {
            assertEquals(0x77, play(pressed, quiet), "Pressed by player 1")
            assertNotEquals(0x77, play(quiet, pressed), "Pressed by player 2")
            assertEquals(0x77, play(quiet.copy(on = false), pressed), "With the other one off, it's player 1")
            assertNotEquals(0x77, play(pressed.copy(on = false), quiet), "Off is off")
            assertEquals(
                0x77,
                play(quiet, pressed, frames = 200_000) {
                    Thread.sleep(3500)
                    Players.move(pressed, -1)
                },
                "Changed during the game",
            )
        } finally {
            Players.pretend()
        }
    }

    /** Steam's copy of a controller, or anyone else's, isn't another player. */
    @Test
    fun copiesAreNoPlayers() {
        Dirs.base = Files.createTempDirectory("romm twins").toFile()
        var now = 1000L

        fun press(first: Int, second: Int, later: Int) {
            for (ms in 0..320 step 16) {
                now += 16
                Players.twins.see(now, mapOf("X0" to if (ms < 160) first else 0, "X1" to if (ms in later until 160 + later) second else 0))
            }
        }
        val two = Players.fromWindows(listOf(Players.Real(0, 0x045E, 0x028E, false), Players.Real(1, 0x045E, 0x028E, false)), emptyList())

        fun count(): Int {
            Players.update(two)
            return Players.pads.size
        }
        try {
            Players.pretend()
            press(0, 0, 0)
            assertEquals(2, count())
            repeat(5) { press(0x1000, 0, 0) }
            press(0x1000, 0x1000, 16)
            press(0x1000, 0x2000, 16)
            assertEquals(2, count(), "Two people")
            press(0x1, 0x1, 32)
            press(0x1000, 0x1000, 16)
            press(0x2, 0x2, 0)
            press(0x2, 0x2, 48)
            assertEquals(1, count(), "One controller and its copy")
            assertEquals("X0,-X1", Players.asText)
            assertTrue(Players.needed)
            Players.twins.see(now, emptyMap())
            assertEquals(1, count(), "Known from the start the next time")
            assertEquals("X0,-X1", Players.asText)
            press(0, 0, 0)
            press(0, 0x1000, 0)
            press(0, 0x2000, 0)
            press(0, 0, 0)
            assertEquals(2, count(), "Not a copy after all")
            Players.twins.see(now, emptyMap())
            assertEquals(2, count(), "And that's remembered too")
            val steams = Players.fromWindows(listOf(Players.Real(0, 0x28DE, 0x11FF, false), Players.Real(1, 0x045E, 0x028E, false)), emptyList())
            Players.update(steams)
            assertEquals("X1,-X0", Players.asText, "Steam's own is known at once")
            Players.update(steams.take(1))
            assertEquals("X0", Players.asText, "But it's fine on its own")
        } finally {
            Players.pretend()
            Players.update(emptyList())
        }
    }

    @Test
    fun knowsHolidays() {
        fun on(year: Int, month: Int, day: Int) = Holidays.on(year, month, day)
        assertEquals(Holiday.NEW_YEAR, on(2027, 1, 1))
        assertEquals(null, on(2027, 1, 2))
        assertEquals(listOf(Holiday.EASTER, Holiday.EASTER, Holiday.EASTER), listOf(on(2026, 4, 5), on(2027, 3, 28), on(2028, 4, 16)))
        assertEquals(listOf(Holiday.THANKSGIVING, Holiday.THANKSGIVING, Holiday.THANKSGIVING), listOf(on(2026, 11, 26), on(2027, 11, 25), on(2028, 11, 23)))
        assertEquals(Holiday.HALLOWEEN, on(2027, 10, 31))
        assertEquals(Holiday.CHRISTMAS, on(2027, 12, 25))
        assertEquals(null, on(2027, 12, 5))
    }

    @Test
    fun knowsControllers() {
        Dirs.base = Files.createTempDirectory("romm pads").toFile()

        fun real(index: Int, vendor: Int, product: Int) = Players.Real(index, vendor, product, false)
        val two = Players.fromWindows(listOf(real(0, 0x045E, 0x0B13), real(1, 0x045E, 0x02FF)), listOf(PadKind.JOYCONS))
        assertEquals(listOf(PadKind.JOYCONS, PadKind.XBOX), two.map { it.kind }, "One comes from Slim")
        assertEquals(listOf(PadKind.JOYCON_LEFT, PadKind.JOYCON_RIGHT), Players.fromWindows(listOf(real(0, 0x045E, 0x02FF), real(1, 0x045E, 0x02FF)), listOf(PadKind.JOYCON_LEFT, PadKind.JOYCON_RIGHT)).map { it.kind })
        val three = Players.fromWindows(listOf(real(0, 0x045E, 0x028E), real(1, 0x046D, 0xC21D), real(2, 0x045E, 0x028E)), emptyList())
        assertEquals(listOf("Xbox 360 controller", "Logitech controller", "Xbox 360 controller"), three.map { it.name })
        assertEquals(3, three.map { it.key }.distinct().size)
        val sony = Pad("S1", "S1", PadKind.PLAYSTATION, vendor = 0x054C)
        val slims = Players.fromSlim(listOf(sony, sony.copy("S2", "S2")), listOf(PadKind.JOYCONS))
        assertEquals(listOf("S1" to PadKind.PLAYSTATION, "S2" to PadKind.JOYCONS), slims.map { it.source to it.kind }, "Slim's PS5 mode")
        try {
            Players.pretend()
            Players.update(three)
            assertEquals("X0,X1,X2", Players.asText)
            Players.move(three[2], -1)
            Players.move(three[2], -1)
            assertEquals("X2,X0,X1", Players.asText)
            Players.switch(three[0])
            assertEquals("X2,X1,-X0", Players.asText)
            assertEquals("v045e,-v045e,v046d", Players.asKinds)
            assertEquals(listOf(1, null, 2), Players.pads.map { Players.number(it) })
            // One goes, another comes
            val steam = Pad("S1", "S00000001", PadKind.STEAM, vendor = 0x28DE)
            Players.update(listOf(steam, three[2]))
            assertEquals("X2,S00000001", Players.asText, "New ones go last")
            Players.update(three)
            assertEquals("X2,X1,-X0", Players.asText, "Remembered")
        } finally {
            Players.pretend()
            Players.update(emptyList())
        }
    }

    private fun resource(name: String) = RoundTripTest::class.java.getResource("/$name")!!.readBytes()

    /** OpenGL without a graphics card, for the emulators that need it. */
    private fun softwareGraphics(app: File) {
        val release = RommClient.http.newCall(okhttp3.Request.Builder().url("https://api.github.com/repos/pal1000/mesa-dist-win/releases/latest").build()).execute().use { it.body!!.string() }
        val url = Regex("https://[^\"]+release-msvc\\.7z").find(release)!!.value
        val archive = File(Dirs.temp, "mesa.7z")
        client(url, archive)
        val folder = File(Dirs.temp, "mesa")
        rommtv.Archives.extract(archive, folder)
        File(folder, "x64").listFiles()!!.filter { it.name in listOf("opengl32.dll", "libgallium_wgl.dll", "libglapi.dll") }.forEach { it.copyTo(File(app, it.name), overwrite = true) }
    }

    private fun client(url: String, dest: File) =
        RommClient.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r -> dest.outputStream().use { r.body!!.byteStream().copyTo(it) } }

    /**
     * DS, PSP and 3DS in their real emulators. The DS and PSP games are tiny programs that add one to their save each
     * time they start; the 3DS one only waits, and its save is followed through the folder the emulator uses.
     */
    @Test
    fun handheldSavesFollowYou() {
        assumeTrue(Dirs.isWindows)
        Dirs.base = Files.createTempDirectory("romm hand é").toFile()
        rommtv.Settings.continuePlaying = false

        fun start(slug: String, name: String, bytes: ByteArray, video: String): Triple<FakeRomm, Player, () -> String> {
            File(Dirs.saves, "7").deleteRecursively()
            File(Dirs.games, "7").deleteRecursively()
            val server = FakeRomm(bytes, slug, name)
            val session = RommSession().apply { signIn(server.url, "secret", "pc-1") }
            val client = RommClient(session)
            val retroArch =
                RetroArch().apply {
                    testConfig = "video_driver = \"$video\"\naudio_enable = \"false\"\nvideo_fullscreen = \"false\"\npause_nonactive = \"false\"\nvideo_vsync = \"false\"\n"
                    testArgs = listOf("--max-frames=400")
                    testSeconds = 90
                    testEnv = mapOf("GALLIUM_DRIVER" to "llvmpipe")
                }
            val player = Player(client, GameFiles(client), retroArch, Sync(session, client))
            val rom = Library(client).refresh { _, _ -> }.single()
            val play = { player.play(rom, Consoles.find(slug, slug)!!, { text, d, t -> if (d == t || t == 0L) println("  $text") }, { error("No choice expected") }).also { println("-> $it") } }
            return Triple(server, player, play)
        }

        fun latest(server: FakeRomm): Map<String, ByteArray> {
            val file = File(Dirs.temp, "check.zip").apply { writeBytes(server.saves.last().bytes) }
            return java.util.zip.ZipFile(file).use { z -> z.entries().asSequence().associate { it.name to z.getInputStream(it).readBytes() } }
        }

        fun log() = File(Dirs.retroArch, "last-run.txt").readLines().filter { "ERROR" in it || "WARN" in it || "SAVE_DIR" in it }.take(30).forEach { println("  LOG $it") }

        fun options(core: String) = File(Dirs.retroArch, "app/config/$core/$core.opt").readLines()

        start("nds", "Counter.nds", resource("counter.nds"), "gdi").let { (server, _, play) ->
            rommtv.Screens.set(7, "side")
            play()
            log()
            assertEquals(1, server.saves.size, "The DS save goes up")
            assertEquals("melonds" to "autosave", server.saves.last().let { it.emulator to it.slot })
            println("DS save: ${server.saves.last().bytes.size} bytes, first ${server.saves.last().bytes[0]}")
            server.addSave(ByteArray(server.saves.last().bytes.size).also { it[0] = 0x29 }, "melonds")
            play()
            assertEquals(0x2A, server.saves.last().bytes[0].toInt(), "Carried on from the phone's save")
            // A game that's still encrypted says so, and plays once RomM has the console's own files
            val game = File(Dirs.games, "7/Counter.nds")
            val open = game.readBytes()
            assertFalse(rommtv.DsSystem.isLocked(game))
            game.writeBytes(open.copyOf().also { it[0x8000] = 1 })
            assertTrue("encrypted" in runCatching { play() }.exceptionOrNull()?.message.orEmpty())
            game.writeBytes(open)
            server.firmware["arm7.bin"] = ByteArray(16_384)
            server.firmware["arm9.bin"] = ByteArray(4_096)
            assertFalse(rommtv.DsSystem.complete(File(Dirs.retroArch, "system")), "All or nothing")
            assertTrue("melonds_screen_layout1 = \"left-right\"" in options("melonDS DS"))
        }
        start("psp", "Counter.pbp", resource("counter.pbp"), "d3d11").let { (server, _, play) ->
            File(Dirs.retroArch, "app/config/PPSSPP").mkdirs()
            File(Dirs.retroArch, "app/config/PPSSPP/PPSSPP.opt").writeText("ppsspp_fast_memory = \"disabled\"\nppsspp_internal_resolution = \"480x272\"\n")
            play()
            log()
            val name = "TEST00001DATA/DATA.BIN"
            assertEquals(listOf(name to 1), latest(server).map { it.key to it.value[0].toInt() }, "Only the save goes up")
            server.addSave(zip(name to byteArrayOf(0x29), "../../evil/x" to byteArrayOf(1)), "ppsspp")
            play()
            assertEquals(listOf(name to 0x2A), latest(server).map { it.key to it.value[0].toInt() }, "Carried on from the phone's save")
            assertEquals("ppsspp", server.saves.last().emulator)
            rommtv.Settings.continuePlaying = true
            play()
            assertEquals("Counter - PC last spot.state", server.states.single().name)
            println("  PSP state: ${server.states.single().bytes.size} bytes sent, ${com.swordfish.lemuroid.lib.romm.RommStates.raw(server.states.single().bytes).size} in it")
            assertTrue("synced" in play())
            File(Dirs.retroArch, "last-run.txt").readLines().filter { "state" in it.lowercase() }.take(20).forEach { println("  STATE $it") }
            rommtv.Settings.continuePlaying = false
            assertTrue(listOf("ppsspp_fast_memory = \"disabled\"", "ppsspp_internal_resolution = \"960x544\"").all { it in options("PPSSPP") }, options("PPSSPP").joinToString().take(500))
        }
        softwareGraphics(File(Dirs.retroArch, "app"))
        start("3ds", "Idle.3dsx", resource("idle.3dsx"), "gl").let { (server, player, play) ->
            play()
            log()
            assertTrue(File(Dirs.saves, "7/Citra/sdmc").isDirectory, "The emulator uses the folder we read")
            assertEquals(0, server.saves.size)
            val name = "title/00040000/00abcd00/data/00000001/main"
            server.addSave(zip(name to "phone".toByteArray(), "title/00040000/00abcd00/content/00000000.app" to "no".toByteArray()), "citra")
            println(play())
            val save = File(Dirs.saves, "7/Citra/sdmc/Nintendo 3DS/${"0".repeat(32)}/${"0".repeat(32)}/$name")
            assertEquals("phone", save.readText())
            assertFalse(File(save.path.replace("data${File.separator}00000001${File.separator}main", "content")).exists(), "Only saves are put in place")
            save.writeText("pc")
            play()
            assertEquals("pc", String(latest(server).getValue(name)))
            assertTrue("citra_resolution_factor = \"2x\"" in options("Citra"))
        }
    }

    /** The Android app needs a PSP game's ID, to find its saves among other games'. */
    @Test
    fun knowsPspGames() {
        fun id(bytes: ByteArray) = File.createTempFile("game", ".iso").apply { writeBytes(bytes) }.let { com.swordfish.lemuroid.lib.romm.RommDisc.pspId(it) }
        val iso = ByteArray(200 * 2048).also { "ULUS-10041|0123456789ABCDEF|0001|G".toByteArray().copyInto(it, 0x8373) }
        assertEquals("ULUS10041", id(iso))
        assertEquals(null, id(ByteArray(100_000)))
        for (shift in listOf(0, 2)) {
            val blocks =
                (0 until 200).map { i ->
                    val plain = iso.copyOfRange(i * 2048, i * 2048 + 2048)
                    // Some blocks are kept as they are
                    if (i % 3 == 0) return@map true to plain
                    val deflater = java.util.zip.Deflater(9, true).apply { setInput(plain); finish() }
                    val out = ByteArray(4096)
                    false to out.copyOf(deflater.deflate(out))
                }
            val data = java.io.ByteArrayOutputStream()
            val index = mutableListOf<Int>()
            val start = 0x18 + 4 * 201 + (4 - (0x18 + 4 * 201) % 4) % 4
            for ((plain, block) in blocks) {
                index += ((start + data.size()) shr shift) or (if (plain) Int.MIN_VALUE else 0)
                data.write(block)
                while (data.size() % (1 shl shift) != 0) data.write(0)
            }
            index += (start + data.size()) shr shift
            val head = java.nio.ByteBuffer.allocate(start).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            head.put("CISO".toByteArray()).putInt(0x18).putLong(iso.size.toLong()).putInt(2048).put(1).put(shift.toByte()).putShort(0)
            index.forEach { head.putInt(it) }
            assertEquals("ULUS10041", id(head.array() + data.toByteArray()), "Compressed, shift $shift")
        }
        val pbp = java.nio.ByteBuffer.allocate(300).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        pbp.put(byteArrayOf(0) + "PBP".toByteArray()).putInt(0x10000).putInt(0x28).putInt(0x80)
        "DISC_ID NPUH10001 TITLE".toByteArray().copyInto(pbp.array(), 0x40)
        assertEquals("NPUH10001", id(pbp.array()))

        // The game's title in a save folder
        val fields = listOf("CATEGORY" to "MS", "SAVEDATA_TITLE" to "Chapter 3", "TITLE" to "Made Up™: The Game")
        val names = java.io.ByteArrayOutputStream()
        val values = java.io.ByteArrayOutputStream()
        val list = java.nio.ByteBuffer.allocate(20 + 16 * fields.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val at = list.capacity()
        list.putInt(0x46535000).putInt(0x101).putInt(at).putInt(at + 64).putInt(fields.size)
        for ((name, value) in fields) {
            val text = value.toByteArray() + 0
            list.putShort(names.size().toShort()).putShort(0x204).putInt(text.size).putInt(48).putInt(values.size())
            names.write(name.toByteArray() + 0)
            values.write(text.copyOf(48))
        }
        val sfo = File.createTempFile("PARAM", ".SFO").apply { writeBytes(list.array() + names.toByteArray().copyOf(64) + values.toByteArray()) }
        val title = com.swordfish.lemuroid.lib.romm.RommDisc.pspSaveTitle(sfo)
        assertEquals("Made Up™: The Game", title)
        assertTrue(com.swordfish.lemuroid.lib.romm.RommDisc.sameTitle(title!!, "Made Up - The Game (USA) [v1.01]"))
        assertFalse(com.swordfish.lemuroid.lib.romm.RommDisc.sameTitle(title, "Made Up - The Game 2"))
        assertEquals(null, com.swordfish.lemuroid.lib.romm.RommDisc.pspSaveTitle(File.createTempFile("bad", ".SFO").apply { writeBytes(ByteArray(10)) }))
    }

    @Test
    fun knowsLocked3dsGames() {
        val file = File.createTempFile("game", ".3ds")
        fun game(crypto: Int) = ByteArray(0x8000).also { "NCSD".toByteArray().copyInto(it, 0x100); it[0x120] = 0x20; "NCCH".toByteArray().copyInto(it, 0x4100); it[0x418F] = crypto.toByte() }
        file.writeBytes(game(0))
        assertTrue(rommtv.FolderGames.isLocked(file))
        file.writeBytes(game(4))
        assertFalse(rommtv.FolderGames.isLocked(file))
        val psp = Consoles.find("psp", "psp")!!
        assertEquals(listOf(1, 2, 4, 6), rommtv.Sharpness.presets(psp, 1080).map { it.scale })
        assertEquals(listOf(1, 2, 3, 4), rommtv.Sharpness.presets(Consoles.find("3ds", "3ds")!!, 1080).map { it.scale })
    }

    /** GameCube and Wii saves with a stand-in for Dolphin that adds to the game's save each time, and another game's save that's nobody's business. */
    @Test
    fun dolphinSavesFollowYou() {
        assumeTrue(Dirs.isWindows)
        for ((slug, path) in listOf("ngc" to "GC/USA/Card A/01-GTST-save.gci", "wii" to "Wii/title/00010000/47545354/data/save.bin")) {
            Dirs.base = Files.createTempDirectory("romm dol é").toFile()
            val disc = ByteArray(0x8000).also { d ->
                "GTST01".toByteArray().copyInto(d)
                if (slug == "ngc") byteArrayOf(0xC2.toByte(), 0x33, 0x9F.toByte(), 0x3D).copyInto(d, 0x1C) else byteArrayOf(0x5D, 0x1C, 0x9E.toByte(), 0xA3.toByte()).copyInto(d, 0x18)
            }
            val server = FakeRomm(disc, slug, "Test Game.iso")
            val session = RommSession().apply { signIn(server.url, "secret", "pc-1") }
            val client = RommClient(session)
            val rom = Library(client).refresh { _, _ -> }.single()
            val console = Consoles.find(slug, slug)!!
            val player = Player(client, GameFiles(client), RetroArch(), Sync(session, client))
            val root = File(Dirs.base, "dolphin").apply { mkdirs() }
            File(root, "app").mkdirs()
            File(root, "version.txt").writeText(DolphinGames.VERSION)
            val save = File(root, "User/$path")
            val other = File(root, "User/" + path.replace("GTST", "GOTH").replace("47545354", "474f5448")).apply { parentFile.mkdirs() }
            other.writeText("GOTHer game's")
            val script = File(root, "app/stand-in.cmd") // cmd is only good with quotes if the first word has none
val there = "%~2\\" + path.replace('/', '\\')
            script.writeText("@echo off\r\nmkdir \"${there.substringBeforeLast('\\')}\" 2>nul\r\n<nul set /p=GTST>> \"$there\"\r\n")
            player.dolphin.command = { listOf("cmd", "/c", "stand-in.cmd") }

            fun play() = player.play(rom, console, { text, _, _ -> println("  $text") }, { error("No choice expected") }).also { println("-> $it") }

            fun latest(): Map<String, String> {
                val file = File(Dirs.temp, "check.zip").apply { writeBytes(server.saves.last().bytes) }
                return java.util.zip.ZipFile(file).use { z -> z.entries().asSequence().associate { it.name to String(z.getInputStream(it).readBytes()) } }
            }
            play()
            val name = path.substringAfter('/')
            assertEquals(mapOf(name to "GTST"), latest(), "Only this game's save goes up")
            server.addSave(zip(name to "GTSTphone".toByteArray(), "../../../evil.gci" to "GTST".toByteArray()))
            play()
            assertEquals(mapOf(name to "GTSTphoneGTST"), latest(), "Carried on from the phone's save")
            assertEquals("GOTHer game's", other.readText())
            assertEquals("GTST", root.walkTopDown().first { "save-backups" in it.path && it.isFile }.readText(), "The replaced save is kept")
            val saves = server.saves.size
            script.writeText("@exit 0\r\n")
            play()
            assertEquals(saves, server.saves.size, "Nothing new, nothing sent")
        }
    }

    /** A GameCube program that hands what the controller sends to an address that isn't there, so it ends up in Dolphin's log. */
    private fun padProgram(wii: Boolean = false): ByteArray {
        val code =
            listOf(
                0x3C60CC00, 0x3C800040, 0x60840300, 0x90836400L, 0x3C800007, 0x608401F8, 0x90836430L, 0x3C808000, 0x90836438L, 0x38C00000,
                0x80836404L, 0x7C043040, 0x4182FFF8, 0x7C862378, 0x90837000L, 0x4BFFFFEC,
            ).map { it.toLong().toInt() }
        val dol = java.nio.ByteBuffer.allocate(0x200)
        dol.putInt(0x00, 0x100).putInt(0x48, 0x80003100L.toInt()).putInt(0x90, 0x100).putInt(0xE0, 0x80003100L.toInt())
        // An instruction only the Wii has, which never runs: how Dolphin tells which console a program is for
        if (wii) dol.putInt(0x1F0, 0x7C13FBA6)
        code.forEachIndexed { i, op -> dol.putInt(0x100 + 4 * i, op) }
        return dol.array()
    }

    /** Only by hand, on a PC with a Wii Remote (or one made by Switch 2 Connect Slim): Dolphin finds it by itself. */
    @Test
    fun dolphinFindsWiiRemotes() {
        assumeTrue(Dirs.isWindows && System.getenv("ROMM_REAL_REMOTE") != null)
        Dirs.base = Files.createTempDirectory("romm remote").toFile()
        val rom = RommRom(6, 1, "wii", "wii", "Remote", "remote.dol", 1_000L, null, null, emptyList())
        val game = File(Dirs.temp, "remote.dol").apply { writeBytes(padProgram(wii = true)) }
        val dolphin = DolphinGames()
        DolphinGames.setWiiControls(6, DolphinGames.REAL)
        dolphin.testSettings =
            listOf(
                listOf("Logger", "Options", "WriteToFile", "True"), listOf("Logger", "Options", "Verbosity", "3"), listOf("Logger", "Logs", "Wiimote", "True"),
                listOf("Dolphin", "DSP", "Backend", "No Audio Output"),
            )
        dolphin.ensure(rom) { _, _, _ -> }
        dolphin.run(rom, game) { p -> kotlin.concurrent.thread { Thread.sleep(20_000); dolphin.close(p) } }
        val log = File(Dirs.base, "dolphin/User/Logs/dolphin.log").readText()
        log.lines().filter { it.isNotBlank() && "BluetoothFind" !in it }.take(40).forEach { println("  LOG $it") }
        assertTrue("Connected real wiimote to slot 1" in log)
    }

    /** The real Dolphin: downloads it, opens a program, sees a made-up controller's buttons arrive, and closes it. */
    @Test
    fun dolphinReallyPlays() {
        assumeTrue(Dirs.isWindows)
        Dirs.base = Files.createTempDirectory("romm dolphin é").toFile()
        val rom = RommRom(5, 1, "ngc", "ngc", "Pads", "pads.dol", 1_000L, null, null, emptyList())
        val game = File(Dirs.temp, "pads.dol").apply { writeBytes(padProgram()) }
        val dolphin = DolphinGames()
        val user = File(Dirs.base, "dolphin/User")
        File(user, "Config").mkdirs()
        File(user, "Config/Dolphin.ini").writeText("[Core]\r\nMyOwnSetting = 5\r\n")
        dolphin.testSettings =
            listOf(
                listOf("Logger", "Options", "WriteToFile", "True"), listOf("Logger", "Options", "Verbosity", "2"), listOf("Logger", "Logs", "MI", "True"),
                listOf("Dolphin", "DSP", "Backend", "No Audio Output"),
            )
        dolphin.testEnv = mapOf("ROMM_PAD_TEST" to "1")
        Players.pretend(Pad("S*", "S*", PadKind.STEAM))
        try {
            dolphin.ensure(rom) { text, d, t -> if (d == t || t == 0L) println("  $text") }
            println(File(Dirs.base, "dolphin/app/build_info.txt").takeIf { it.exists() }?.readText())
            val started = System.currentTimeMillis()
            dolphin.run(rom, game) { p ->
                kotlin.concurrent.thread {
                    Thread.sleep(14_000)
                    println("Closing it")
                    dolphin.close(p)
                }
            }
            val seconds = (System.currentTimeMillis() - started) / 1000
            println("Ran for $seconds s")
            val log = File(user, "Logs/dolphin.log").takeIf { it.exists() }?.readText().orEmpty()
            log.lines().take(8).forEach { println("  LOG $it") }
            log.lines().filter { "val=" in it }.takeLast(6).forEach { println("  LOG $it") }
            assertTrue(seconds in 13..27, "Closed when asked, by itself: $seconds s")
            assertTrue(Regex("val=0180").containsMatchIn(log), "A reaches the game")
            assertTrue(Regex("val=0080").containsMatchIn(log), "And is let go again")
            assertTrue("MyOwnSetting = 5" in File(user, "Config/Dolphin.ini").readText(), "Settings of your own stay")
        } finally {
            Players.pretend()
        }
    }

    @Test
    fun knowsUpdatesFromDlc() {
        fun file(name: String, category: String? = null) = com.swordfish.lemuroid.lib.romm.RommRomFile(1, name, 5, category == null, null, category)

        fun kinds(vararg files: com.swordfish.lemuroid.lib.romm.RommRomFile) = RommExtras.wanted(files.toList()).map { it.first + ":" + it.second.fileName }
        assertEquals(emptyList(), kinds(file("Game [0100ABCD00010000][v0].nsp"), file("Game (USA).nsp"), file("cover.png", "dlc")))
        assertEquals(listOf("update:G [0100ABCD00010800][v131072].nsp", "dlc:G [0100ABCD00011001][v0].nsp"), kinds(file("G [0100ABCD00010800][v65536].nsp"), file("G [0100ABCD00010800][v131072].nsp"), file("G [0100ABCD00011001][v0].nsp")), "Loose files, by their names")
        assertEquals(listOf("update:G 1.10.0.nsp"), kinds(file("G 1.9.0.nsp", "update"), file("G 1.10.0.nsp", "update"), file("G 1.2.nsp", "update")))
        assertEquals(2, kinds(file("one.nsp", "update"), file("two.nsp", "update")).size, "Can't tell which is newest: the add-on decides")
    }

    /**
     * The whole Switch flow with a stand-in for the add-on: a script that answers what the game is, and adds a line
     * to its save each time it's played.
     */
    @Test
    fun switchSavesFollowYou() {
        assumeTrue(Dirs.isWindows)
        Dirs.base = Files.createTempDirectory("romm sw é").toFile()
        val script =
            """
            @echo off
            set SAVE=user\nand\user\save\0000000000000000\AB12\0100ABCD00010000
            if not "%ROMM_INFO%"=="" (
              echo keys=1> "%ROMM_INFO%"
              if exist "%ROMM_UPDATE%\Good v1.2.0.nsp" >>"%ROMM_INFO%" echo update=v1.2.0
              if not exist "%ROMM_UPDATE%\Good v1.2.0.nsp" >>"%ROMM_INFO%" echo update=
              if exist "%ROMM_DLC%\Pack.nsp" >>"%ROMM_INFO%" echo dlc=1
              echo id=0100ABCD00010000>> "%ROMM_INFO%"
              echo save=/user/save/0000000000000000/AB12/0100ABCD00010000>> "%ROMM_INFO%"
              exit 0
            )
            if not "%ROMM_SETUP_FRAMES%"=="" (
              >"%ROMM_SETUP_FRAMES%" echo 0
              exit 0
            )
            if not "%1"=="-f" exit 5
            >frames-seen.txt echo frames %ROMM_FRAMES%
            >extras-seen.txt echo update "%ROMM_UPDATE%" dlc "%ROMM_DLC%"
            if not exist user\keys\prod.keys exit 6
            if not exist user\nand\system\Contents\registered\one.nca exit 7
            mkdir "%SAVE%" 2>nul
            <nul set /p=x>> "%SAVE%\progress.bin"
            echo 1> "%ROMM_LOADED%"
            """.trimIndent().replace("\n", "\r\n")
        val server = FakeRomm("a game".toByteArray(), "switch", "Test Game.nsp")
        server.firmware["RommTV-Switch-Windows.7z"] = sevenZip("RommTV-Switch.cmd", script.toByteArray())
        server.firmware["prod.keys"] = "made up".toByteArray()
        server.firmware["Firmware 1.zip"] = zip("inside/one.nca" to "nca".toByteArray())
        val session = RommSession().apply { signIn(server.url, "secret", "pc-1") }
        val client = RommClient(session)
        val rom = Library(client).refresh { _, _ -> }.single()
        val console = Consoles.find("switch", "switch")!!
        val player = Player(client, GameFiles(client), RetroArch(), Sync(session, client))
        player.switch.command = { listOf("cmd", "/c", "RommTV-Switch.cmd") } // it starts in the add-on's folder

        fun play() = player.play(rom, console, { text, _, _ -> println("  $text") }, { error("No choice expected") }).also { println("-> $it") }

        fun latest(): Map<String, String> {
            val file = File(Dirs.temp, "check.zip").apply { writeBytes(server.saves.last().bytes) }
            return java.util.zip.ZipFile(file).use { z -> z.entries().asSequence().associate { it.name to String(z.getInputStream(it).readBytes()) } }
        }
        // A stand-in for Switch 2 Connect Slim, which writes down the modes it's asked for
        val slim = Files.createTempDirectory("slim é").toFile()
        JoyCons.folder = slim
        JoyCons.settle = 0
        assertEquals(null, JoyCons.use(JoyCons.SWITCH), "Not on this PC: nothing to do")
        File(slim, "romm-start.json").writeText("""{"command": ["none"], "cwd": "."}""")
        val modes = java.util.concurrent.CopyOnWriteArrayList<String>()
        var trouble = ""

        fun report(id: String) = File(slim, "romm-status.json").writeText("""{"pid": ${ProcessHandle.current().pid()}, "mode": "x", "request": "$id", "ok": ${trouble.isEmpty()}, "error": "$trouble", "players": 1}""")
        report("none")
        kotlin.concurrent.thread(isDaemon = true) {
            var last = ""
            while (true) {
                Thread.sleep(20)
                val ask = runCatching { org.json.JSONObject(File(slim, "romm-request.json").readText()) }.getOrNull() ?: continue
                if (ask.getString("id") == last) continue
                last = ask.getString("id")
                modes += ask.getString("mode")
                report(last)
            }
        }
        assertTrue("synced" in play())
        assertEquals(mapOf("account/progress.bin" to "x"), latest())
        Thread.sleep(200)
        assertEquals(listOf("Switch 1", "Xbox"), modes.toList(), "Real Switch controllers for the game, then back")
        trouble = "needs a driver"
        assertTrue("needs a driver" in JoyCons.use(JoyCons.SWITCH)!!)
        trouble = ""
        assertEquals("switch" to "autosave", server.saves.last().let { it.emulator to it.slot })

        // From the phone, whose files say the same thing in slightly different bytes
        server.addSave(zip("account/progress.bin" to "phone".toByteArray()), "switch")
        play()
        assertEquals(mapOf("account/progress.bin" to "phonex"), latest(), "Carried on from the phone")
        val count = server.saves.size
        val bundle = player.sync.saveFile(rom.id, console, player.files.primary(rom.id)!!)
        val same = bundle.readBytes()
        player.switch.pack(rom, player.files.primary(rom.id)!!, bundle)
        assertTrue(same.contentEquals(bundle.readBytes()), "Nothing changed, so nothing to send")
        assertEquals(count, server.saves.size)

        JoyCons.release()
        assertFalse(File(slim, "romm-request.json").exists())
        JoyCons.folder = null

        // Extra frames: a missing file is said but doesn't stop the game, then it's fetched and used
        val seen = File(Dirs.base, "switch/app/frames-seen.txt")
        // Updates and DLC: the newest update and all DLC come down once, beside the game, and older ones go again
        fun seen() = File(Dirs.base, "switch/app/extras-seen.txt").readText().trim()
        val folder = File(Dirs.games, "7/extras")
        assertEquals("update \"\" dlc \"\"", seen())
        server.extras += listOf("update/Good v1.1.0.nsp" to "old".toByteArray(), "update/Good v1.0.12.nsp" to "older".toByteArray(), "dlc/Pack.nsp" to "dlc!".toByteArray(), "manual/Book.pdf" to "no".toByteArray())
        assertTrue("couldn't be used" in play(), "An update the add-on can't read is mentioned")
        assertEquals(listOf("dlc/Pack.nsp", "update/Good v1.1.0.nsp"), folder.walkTopDown().filter { it.isFile }.map { it.relativeTo(folder).invariantSeparatorsPath }.sorted().toList())
        server.extras["update/Good v1.2.0.nsp"] = "new".toByteArray()
        assertFalse("couldn't be used" in play())
        assertEquals(listOf("update/Good v1.1.0.nsp", "dlc/Pack.nsp", "update/Good v1.2.0.nsp"), server.downloads.toList(), "Only what's new is downloaded")
        assertEquals(listOf("Good v1.2.0.nsp"), File(folder, "update").list()!!.toList())
        assertEquals("1.2.0", SwitchGames.version(rom.id))
        assertEquals("update \"${File(folder, "update").path}\" dlc \"${File(folder, "dlc").path}\"".replace("é", "?"), seen().replace(Regex("[^\\x20-\\x7E]+"), "?"))
        SwitchGames.setUsesUpdate(rom.id, false)
        play()
        assertTrue(seen().startsWith("update \"\" dlc \"") && "extras" in seen(), "The original version, with its DLC: ${seen()}")
        SwitchGames.setUsesUpdate(rom.id, true)

        SwitchGames.setFrames(rom.id, "120")
        assertTrue("Lossless.dll isn't in" in play())
        assertFalse("120" in seen.readText())
        server.firmware["Lossless.dll"] = "made up".toByteArray()
        assertFalse("extra frames" in play())
        assertTrue("120" in seen.readText())
        SwitchGames.setFrames(rom.id, SwitchGames.OFF)
        assertEquals(listOf("off", "0", "60", "90", "120", "144"), SwitchGames.frameChoices(144).map { it.first })

        // A new version of the add-on replaces the program and leaves the save
        server.firmware["RommTV-Switch-Windows.7z"] = sevenZip("RommTV-Switch.cmd", (script + "\r\nrem newer").toByteArray())
        play()
        assertEquals(mapOf("account/progress.bin" to "phonexxxxxxx"), latest())
        assertTrue("newer" in File(Dirs.base, "switch/app/RommTV-Switch.cmd").readText())

        // A crash keeps its log; a good run clears it
        val crashing = script.replace("if not \"%1\"==\"-f\" exit 5", "if exist crash.txt (\r\nmkdir user\\log 2>nul\r\n>user\\log\\eden_log.txt echo Crashed: here\r\necho x> \"%ROMM_LOADED%\"\r\nexit 77\r\n)")
        server.firmware["RommTV-Switch-Windows.7z"] = sevenZip("RommTV-Switch.cmd", crashing.toByteArray())
        play()
        File(Dirs.base, "switch/app/crash.txt").writeText("x")
        assertTrue("crashed" in play())
        SwitchGames.crashReport(rom.id).readText().let { report -> assertTrue("Crashed: here" in report && "Good v1.2.0.nsp" in report && "4d after" in report, report) }
        File(Dirs.base, "switch/app/crash.txt").delete()
        play()
        assertFalse(SwitchGames.crashReport(rom.id).exists())

        server.firmware["RommTV-Switch-Windows.7z"] = sevenZip("RommTV-Switch.cmd", script.replace("echo 1>", "exit 9 &&").toByteArray())
        assertTrue("didn't start" in play())
        assertEquals(listOf(720, 1080, 1620, 2160), SwitchGames.presets(1440).map { it.lines })
        assertEquals(listOf(720, 1080, 2160, 3240), SwitchGames.presets(2160).map { it.lines })
    }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray =
        java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { z ->
                z.setLevel(1)
                for ((name, bytes) in files) {
                    z.putNextEntry(java.util.zip.ZipEntry(name))
                    z.write(bytes)
                    z.closeEntry()
                }
            }
        }.toByteArray()

    private fun sevenZip(name: String, bytes: ByteArray): ByteArray {
        val dir = Files.createTempDirectory("7z").toFile()
        File(dir, name).writeBytes(bytes)
        val out = File(dir, "out.7z")
        val process = ProcessBuilder("7z", "a", out.path, name).directory(dir).redirectErrorStream(true).start()
        process.inputStream.readBytes()
        assertEquals(0, process.waitFor())
        return out.readBytes()
    }

    @Test
    fun oldDataMoves() {
        val old = Files.createTempDirectory("old").toFile()
        File(old, "saves/7").mkdirs()
        File(old, "saves/7/a.srm").writeText("save")
        File(old, "session.json").writeText("{}")
        File(old, "RomM TV.exe").writeText("program")
        Dirs.base = Files.createTempDirectory("new").toFile()
        Dirs.saves // makes the empty folder, as starting the app does
        Dirs.moveOldData(old)
        assertEquals("save", File(Dirs.base, "saves/7/a.srm").readText())
        assertTrue(File(Dirs.base, "session.json").exists())
        assertTrue(File(old, "RomM TV.exe").exists())
        File(old, "saves/7").mkdirs()
        File(old, "saves/7/a.srm").writeText("older")
        Dirs.moveOldData(old)
        assertEquals("save", File(Dirs.base, "saves/7/a.srm").readText(), "Never replaces what's already moved")
    }

    /** Every console's emulator is really on the download site under the name the app uses. */
    @Test
    fun emulatorsExist() {
        assumeTrue(Dirs.isWindows)
        for (core in Consoles.all.filter { !it.addon }.map { it.core }.distinct()) {
            val url = "https://buildbot.libretro.com/nightly/windows/x86_64/latest/${core}_libretro.dll.zip"
            RommClient.http.newCall(okhttp3.Request.Builder().url(url).head().build()).execute().use { assertEquals(200, it.code, core) }
        }
    }
}
