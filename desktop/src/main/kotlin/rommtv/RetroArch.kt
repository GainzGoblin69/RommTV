package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import okhttp3.Request
import timber.log.Timber
import java.io.File

/** Sets up a private copy of RetroArch (it doesn't touch one you already have) and runs games in it. */
class RetroArch {
    private val root get() = Dirs.retroArch
    private val exe get() = File(root, "app/retroarch.exe")
    private val cores get() = File(root, "cores").apply { mkdirs() }
    val system get() = File(root, "system").apply { mkdirs() }

    /** What was earned in the last game. */
    var achievements: RaAccount.Session? = null

    /** Whether the next game goes on from its automatic save state. */
    var resume = false

    /** Only the automatic test sets these: extra settings and options, so it runs without a graphics card. */
    var testConfig = ""
    var testArgs = emptyList<String>()
    var testSeconds = 0L
    var testEnv = emptyMap<String, String>()

    /** Starts RetroArch, with the Steam Controller's files beside it if that's the controller in use. */
    private fun start(command: List<String>): Process {
        val builder =
            ProcessBuilder(command).directory(exe.parentFile)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
        val name = Players.pads.firstOrNull { it.on && it.source.startsWith("S") }?.kind?.label ?: "Controller"
        if (SteamPad.prepare(exe.parentFile, Players.needed, name)) Players.tell(builder.environment())
        builder.environment() += testEnv
        return builder.start()
    }

    fun isReady(console: Console) = exe.exists() && core(console).exists()

    private fun core(console: Console) = File(cores, "${console.core}_libretro.dll")

    fun ensure(console: Console, onStep: (String, Long, Long) -> Unit) {
        if (!exe.exists()) {
            val archive = File(Dirs.temp, "RetroArch.7z")
            val version = newest()
            Web.fetch("$BUILDBOT/stable/$version/windows/x86_64/RetroArch.7z", archive, "RetroArch") { d, t -> onStep("Getting RetroArch", d, t) }
            onStep("Unpacking RetroArch", 0, 0)
            val unpacked = File(root, "app.new").apply { deleteRecursively() }
            Archives.extract(archive, unpacked)
            // The archive holds one folder with everything in it
            val program =
                unpacked.walkTopDown().maxDepth(2).firstOrNull { it.name == "retroarch.exe" }?.parentFile
                    ?: throw RommException("RetroArch's download had no program in it")
            File(root, "app").deleteRecursively()
            if (!program.renameTo(File(root, "app"))) throw RommException("Couldn't put RetroArch in place")
            unpacked.deleteRecursively()
            archive.delete()
        }
        if (!core(console).exists()) {
            val zip = File(Dirs.temp, "${console.core}.zip")
            Web.fetch("$BUILDBOT/nightly/windows/x86_64/latest/${console.core}_libretro.dll.zip", zip, "RetroArch") { d, t ->
                onStep("Getting the ${console.name} emulator", d, t)
            }
            val unpacked = File(Dirs.temp, console.core)
            Archives.extract(zip, unpacked)
            if (!File(unpacked, core(console).name).renameTo(core(console))) {
                throw RommException("Couldn't put the ${console.name} emulator in place")
            }
            unpacked.deleteRecursively()
            zip.delete()
        }
        // The PSP emulator comes in two parts
        if (console.core == "ppsspp" && !File(system, "PPSSPP/compat.ini").exists()) {
            val zip = File(Dirs.temp, "PPSSPP.zip")
            Web.fetch("$BUILDBOT/assets/system/PPSSPP.zip", zip, "RetroArch") { d, t -> onStep("Getting the PSP emulator's files", d, t) }
            val unpacked = File(system, "PPSSPP.new")
            Archives.extract(zip, unpacked)
            val files = unpacked.walkTopDown().firstOrNull { it.name == "compat.ini" }?.parentFile ?: throw RommException("The PSP emulator's download was empty")
            val dest = File(system, "PPSSPP").apply { deleteRecursively() }
            if (!files.renameTo(dest)) throw RommException("Couldn't put the PSP emulator's files in place")
            unpacked.deleteRecursively()
            zip.delete()
        }
    }

    /** This game's own choices, put in the core's settings. Everything else in there stays as you set it in RetroArch. */
    private fun choices(console: Console, romId: Int) {
        val wanted = linkedMapOf<String, String>()
        console.sharpness?.let { (key, value) -> wanted[key] = value(Sharpness.presets(console).first { it.id == SwitchGames.preset(romId) }.scale) }
        console.screens?.let { (key, values) -> wanted[key] = values[Screens.choices.indexOfFirst { it.first == Screens.of(romId) }] }
        if (console.core == DsSystem.CORE) {
            wanted["melonds_sysfile_mode"] = if (DsSystem.complete(system)) "native" else "builtin"
            if (DsSystem.complete(system)) wanted["melonds_firmware_nds_path"] = DsSystem.FIRMWARE
        }
        if (wanted.isEmpty()) return
        val file = File(root, "app/config/${console.coreName}/${console.coreName}.opt").apply { parentFile.mkdirs() }
        val others = if (file.exists()) file.readLines().filter { line -> line.isNotBlank() && line.substringBefore('=').trim() !in wanted } else emptyList()
        file.writeText((others + wanted.map { (k, v) -> "$k = \"$v\"" }).joinToString("\n") + "\n")
    }

