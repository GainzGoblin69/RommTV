package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommExtras
import com.swordfish.lemuroid.lib.romm.RommFirmware
import com.swordfish.lemuroid.lib.romm.RommRom
import timber.log.Timber
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Switch games run in a separate add-on that isn't part of RomM TV, as on Android (see SwitchAddon there). Whoever
 * runs the RomM server keeps it ("RommTV-Switch-Windows.7z"), with their own prod.keys and firmware, in the Switch
 * platform's firmware. Saves travel in the same form as Android's, so they carry on between the two.
 */
class SwitchGames(private val client: RommClient) : OwnProgram {
    private val root get() = File(Dirs.base, "switch").apply { mkdirs() }
    private val app get() = File(root, "app")

    /** The add-on keeps everything of its own (keys, firmware, saves, shaders) here. */
    private val user get() = File(app, "user")
    private val version get() = File(root, "version.txt")

    /** What starts the add-on. The automatic test puts a stand-in here. */
    var command: () -> List<String> = { listOf(File(app, "RommTV-Switch.exe").path) }

    private class Game(val id: String, val saves: Map<String, File>)

    private val known = mutableMapOf<Int, Game>()

    val isInstalled get() = version.exists()

    // ---- getting ready

    private fun RommFirmware.fingerprint() = "${md5.orEmpty()}-$size"

    /** The add-on, the owner's keys and the firmware, from the server. */
    override fun ensure(rom: RommRom, onStep: (String, Long, Long) -> Unit) {
        val answer = runCatching { client.firmware(rom.platformId) }
        val files = answer.getOrNull()
        val addon = files?.firstOrNull { it.fileName.startsWith("RommTV-Switch-Windows", true) && it.fileName.endsWith(".7z", true) }
        if (!isInstalled || (addon != null && version.readText() != addon.fingerprint())) {
            if (files == null) throw RommException("Couldn't check your RomM server for the Switch add-on: ${answer.exceptionOrNull()?.message}")
            if (addon == null) {
                throw RommException("Switch games need the RomM TV Switch add-on for Windows. Put RommTV-Switch-Windows.7z in the Switch platform's firmware in RomM, then try again.")
            }
            onStep("Getting the Switch add-on", 0, 0)
            val archive = File(Dirs.temp, "switch-addon.7z")
            client.download(client.firmwareUrl(addon), archive)
            val fresh = File(root, "app.new")
            Archives.extract(archive, fresh)
            archive.delete()
            if (fresh.list().isNullOrEmpty()) throw RommException("The Switch add-on's file is empty")
            // Only the program is replaced: "user" has the keys and the saves
            app.mkdirs()
            app.listFiles()!!.filter { it.name != "user" }.forEach { if (!it.deleteRecursively()) throw RommException("Couldn't update the Switch add-on. Is a Switch game still open?") }
            fresh.listFiles()!!.filter { it.name != "user" }.forEach { it.copyRecursively(File(app, it.name), overwrite = true) }
            fresh.deleteRecursively()
            version.writeText(addon.fingerprint())
        }
        user.mkdirs()
        val keys = File(user, "keys/prod.keys")
        if (keys.length() == 0L) {
            onStep("Setting up", 0, 0)
            installKeys(files ?: throw RommException("Couldn't get the Switch keys from your RomM server: ${answer.exceptionOrNull()?.message}"), keys)
        }
        val registered = File(user, "nand/system/Contents/registered")
        if (files != null && registered.list().isNullOrEmpty()) {
            // Many games run without it, so a problem here doesn't stop the game
            runCatching { installFirmware(files, registered, onStep) }.onFailure { Timber.w(it, "Couldn't install the Switch firmware") }
        }
        framesProblem = null
        extrasProblem = null
        if (frames(rom.id) != OFF && !framesReady()) {
            onStep("Setting up extra frames, the first time only", 0, 0)
            // The game is playable without them
            runCatching { installFrames(files) }.onFailure {
                Timber.w(it, "No extra frames")
                framesProblem = "Played without extra frames: ${it.message}."
            }
        }
    }

    // ---- updates and DLC

    /** What's worth saying about the last game's update and DLC. */
    private var extrasProblem: String? = null

