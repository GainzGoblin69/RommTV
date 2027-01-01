package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommPlaySession
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommSave
import com.swordfish.lemuroid.lib.romm.RommState
import timber.log.Timber
import java.io.File

/** One press of Play, start to finish: files, emulator, newest save, the game, and the save back to RomM. Blocking. */
class Player(private val client: RommClient, val files: GameFiles, val retroArch: RetroArch, val sync: Sync) {
    val switch = SwitchGames(client)
    val dolphin = DolphinGames()

    private val states = States(client)

    private val folders = FolderGames(retroArch)

    private fun own(console: Console): OwnProgram? =
        when {
            console.folder != null -> folders
            !console.addon -> null
            console.isSwitch -> switch
            else -> dolphin
        }

    /** Whether the last game got as far as opening its window. */
    var ran = false
        private set

    /** The achievements earned in the last game: RetroAchievements' id and the title. */
    var unlocked = emptyMap<Int, String>()
        private set

    fun play(
        rom: RommRom,
        console: Console,
        onStep: (text: String, done: Long, total: Long) -> Unit,
        /** Both sides changed: true to use RomM's save, false for this PC's, null to not play. */
        chooseSave: (Sync.Conflict) -> Boolean?,
        /** Set when you picked a particular save: it replaces this PC's, whatever the usual rules say. */
        pick: RommSave? = null,
        /** Set when you picked a save state: the game starts there. */
        state: RommState? = null,
    ): String {
        if (state != null && States.hardcore()) throw RommException("Hardcore achievements don't allow save states. Turn hardcore off under Settings, RetroAchievements, or pick an in-game save")
        ran = false
        unlocked = emptyMap()
        retroArch.achievements = null
        val own = own(console)
        own?.ensure(rom, onStep) ?: retroArch.ensure(console, onStep)
        if (console.bios) bios(rom)
        if (console.core == DsSystem.CORE) runCatching { DsSystem.fetch(client, rom.platformId, retroArch.system) }.onFailure { Timber.w(it, "Couldn't get the DS system files") }
        val game = files.prepare(rom, console) { d, t -> onStep("Getting the game", d, t) }
        own?.extras(rom, game, onStep)
        if (console.core == DsSystem.CORE && !DsSystem.complete(retroArch.system) && runCatching { DsSystem.isLocked(game) }.getOrDefault(false)) {
            throw RommException("This DS file is encrypted. Either use a decrypted copy, or add your DS's bios7.bin, bios9.bin and firmware.bin to the Nintendo DS firmware in RomM")
        }

        onStep("Checking your save", 0, 0)
        val save = sync.saveFile(rom.id, console, game)
        // Not caught: without knowing what's on this PC, a newer save could be replaced
        own?.pack(rom, game, save)
        var note: String? = null
        // Whether going on where you stopped fits the in-game save, and what that has to be newer than
        var goOn = Settings.continuePlaying && States.supports(console) && !States.hardcore() && pick == null
        var otherDevices = goOn
        var notBefore: Long? = null
        if (state != null) {
            states.use(rom, console, game, state)
            note = "Started from the save state you picked."
        } else if (pick != null) {
            // Not caught: you asked for this save, so don't quietly start with another
            sync.use(rom, console, game, pick)
            note = "Playing with the save you picked."
        } else runCatching { sync.before(rom, console, game) }
            .onSuccess { before ->
                note = before.message
                notBefore = before.downloadedAt.takeIf { before.downloaded }
                before.conflict?.let { conflict ->
                    val useRomm = chooseSave(conflict) ?: return ""
                    sync.resolve(rom, console, game, conflict, useRomm)
                    if (useRomm) notBefore = conflict.op.serverUpdatedAt?.let { Activity.time(it) } else otherDevices = false
                }
            }.onFailure {
                Timber.w(it, "Sync before playing failed")
                note = "Couldn't check RomM for a newer save (${it.message})."
            }

        own?.unpack(rom, game, save)

        if (state == null && goOn) {
            val pulled =
                if (!otherDevices) null
                else runCatching { states.pullNewer(rom, console, game, notBefore) }.onFailure { Timber.w(it, "Couldn't get your place from another device") }.getOrNull()
            if (pulled != null) note = "Continued from where you left off on another device."
            goOn = pulled != null || states.isCurrent(rom, game, save)
        }
        retroArch.resume = goOn || state != null

        // Joy-Cons turn into other controllers for some games: who's which player is decided before that
        Players.still = true
        val joyCons = own?.controllers(rom)

        onStep("Playing", 0, 0)
        ran = true
        // Switch controllers can only talk to one program: from here on, that's the game
        Gamepad.playing = true
        val start = System.currentTimeMillis()
        val earlier = sync.pendingPlays(rom.id)
        // Until the save is safely in RomM this game counts as unsynced, even if this app is closed meanwhile
        sync.setPending(rom.id, earlier)
        val problem = runCatching {
            val beside = { process: Process ->
                LastSpot.watch(process, rom.id)
                GameSound.watch(process)
                if (console.addon) GamePause.process = process
            }
            own?.run(rom, game, beside) ?: retroArch.run(console, game, sync.saveDir(rom.id), beside)
        }.exceptionOrNull()
        val end = System.currentTimeMillis()
        Gamepad.playing = false
        JohnnyMusic.stop()
        GamePause.process = null
        if (console.addon) JoyCons.menus()
        Players.still = false
        val plays = earlier + listOfNotNull(RommPlaySession(rom.id, Sync.SLOT, start, end, end - start).takeIf { end - start >= 1000 })

        onStep("Sending your save to RomM", 0, 0)
        val synced =
            runCatching {
                own?.pack(rom, game, save)
                sync.after(rom, console, game, plays)
            }.fold(
                onSuccess = { sent ->
                    val places = runCatching { states.send(rom, console, game) }.onFailure { Timber.w(it, "Couldn't send the save states") }.getOrNull()
                    sync.setPending(rom.id, if (places == null) emptyList() else null)
                    when {
                        places == null -> "Couldn't send where you stopped to RomM. It will be tried again later."
                        sent -> "Your save was synced to RomM."
                        places > 0 -> "Where you stopped was synced to RomM."
                        else -> null
                    }
                },
                onFailure = {
                    Timber.w(it, "Sync after playing failed")
                    sync.setPending(rom.id, plays)
                    val why = if (it is RommException) "RomM didn't take your save (${it.message?.trimEnd('.')})" else "Couldn't reach RomM to sync your save"
                    "$why. It's safe on this PC and will be tried again while the app is open."
                },
            )
        val session = retroArch.achievements
        unlocked = session?.unlocks.orEmpty()
        val earned =
            unlocked.values.toList().let { names ->
                if (names.isEmpty()) null else "You earned ${if (names.size == 1) "an achievement" else "${names.size} achievements"}: ${names.take(4).joinToString(", ")}${if (names.size > 4) " and more" else ""}."
            }
        return listOfNotNull(problem?.message?.let { "$it." }, earned, session?.problem?.let { "$it." }, joyCons, own?.note, synced ?: note).joinToString(" ")
    }

