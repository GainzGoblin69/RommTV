package rommtv

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.swordfish.lemuroid.lib.romm.RommDisc
import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommRom
import timber.log.Timber
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * GameCube and Wii, in a private copy of Dolphin (it doesn't touch one you already have). Saves are packed the way
 * FolderSaves does it in the Android app, so they carry on between the two.
 */
class DolphinGames : OwnProgram {
    private val root get() = File(Dirs.base, "dolphin").apply { mkdirs() }
    private val app get() = File(root, "app")
    private val user get() = File(root, "User")
    private val version get() = File(root, "version.txt")

    /** What starts it. The automatic test puts a stand-in here. */
    var command: () -> List<String> = { listOf(File(app, "Dolphin.exe").path) }

    /** Extra settings for the automatic test: file, section, name, value. */
    var testSettings = emptyList<List<String>>()
    var testEnv = emptyMap<String, String>()

    override var note: String? = null
        private set

    // ---- getting ready

    override fun ensure(rom: RommRom, onStep: (String, Long, Long) -> Unit) {
        note = null
        if (!version.exists() || version.readText() != VERSION) {
            val archive = File(Dirs.temp, "dolphin.7z")
            Web.fetch("https://dl.dolphin-emu.org/releases/$VERSION/dolphin-$VERSION-x64.7z", archive, "Dolphin") { d, t -> onStep("Getting Dolphin", d, t) }
            onStep("Unpacking Dolphin", 0, 0)
            val unpacked = File(root, "app.new")
            Archives.extract(archive, unpacked)
            val program =
                unpacked.walkTopDown().maxDepth(2).firstOrNull { it.name == "Dolphin.exe" }?.parentFile
                    ?: throw RommException("Dolphin's download had no program in it")
            if (app.exists() && !app.deleteRecursively()) throw RommException("Couldn't update Dolphin. Is a game still open?")
            if (!program.renameTo(app)) throw RommException("Couldn't put Dolphin in place")
            unpacked.deleteRecursively()
            archive.delete()
            version.writeText(VERSION)
        }
        if (Dirs.isWindows) runtime(onStep)
    }

    /** Microsoft's C++ files, which Dolphin needs and most PCs already have. */
    private fun runtime(onStep: (String, Long, Long) -> Unit) {
        val needed = runCatching { File(app, "build_info.txt").readLines().first { it.startsWith("VCToolsVersion=") }.substringAfter('=').trim().split('.')[1].toInt() }.getOrDefault(30)
        if (runtimeVersion() >= needed) return
        Timber.i("Microsoft's C++ files are ${runtimeVersion()}, Dolphin needs $needed")
        val installer = File(Dirs.temp, "vc_redist.x64.exe")
        Web.fetch("https://aka.ms/vc14/vc_redist.x64.exe", installer, "Microsoft") { d, t -> onStep("Getting a Windows part Dolphin needs", d, t) }
        onStep("Windows asks to install Microsoft Visual C++: choose Yes", 0, 0)
        val process = ProcessBuilder(installer.path, "/install", "/passive", "/norestart").start()
        if (!process.waitFor(10, TimeUnit.MINUTES)) process.destroyForcibly()
        installer.delete()
        if (runtimeVersion() < needed) throw RommException("GameCube and Wii games need Microsoft Visual C++, which wasn't installed. Press Play to try again, and choose Yes when Windows asks")
    }

    private fun runtimeVersion(): Int =
        runCatching { Advapi32Util.registryGetIntValue(WinReg.HKEY_LOCAL_MACHINE, "SOFTWARE\\Microsoft\\VisualStudio\\14.0\\VC\\Runtimes\\x64", "Minor") }.getOrDefault(0)

    // ---- saves: GameCube ones are files on a memory card, Wii ones a folder in the console's memory

    private fun isWii(rom: RommRom) = Consoles.find(rom.platformSlug, rom.platformFsSlug)?.isWii == true

    private fun saveRoot(rom: RommRom) = File(user, if (isWii(rom)) "Wii" else "GC")

    private fun code(game: File) = RommDisc.code(discs(game).first()) ?: throw RommException("${game.name} doesn't look like a GameCube or Wii disc")

    /** This game's own save files, by their path in the memory card or console folder. */
    private fun saves(rom: RommRom, code: String): Map<String, File> {
        val root = saveRoot(rom)
        val files =
            if (isWii(rom)) {
                val hex = code.toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it) }
                listOf("00010000", "00010004").map { File(root, "title/$it/$hex/data") }.flatMap { d -> d.walkTopDown().filter { it.isFile } }
            } else {
                root.walkTopDown().maxDepth(3).filter { f ->
                    f.isFile && f.extension.equals("gci", true) && f.parentFile.name.startsWith("Card ") &&
                        f.inputStream().use { String(it.readNBytes(4), Charsets.US_ASCII) } == code
                }.toList()
            }
        return files.associateBy { it.relativeTo(root).invariantSeparatorsPath }.toSortedMap()
    }

    private fun contents(files: Map<String, File>) = files.mapValues { (_, f) -> java.util.zip.CRC32().apply { update(f.readBytes()) }.value }

    override fun pack(rom: RommRom, game: File, bundle: File) {
        val files = saves(rom, code(game))
        if (files.isEmpty()) {
            bundle.delete()
            return
        }
        // Left alone when nothing changed, so the same save stays the same file everywhere
        if (bundle.exists() && runCatching { RommDisc.contents(bundle) }.getOrNull() == contents(files)) return
        val temp = File(bundle.path + ".tmp").apply { parentFile.mkdirs() }
        ZipOutputStream(temp.outputStream().buffered()).use { zip ->
            for ((name, file) in files) {
                zip.putNextEntry(ZipEntry(name).apply { time = ZIP_TIME })
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        temp.copyTo(bundle, overwrite = true)
        temp.delete()
        bundle.setLastModified(files.values.maxOf { it.lastModified() })
    }

    override fun unpack(rom: RommRom, game: File, bundle: File) {
        if (bundle.length() == 0L) return
        val code = code(game)
        val mine = saves(rom, code)
        val allowed = if (isWii(rom)) WII_SAVE else CARD_SAVE
        val incoming = RommDisc.contents(bundle).filterKeys { allowed.matches(it) && ".." !in it }
        if (incoming.isEmpty()) throw RommException("The save from RomM isn't one for this game")
        if (incoming == contents(mine)) return
        val root = saveRoot(rom)
        // Read completely first: a broken file must never touch the save that's there
        val fresh = ZipFile(bundle).use { z -> incoming.keys.associateWith { z.getInputStream(z.getEntry(it)).readBytes() } }
        val backup = File(root.parentFile.parentFile, "save-backups/$code").apply { deleteRecursively() }
        mine.forEach { (name, file) -> file.copyTo(File(backup, name).apply { parentFile.mkdirs() }, overwrite = true) }
        mine.values.forEach { it.delete() }
        fresh.forEach { (name, bytes) -> File(root, name).apply { parentFile.mkdirs() }.writeBytes(bytes) }
    }

    // ---- controllers

    /** Players whose Joy-Cons are Wii Remotes in this game. */
    private var remotes = 0

    override fun controllers(rom: RommRom): String? {
        remotes = 0
        val how = wiiControls(rom.id)
        if (isWii(rom) && how == AUTO && JoyCons.automatic && JoyCons.players > 0) {
            JoyCons.use(JoyCons.WII)?.let { return "$it Playing with a normal controller." }
            if (JoyCons.mode == JoyCons.WII) remotes = JoyCons.players.coerceAtMost(4)
        }
        return null
    }

    /** One controller as the whole file for GameCube ([gc]) or Wii controllers. */
    private fun pads(gc: Boolean, how: String): String =
        Gamepad.slots.withIndex().joinToString("") { (player, slot) ->
            val lines = if (gc) gameCube() else wiimote(how)
            "[${if (gc) "GCPad" else "Wiimote"}${player + 1}]\r\n" + (if (gc) "" else "Source = 1\r\n") + "Device = XInput/$slot/Gamepad\r\n" + lines.joinToString("") { (a, b) -> "$a = $b\r\n" }
        }

    /** Nintendo's controllers have A where Xbox ones have B. The letters are what games ask for. */
    private val nintendo get() = Gamepad.switchPad || JoyCons.players > 0

    private fun gameCube(): List<Pair<String, String>> {
        val buttons =
            if (nintendo) listOf("A" to "Button B", "B" to "Button A", "X" to "Button Y", "Y" to "Button X")
            // Like the real one: a big A, with B to its left
            else listOf("A" to "Button A", "B" to "Button X", "X" to "Button B", "Y" to "Button Y")
        return buttons.map { (a, b) -> "Buttons/$a" to "`$b`" } +
            listOf("Buttons/Z" to "`Shoulder R` | `Shoulder L`", "Buttons/Start" to "`Start`") +
            stick("Main Stick", "Left") + stick("C-Stick", "Right") + pad("D-Pad") +
            listOf(
                "Triggers/L" to "`Trigger L`", "Triggers/R" to "`Trigger R`", "Triggers/L-Analog" to "`Trigger L`", "Triggers/R-Analog" to "`Trigger R`",
                "Rumble/Motor" to "`Motor L` | `Motor R`",
            )
    }

    private fun wiimote(how: String): List<Pair<String, String>> {
        val a = if (nintendo) "`Button B`" else "`Button A`"
        val b = if (nintendo) "`Button A`" else "`Button B`"
        val x = if (nintendo) "`Button Y`" else "`Button X`"
        val y = if (nintendo) "`Button X`" else "`Button Y`"
        val always =
            listOf("Buttons/-" to "`Back`", "Buttons/+" to "`Start`", "Buttons/Home" to "`Thumb L`", "Rumble/Motor" to "`Motor L` | `Motor R`")
        val pointer =
            listOf("Up" to "Right Y+", "Down" to "Right Y-", "Left" to "Right X-", "Right" to "Right X+").map { (d, s) -> "IR/$d" to "`$s`" } +
                listOf("IR/Relative Input" to "True", "IR/Dead Zone" to "15.", "IR/Recenter" to "`Thumb R`")

        fun shake(button: String) = listOf("X", "Y", "Z").map { "Shake/$it" to button }
        return always +
            when (how) {
                SIDEWAYS ->
                    listOf("Options/Sideways Wiimote" to "True", "Extension" to "None", "Buttons/2" to a, "Buttons/1" to x, "Buttons/A" to y, "Buttons/B" to "`Trigger R` | `Trigger L`") +
                        shake("$b | `Shoulder R` | `Shoulder L`") +
                        listOf("Up" to "N` | `Left Y+", "Down" to "S` | `Left Y-", "Left" to "W` | `Left X-", "Right" to "E` | `Left X+").map { (d, s) -> "D-Pad/$d" to "`Pad $s`" }
                CLASSIC ->
                    listOf("Extension" to "Classic") +
                        // By place, which is the same on every controller
                        listOf("A" to "Button B", "B" to "Button A", "X" to "Button Y", "Y" to "Button X", "ZL" to "Trigger L", "ZR" to "Trigger R", "-" to "Back", "+" to "Start", "Home" to "Thumb L")
                            .map { (c, s) -> "Classic/Buttons/$c" to "`$s`" } +
                        stick("Classic/Left Stick", "Left") + stick("Classic/Right Stick", "Right") + pad("Classic/D-Pad") +
                        listOf("Classic/Triggers/L" to "`Shoulder L`", "Classic/Triggers/R" to "`Shoulder R`", "Classic/Triggers/L-Analog" to "`Shoulder L`", "Classic/Triggers/R-Analog" to "`Shoulder R`")
                else ->
                    listOf("Extension" to "Nunchuk", "Buttons/A" to a, "Buttons/B" to "`Trigger R`", "Buttons/1" to x, "Buttons/2" to y, "Nunchuk/Buttons/C" to "`Shoulder L`", "Nunchuk/Buttons/Z" to "`Trigger L`") +
                        shake(b) + listOf("X", "Y", "Z").map { "Nunchuk/Shake/$it" to "`Shoulder R`" } +
                        stick("Nunchuk/Stick", "Left") + pad("D-Pad") + pointer
            }
    }

    private fun stick(name: String, side: String) =
        listOf("Up" to "Y+", "Down" to "Y-", "Left" to "X-", "Right" to "X+").map { (d, s) -> "$name/$d" to "`$side $s`" }

    private fun pad(name: String) = listOf("Up" to "N", "Down" to "S", "Left" to "W", "Right" to "E").map { (d, s) -> "$name/$d" to "`Pad $s`" }

    // ---- playing

    override fun run(rom: RommRom, game: File, whilePlaying: (Process) -> Unit) {
        val wii = isWii(rom)
        val how = if (wii) wiiControls(rom.id).let { if (it == AUTO) NUNCHUK else it } else GAMECUBE
        val config = File(user, "Config").apply { mkdirs() }
        val gc = how == GAMECUBE
        val picture = presets().first { it.id == SwitchGames.preset(rom.id) }
        val settings =
            SETTINGS +
                (0..3).map { listOf("Dolphin", "Core", "SIDevice$it", if (gc && (it == 0 || it < Gamepad.slots.size)) "6" else "0") } +
                listOf(
                    listOf("Dolphin", "Core", "WiimoteContinuousScanning", if (remotes > 0 || how == REAL) "True" else "False"),
                    listOf("GFX", "Settings", "InternalResolution", "${picture.scale}"),
                    listOf("GFX", "Settings", "MSAA", if (picture.smooth) "0x00000004" else "0x00000001"),
                    listOf("GFX", "Enhancements", "MaxAnisotropy", if (picture.scale > 2) "4" else "0"),
                ) + testSettings
        for ((name, lines) in settings.groupBy { it[0] }) change(File(config, "$name.ini"), lines.map { Triple(it[1], it[2], it[3]) })
        // Without a controller there's no file, and Dolphin uses the keyboard
        file(File(config, "GCPadNew.ini"), if (gc) pads(true, how) else "")
        file(
            File(config, "WiimoteNew.ini"),
            when {
                remotes > 0 || how == REAL -> (1..4).joinToString("") { "[Wiimote$it]\r\nSource = ${if (how == REAL || it <= remotes) 2 else 0}\r\n" }
                gc -> "[Wiimote1]\r\nSource = 0\r\n"
                else -> pads(false, how)
            },
        )
        if (command().first().endsWith("Dolphin.exe")) SteamPad.prepare(app, Gamepad.steam || Gamepad.switchPad || testEnv.isNotEmpty())

        val builder =
            ProcessBuilder(command() + listOf("-u", user.path, "-b", "-e", playlist(game).path)).directory(app)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
        if (Gamepad.steam || Gamepad.switchPad) builder.environment()["ROMM_PAD"] = "1"
        builder.environment() += testEnv
        val started = System.currentTimeMillis()
        val process = builder.start()
        whilePlaying(process)
        thread(isDaemon = true, name = "dolphin-exit") {
            while (process.isAlive) {
                if (Gamepad.wantsOut) {
                    close(process)
                    return@thread
                }
                Thread.sleep(100)
            }
        }
        val code = process.waitFor()
        val seconds = (System.currentTimeMillis() - started) / 1000
        Timber.i("Dolphin closed with $code after ${seconds}s")
        if (code != 0 && !closing) throw RommException(if (seconds < 20) "The game didn't start (code $code)" else "The game stopped unexpectedly (code $code)")
        closing = false
    }

    @Volatile
    private var closing = false

    /** Closes its window, as you would. Only stopped by force if that doesn't work. */
    fun close(process: Process) {
        closing = true
        // Asked more than once: it doesn't listen while it's busy starting
        for (attempt in 1..6) {
            runCatching {
                User32.INSTANCE.EnumWindows({ window: HWND, _ ->
                    val owner = IntByReference()
                    User32.INSTANCE.GetWindowThreadProcessId(window, owner)
                    if (owner.value == process.pid().toInt() && User32.INSTANCE.IsWindowVisible(window)) User32.INSTANCE.PostMessage(window, WinUser.WM_CLOSE, null, null)
                    true
                }, null)
            }.onFailure { Timber.w(it, "Couldn't close Dolphin's window") }
            if (process.waitFor(3, TimeUnit.SECONDS)) return
        }
        if (process.isAlive) {
            Timber.i("Dolphin didn't close by itself")
            process.destroyForcibly()
        }
    }

    /** A game on several discs is played from a list of them, so the next one goes in by itself. */
    private fun playlist(game: File): File {
        val discs = discs(game)
        if (discs.size < 2) return game
        return File(root, "discs.m3u").apply { writeText(discs.joinToString("\n") { it.path } + "\n") }
    }

    private fun discs(game: File): List<File> =
        game.parentFile.listFiles().orEmpty().filter { it.isFile && it.extension.equals(game.extension, true) && DISC.containsMatchIn(it.name) }.sortedBy { it.name.lowercase() }
            .takeIf { it.size > 1 && game in it } ?: listOf(game)

    private fun file(file: File, text: String) {
        if (text.isEmpty()) file.delete() else file.writeText(text)
    }

    /** Changes these settings (section, name, value) and leaves every other one as it is. */
    private fun change(file: File, settings: List<Triple<String, String, String>>) {
        val sections = linkedMapOf<String, LinkedHashMap<String, String>>()
        var section = ""
        if (file.exists()) {
            for (line in file.readLines()) {
                val l = line.trim()
                if (l.startsWith("[") && l.endsWith("]")) section = l.trim('[', ']')
                else if ('=' in l) sections.getOrPut(section) { linkedMapOf() }[l.substringBefore('=').trim()] = l.substringAfter('=').trim()
            }
        }
        for ((s, name, value) in settings) sections.getOrPut(s) { linkedMapOf() }[name] = value
        file.writeText(sections.entries.joinToString("") { (s, values) -> "[$s]\r\n" + values.entries.joinToString("") { "${it.key} = ${it.value}\r\n" } })
    }

    class Preset(val id: String, val scale: Int, val smooth: Boolean, val about: String) {
        val name = id.replaceFirstChar(Char::uppercase)
    }

    companion object {
        const val VERSION = "2612"
        private const val ZIP_TIME = 1_262_304_000_000L
        private val CARD_SAVE = Regex("^[A-Za-z]+/Card [AB]/[^/]+\\.gci$", RegexOption.IGNORE_CASE)
        private val WII_SAVE = Regex("^title/0001000[04]/[0-9a-f]{8}/data/.+")
        private val DISC = Regex("\\bdis[ck] ?\\d", RegexOption.IGNORE_CASE)

        private val SETTINGS =
            listOf(
                listOf("Dolphin", "Analytics", "Enabled", "False"),
                listOf("Dolphin", "Analytics", "PermissionAsked", "True"),
                listOf("Dolphin", "AutoUpdate", "UpdateTrack", ""),
                listOf("Dolphin", "Interface", "ConfirmStop", "False"),
                listOf("Dolphin", "Interface", "OnScreenDisplayMessages", "False"),
                listOf("Dolphin", "Interface", "SkipNKitWarning", "True"),
                listOf("Dolphin", "Display", "Fullscreen", "True"),
                listOf("Dolphin", "Core", "SlotA", "8"), // a memory card that's a folder with one file for each save
                listOf("Dolphin", "Core", "AutoDiscChange", "True"),
                listOf("GFX", "Settings", "ShaderCompilationMode", "2"), // no stutter while it gets new shaders ready
            )

        const val AUTO = "auto"
        const val NUNCHUK = "nunchuk"
        const val SIDEWAYS = "sideways"
        const val CLASSIC = "classic"
        const val GAMECUBE = "gamecube"
        const val REAL = "real"

        val wiiChoices =
            listOf(
                Triple(AUTO, "Automatic", "Joy-Cons are real Wii Remotes; other controllers a Remote + Nunchuk"),
                Triple(NUNCHUK, "Remote + Nunchuk", "right stick points, left stick moves, B shakes"),
                Triple(SIDEWAYS, "Sideways Remote", "New Super Mario Bros. and other games held like a NES controller"),
                Triple(CLASSIC, "Classic Controller", "Virtual Console and many fighting games"),
                Triple(GAMECUBE, "GameCube controller", "games that take one, like Smash Bros. Brawl and Mario Kart"),
                Triple(REAL, "Real Wii Remotes", "your own, on Bluetooth or a DolphinBar"),
            )

        fun wiiControls(romId: Int): String = Settings.text("wii:$romId", AUTO)

        fun setWiiControls(romId: Int, id: String) = Settings.setText("wii:$romId", id)

        fun wiiControlsName(id: String) = wiiChoices.firstOrNull { it.first == id }?.second ?: "Automatic"

        private fun screenLines() = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode.height }.getOrDefault(1080)

        fun presets(screen: Int = screenLines()): List<Preset> {
            val fit = if (screen <= 1200) 3 else if (screen <= 1600) 4 else 6
            return listOf(
                Preset("low", 1, false, "480p, like the console; for laptops"),
                Preset("medium", 2, false, "720p, twice as sharp as the console"),
                Preset("high", fit, false, "${mapOf(3 to "1080p", 4 to "1440p", 6 to "4K")[fit]}, sharp on this screen; needs a graphics card"),
                Preset("max", fit, true, "as High, with smooth edges; strong graphics cards only"),
            )
        }
    }
}