    /** What the add-on needs to know to use them. */
    private fun extrasFor(rom: RommRom, game: File): Map<String, String> =
        listOfNotNull(
            RommExtras.folder(game.parentFile, RommExtras.UPDATE).takeIf { usesUpdate(rom.id) && RommExtras.have(game.parentFile, RommExtras.UPDATE).isNotEmpty() }?.let { "ROMM_UPDATE" to it.path },
            RommExtras.folder(game.parentFile, RommExtras.DLC).takeIf { RommExtras.have(game.parentFile, RommExtras.DLC).isNotEmpty() }?.let { "ROMM_DLC" to it.path },
        ).toMap()

    override fun extras(rom: RommRom, game: File, onStep: (String, Long, Long) -> Unit) {
        // The game is playable without them
        runCatching { RommExtras.sync(client, rom.id, game.parentFile) { d, t -> onStep("Getting its update and DLC", d, t) } }.onFailure {
            Timber.w(it, "Couldn't get updates and DLC")
            if (it is RommException) extrasProblem = "Couldn't get this game's update or DLC: ${it.message}."
        }
        val env = extrasFor(rom, game)
        if (env.isEmpty()) {
            if (RommExtras.have(game.parentFile, RommExtras.UPDATE).isEmpty()) Settings.setText("version:${rom.id}", "")
            return
        }
        onStep("Checking its update and DLC", 0, 0)
        val said = runCatching { answers(game, env) }.onFailure { Timber.w(it, "Couldn't check updates and DLC") }.getOrNull() ?: return
        val update = said["update"]?.removePrefix("v") ?: return // an older add-on, which doesn't know about them
        val dlc = said["dlc"]?.toIntOrNull() ?: 0
        if (update.isNotBlank()) Settings.setText("version:${rom.id}", update)
        Timber.i("Update '$update', $dlc DLC")
        val unread = listOfNotNull("update".takeIf { "ROMM_UPDATE" in env && update.isBlank() }, "DLC".takeIf { "ROMM_DLC" in env && dlc == 0 })
        if (unread.isNotEmpty()) {
            extrasProblem = "This game's ${unread.joinToString(" and ")} couldn't be used, so you played without. It may need newer keys than the prod.keys in RomM, or belong to another version of the game."
        }
    }

    // ---- extra frames, made between the real ones with the owner's own Lossless.dll

    override val note get() = listOfNotNull(extrasProblem, framesProblem).joinToString(" ").ifBlank { null }

    /** Joy-Cons as real Switch controllers, with their motion, for this game only. */
    override fun controllers(rom: RommRom) = JoyCons.use(JoyCons.SWITCH)

    /** Why the last game didn't have the extra frames you chose, if it didn't. */
    var framesProblem: String? = null
        private set

    private val lossless get() = File(user, "lossless/Lossless.dll")

    /** Says which add-on the file was set up by: a newer one does it again. */
    private val framesMark get() = File(user, "lossless/ready.txt")

    private fun framesReady() = lossless.length() > 0 && framesMark.exists() && framesMark.readText() == version.readText()

    private fun installFrames(files: List<RommFirmware>?) {
        if (lossless.length() == 0L) {
            val file =
                (files ?: throw RommException("couldn't reach your RomM server")).firstOrNull { it.fileName.endsWith("lossless.dll", true) }
                    ?: throw RommException("Lossless.dll isn't in the Switch platform's firmware in RomM")
            lossless.parentFile.mkdirs()
            client.download(client.firmwareUrl(file), lossless)
        }
        val answer = File(Dirs.temp, "switch-frames.txt").apply { delete() }
        val process = start(listOf(File(Dirs.temp, "none.nsp").path), mapOf("ROMM_SETUP_FRAMES" to answer.path))
        if (!process.waitFor(5, TimeUnit.MINUTES)) process.destroyForcibly()
        when (val said = answer.takeIf { it.exists() }?.readText()?.trim()) {
            "0" -> framesMark.writeText(version.readText())
            null -> throw RommException("the Switch add-on in RomM is too old for them")
            else -> {
                lossless.delete()
                throw RommException("your Lossless.dll couldn't be used (code $said). It should come from the Lossless Scaling folder on Steam")
            }
        }
    }

    private fun List<RommFirmware>.zips() = filter { it.fileName.endsWith(".zip", true) }

    private fun List<RommFirmware>.keyZip() = zips().firstOrNull { "key" in it.fileName.lowercase() }