    /** Sends saves that didn't make it earlier. Returns how many games are still waiting. */
    fun retryPending(library: List<RommRom>): Int {
        for (romId in sync.pending()) {
            val rom = library.firstOrNull { it.id == romId } ?: continue
            val console = Consoles.find(rom.platformSlug, rom.platformFsSlug) ?: continue
            val game = files.primary(romId) ?: continue
            runCatching {
                own(console)?.pack(rom, game, sync.saveFile(romId, console, game))
                sync.after(rom, console, game, sync.pendingPlays(romId))
                sync.setPending(romId, emptyList())
                states.send(rom, console, game)
                sync.setPending(romId, null)
            }.onFailure { Timber.w(it, "Still can't sync game $romId") }
        }
        // States made in RetroArch's menu before this app sent them
        for (romId in File(Dirs.base, "states").list().orEmpty().mapNotNull { it.toIntOrNull() }) {
            val rom = library.firstOrNull { it.id == romId } ?: continue
            val console = Consoles.find(rom.platformSlug, rom.platformFsSlug) ?: continue
            val game = files.primary(romId) ?: continue
            runCatching { states.send(rom, console, game, slotsOnly = true) }.onFailure { Timber.w(it, "Couldn't send the states of game $romId") }
        }
        return sync.pending().size
    }

    private fun bios(rom: RommRom) {
        runCatching {
            client.firmware(rom.platformId).filter { it.size in 1..20_000_000 }.forEach { f ->
                val dest = File(retroArch.system, Dirs.safeName(f.fileName))
                if (dest.length() != f.size) client.download(client.firmwareUrl(f), dest)
            }
        }.onFailure { Timber.w(it, "Couldn't get the console's firmware") }
    }
}