    private fun newest(): String =
        runCatching {
            RommClient.http.newCall(Request.Builder().url("$BUILDBOT/stable/").build()).execute().use { r ->
                Regex("""stable/(\d+)\.(\d+)\.(\d+)""").findAll(r.body!!.string())
                    .map { m -> m.groupValues.drop(1).map { it.toInt() } }
                    .maxWithOrNull(compareBy({ it[0] }, { it[1] }, { it[2] }))!!.joinToString(".")
            }
        }.onFailure { Timber.w(it, "Couldn't list RetroArch versions") }.getOrDefault("1.22.2")

    /** RetroArch on its own, for its settings (controllers, shaders and so on). Null if it isn't set up yet. */
    fun openMenu(): Process? {
        if (!exe.exists()) return null
        val config = File(root, "retroarch.cfg")
        if (!config.exists()) config.writeText(DEFAULTS)
        return start(listOf(exe.path, "--menu", "--config", config.path))
    }

    /** Runs the game and waits until you quit. [saveDir] is this game's own save folder. */
    fun run(console: Console, game: File, saveDir: File, whilePlaying: (Process) -> Unit = {}) {
        saveDir.mkdirs()
        saveDir.name.toIntOrNull()?.let { choices(console, it) }
        val config = File(root, "retroarch.cfg")
        if (!config.exists()) config.writeText(DEFAULTS)
        val states = File(Dirs.base, "states/${saveDir.name}").apply { mkdirs() }
        States.flatten(states)
        // Set on every start, whatever the settings file says: saves have to be where we look for them
        val overrides = File(root, "rommtv.cfg")
        overrides.writeText(
            """
            savefile_directory = "${saveDir.path}"
            savestate_directory = "${states.path}"
            system_directory = "${system.path}"
            libretro_directory = "${cores.path}"
            rgui_config_directory = "${File(root, "app/config").path}"
            global_core_options = "false"
            sort_savefiles_enable = "false"
            sort_savefiles_by_content_enable = "false"
            savefiles_in_content_dir = "false"
            save_file_compression = "false"
            block_sram_overwrite = "false"
            autosave_interval = "10"
            pause_nonactive = "true"
            savestate_auto_load = "$resume"
            savestate_auto_save = "${States.supports(console) && Settings.continuePlaying && !States.hardcore()}"
            sort_savestates_enable = "false"
            sort_savestates_by_content_enable = "false"
            savestates_in_content_dir = "false"
            """.trimIndent() + "\n" + RaAccount.retroArch() + testConfig,
        )
        val log = File(root, "last-run.txt").apply { delete() }
        val command =
            listOf(
                exe.path, "--config", config.path, "--appendconfig", overrides.path,
                "--verbose", "--log-file", log.path, "-L", core(console).path,
            ) + testArgs + game.path
        val started = System.currentTimeMillis()
        val process = start(command)
        whilePlaying(process)
        if (testSeconds > 0 && !process.waitFor(testSeconds, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw RommException("RetroArch didn't close. Its log:\n" + runCatching { log.readText().takeLast(6000) }.getOrDefault("none"))
        }
        val code = process.waitFor()
        overrides.delete()
        runCatching { RaAccount.forget(config) }
        achievements = RaAccount.session(log)
        Timber.i("RetroArch closed with $code after ${(System.currentTimeMillis() - started) / 1000}s")
        if (code != 0) {
            val why = runCatching { log.readLines().lastOrNull { "[ERROR]" in it }?.substringAfter("[ERROR]")?.trim() }.getOrNull()
            throw RommException("The game closed with a problem (${why ?: "code $code"})")
        }
    }

    private companion object {
        const val BUILDBOT = "https://buildbot.libretro.com"

        // Used once, for a new setup; anything you change in RetroArch's own menu is kept
        val DEFAULTS =
            """
            video_fullscreen = "true"
            video_windowed_fullscreen = "true"
            quit_press_twice = "false"
            input_quit_gamepad_combo = "4"
            input_menu_toggle_gamepad_combo = "2"
            pause_nonactive = "true"
            config_save_on_exit = "true"
            menu_swap_ok_cancel_buttons = "false"
            """.trimIndent() + "\n"
    }
}