    private fun installKeys(files: List<RommFirmware>, keys: File) {
        keys.parentFile.mkdirs()
        val temp = File(Dirs.temp, "switch-keys.zip")
        try {
            for (name in listOf("title.keys", "prod.keys")) {
                val dest = File(keys.parentFile, name)
                files.firstOrNull { it.fileName.endsWith(name, true) }?.let { client.download(client.firmwareUrl(it), dest) }
            }
            if (keys.length() == 0L) {
                files.keyZip()?.let { zip ->
                    client.download(client.firmwareUrl(zip), temp)
                    ZipFile(temp).use { z ->
                        z.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                            val name = e.name.substringAfterLast('/').lowercase()
                            if (name == "prod.keys" || name == "title.keys") z.getInputStream(e).use { i -> File(keys.parentFile, name).outputStream().use { i.copyTo(it) } }
                        }
                    }
                }
            }
        } finally {
            temp.delete()
        }
        if (keys.length() == 0L) {
            throw RommException("Your prod.keys file isn't in RomM's firmware for the Switch platform. Upload it there (not as a game), then try again.")
        }
    }

    private fun installFirmware(files: List<RommFirmware>, registered: File, onStep: (String, Long, Long) -> Unit) {
        val zip = (files.zips() - setOfNotNull(files.keyZip())).let { rest -> rest.firstOrNull { "firmware" in it.fileName.lowercase() } ?: rest.maxByOrNull { it.size } }
        val loose = files.filter { it.fileName.endsWith(".nca", true) }
        if (zip == null && loose.isEmpty()) return
        onStep("Getting the Switch firmware", 0, 0)
        // Complete before it's put in place: half a firmware is worse than none
        val fresh = File(root, "firmware.new").apply { deleteRecursively(); mkdirs() }
        val temp = File(Dirs.temp, "switch-firmware.zip")
        try {
            if (zip != null) {
                client.download(client.firmwareUrl(zip), temp)
                ZipFile(temp).use { z ->
                    z.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".nca", true) }.forEach { e ->
                        z.getInputStream(e).use { i -> File(fresh, Dirs.safeName(e.name.substringAfterLast('/'))).outputStream().use { i.copyTo(it) } }
                    }
                }
            } else {
                loose.forEachIndexed { n, f ->
                    onStep("Getting the Switch firmware", n.toLong(), loose.size.toLong())
                    client.download(client.firmwareUrl(f), File(fresh, Dirs.safeName(f.fileName.substringAfterLast('/'))))
                }
            }
            check(!fresh.list().isNullOrEmpty()) { "There's no firmware in that file" }
            registered.deleteRecursively()
            fresh.copyRecursively(registered, overwrite = true)
        } finally {
            temp.delete()
            fresh.deleteRecursively()
        }
    }

    /** Asks the add-on what the game is, which needs the keys. */
    private fun ask(rom: RommRom, game: File): Game {
        known[rom.id]?.let { return it }
        val said = answers(game)
        if (said["keys"] == "0") {
            // So a corrected file is fetched next time
            File(user, "keys/prod.keys").delete()
            throw RommException("The prod.keys file in RomM is missing something, or isn't a prod.keys file")
        }
        val id = said["id"].orEmpty()
        if (id.isBlank() || id.all { it == '0' }) throw RommException("Couldn't read this game with your keys. It may need newer ones")
        val path = said["save"]?.trim('/', '\\')?.takeIf { it.isNotBlank() } ?: throw RommException("Couldn't find this game's save folder")
        val mine = File(user, "nand/$path")
        // The few games that save for the whole console, not for one player
        val device = File(mine.parentFile.parentFile, "0".repeat(32) + "/" + mine.name)
        return Game(id, mapOf("account" to mine, "device" to device)).also { known[rom.id] = it }
    }

    private fun answers(game: File, env: Map<String, String> = emptyMap()): Map<String, String> {
        val answer = File(Dirs.temp, "switch-info.txt").apply { delete() }
        val process = start(listOf(game.path), env + mapOf("ROMM_INFO" to answer.path))
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw RommException("The Switch add-on is taking too long to start")
        }
        if (!answer.exists()) throw RommException("The Switch add-on couldn't start (code ${process.exitValue()})")
        return answer.readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=').trim() }
    }

    private fun start(args: List<String>, env: Map<String, String>): Process =
        ProcessBuilder(command() + args).directory(app)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
            .apply { environment() += env }.start()

    // ---- saves

    private fun contents(zip: File): Map<String, Long> =
        ZipFile(zip).use { z -> z.entries().asSequence().filter { !it.isDirectory }.associate { it.name to it.crc } }

    private fun contents(game: Game): Map<String, Long> =
        game.saves.flatMap { (kind, folder) ->
            folder.walkTopDown().filter { it.isFile }.map { f ->
                "$kind/${f.relativeTo(folder).invariantSeparatorsPath}" to CRC32().apply { update(f.readBytes()) }.value
            }
        }.toMap()

    /** Packs the game's save into [bundle]. Left alone when nothing changed, so the same save stays the same file everywhere. */
    override fun pack(rom: RommRom, game: File, bundle: File) {
        val info = ask(rom, game)
        val now = contents(info)
        if (now.isEmpty()) {
            bundle.delete()
            return
        }
        if (bundle.exists() && runCatching { contents(bundle) }.getOrNull() == now) return
        val temp = File(bundle.path + ".tmp").apply { parentFile.mkdirs() }
        var newest = 0L
        ZipOutputStream(temp.outputStream().buffered()).use { zip ->
            info.saves.forEach { (kind, folder) ->
                folder.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
                    zip.putNextEntry(ZipEntry(kind + "/" + f.relativeTo(folder).invariantSeparatorsPath).apply { time = ZIP_TIME })
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    newest = maxOf(newest, f.lastModified())
                }
            }
        }
        temp.copyTo(bundle, overwrite = true)
        temp.delete()
        bundle.setLastModified(newest)
    }

    /** Puts [bundle] in place as the game's save, unless it already is. The one it replaces is kept beside it. */
    override fun unpack(rom: RommRom, game: File, bundle: File) {
        if (bundle.length() == 0L) return
        val info = ask(rom, game)
        val incoming = contents(bundle)
        if (incoming == contents(info)) return
        val fresh = File(root, "save.new")
        // Unpacked completely first: a broken file must never touch the save that's there
        Archives.extract(bundle, fresh)
        try {
            check(fresh.walkTopDown().any { it.isFile }) { "The save is empty" }
            info.saves.forEach { (kind, folder) ->
                val from = File(fresh, kind)
                if (!from.isDirectory) return@forEach
                if (folder.isDirectory) {
                    val backup = File(root, "save-backups/${info.id}/$kind").apply { deleteRecursively() }
                    folder.copyRecursively(backup, overwrite = true)
                    folder.deleteRecursively()
                }
                from.copyRecursively(folder, overwrite = true)
            }
        } finally {
            fresh.deleteRecursively()
        }
    }

    // ---- playing

    /** Runs the game and waits until you quit. */
    override fun run(rom: RommRom, game: File, whilePlaying: (Process) -> Unit) {
        val loaded = File(Dirs.temp, "switch-loaded.txt").apply { delete() }
        val picture = presets().first { it.id == preset(rom.id) }
        val env =
            mapOf(
                "ROMM_LOADED" to loaded.path, "ROMM_DOCKED" to if (picture.docked) "1" else "0", "ROMM_SCALE" to picture.scale.toString(),
                "ROMM_PLAYERS" to Players.asKinds, "ROMM_ANISO" to picture.aniso.toString(), "ROMM_FILTER" to picture.filter.toString(),
            ) + extrasFor(rom, game) + if (frames(rom.id) != OFF && framesReady()) mapOf("ROMM_FRAMES" to frames(rom.id)) else emptyMap()
        val started = System.currentTimeMillis()
        val process = start(listOf("-f", game.path), env)
        whilePlaying(process)
        val code = process.waitFor()
        val seconds = (System.currentTimeMillis() - started) / 1000
        Timber.i("The Switch add-on closed with $code after ${seconds}s")
        if (!loaded.exists()) throw RommException("The game didn't start" + (lastProblem()?.let { " ($it)" } ?: " (code $code)"))
        if (code == 0) {
            crashReport(rom.id).delete()
            return
        }
        val extras = extrasFor(rom, game)
        keepReport(rom, game, code, seconds)
        val tip =
            when {
                "ROMM_UPDATE" in extras -> "Try the original version, without its update"
                else -> "A lower Graphics setting can help"
            }
        throw RommException("The game crashed after ${if (seconds < 90) "$seconds seconds" else "${seconds / 60} minutes"}. $tip")
    }

    /** The log of a crash is kept apart: the next Switch game starts a new one. */
    private fun keepReport(rom: RommRom, game: File, code: Int, seconds: Long) {
        runCatching {
            val log = File(user, "log/eden_log.txt").takeIf { it.exists() }?.readText().orEmpty()
            val extras = listOf(RommExtras.UPDATE, RommExtras.DLC).flatMap { kind -> RommExtras.have(game.parentFile, kind).map { "$kind: ${it.name} (${it.length()} bytes)" } }
            val about =
                listOf(
                    rom.title, "RomM TV ${Version.name}, add-on ${version.readText()}", "Ended with ${"%x".format(code)} after $seconds seconds",
                    "Game: ${game.name} (${game.length()} bytes)", *extras.toTypedArray(),
                    "Update used: ${usesUpdate(rom.id)}, version ${version(rom.id)}", "Graphics ${preset(rom.id)}, extra frames ${frames(rom.id)}",
                )
            crashReport(rom.id).apply { parentFile.mkdirs() }.writeText(about.joinToString("\r\n") + "\r\n\r\n" + log.takeLast(4_000_000))
        }.onFailure { Timber.w(it, "Couldn't keep the crash report") }
    }

    private fun lastProblem(): String? =
        runCatching {
            File(user, "log").listFiles()!!.filter { it.isFile }.maxBy { it.lastModified() }.readLines()
                .lastOrNull { "<Critical>" in it }?.substringAfter("<Critical>")?.substringAfter(": ")?.trim()?.take(160)
        }.getOrNull()

    // ---- Low / Medium / High / Max, chosen for each game

    class Preset(val id: String, val docked: Boolean, val scale: Int, val aniso: Int, val filter: Int, val about: String) {
        val lines = ((if (docked) 1080 else 720) * SCALES.getValue(scale)).toInt()
        val name = id.replaceFirstChar(Char::uppercase)
    }

    companion object {
        /** A fixed time, so the same save always makes the same file. */
        private const val ZIP_TIME = 1_262_304_000_000L

        /** The add-on's own numbers for how much bigger than the console it draws. */
        private val SCALES = mapOf(3 to 1f, 4 to 1.25f, 5 to 1.5f, 6 to 2f, 7 to 3f)
        private const val BILINEAR = 1
        private const val FSR = 6

        const val OFF = "off"

        /** What the add-on said about the last crash of a game, if its last run was one. */
        fun crashReport(romId: Int) = File(Dirs.base, "crash-reports/$romId.txt")

        /** Whether the game's update is used. Off plays the version on the cartridge. */
        fun usesUpdate(romId: Int) = Settings.text("update:$romId", "on") == "on"

        fun setUsesUpdate(romId: Int, on: Boolean) = Settings.setText("update:$romId", if (on) "on" else "off")

        /** The version the update brings, once the add-on has read it. */
        fun version(romId: Int) = Settings.text("version:$romId", "")

        /** "off", "0" for twice as many, or the rate to aim for. */
        fun frames(romId: Int): String = Settings.text("frames:$romId", OFF)

        fun setFrames(romId: Int, id: String) = Settings.setText("frames:$romId", id)

        private fun screenRate() = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode.refreshRate }.getOrDefault(60)

        /** What there is to choose, for a screen of [rate] Hz: how it's kept, its name, and what it's for. */
        fun frameChoices(rate: Int = screenRate()): List<Triple<String, String, String>> =
            listOf(Triple(OFF, "Off", "just the game's own frames"), Triple("0", "Double", "30 FPS looks like 60, 60 looks like 120")) +
                listOf(60, 90, 120, 144, 165, 240).filter { rate >= it - 1 }.map { Triple("$it", "Aim for $it FPS", "adds as many as it takes") }

        fun framesName(id: String) = frameChoices(999).firstOrNull { it.first == id }?.second ?: "Off"

        fun preset(romId: Int): String = Settings.text("graphics:$romId", "medium")

        fun setPreset(romId: Int, id: String) = Settings.setText("graphics:$romId", id)

        private fun screenLines() = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode.height }.getOrDefault(1080)

        fun presets(screen: Int = screenLines()): List<Preset> {
            val high = listOf(5, 6).firstOrNull { 1080 * SCALES.getValue(it) >= screen * 0.95f } ?: 6
            return listOf(
                Preset("low", false, 3, 1, FSR, "for laptops and older graphics cards"),
                Preset("medium", true, 3, 2, BILINEAR, "like a Switch on a TV"),
                Preset("high", true, high, 4, BILINEAR, if (1080 * SCALES.getValue(high) >= screen * 0.95f) "sharp on this screen; needs a gaming PC" else "sharper; needs a gaming PC"),
                Preset("max", true, high + 1, 5, BILINEAR, "strong graphics cards only"),
            )
        }
    }
}
