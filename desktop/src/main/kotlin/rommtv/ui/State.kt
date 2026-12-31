package rommtv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommSave
import com.swordfish.lemuroid.lib.romm.RommSession
import com.swordfish.lemuroid.lib.romm.RommState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import rommtv.Activity
import rommtv.Console
import rommtv.Consoles
import rommtv.Dirs
import rommtv.Front
import rommtv.GameFiles
import rommtv.Library
import rommtv.Player
import rommtv.RaAccount
import rommtv.RetroArch
import rommtv.Sync
import rommtv.Updater
import timber.log.Timber
import java.io.File

enum class Tab(val label: String) { HOME("Home"), PLATFORMS("Platforms"), INSTALLED("Installed"), SETTINGS("Settings"), SEARCH("Search") }

/** What the screens show. Kept outside them so a game going on isn't lost when you look at another page. */
class AppState(val scope: CoroutineScope, val session: RommSession = RommSession(), private val quit: () -> Unit = {}) {
    val client = RommClient(session)
    val files = GameFiles(client)
    val activity = Activity(session)
    val retroArch = RetroArch()
    private val library = Library(client)
    private val player = Player(client, files, retroArch, Sync(session, client))

    var signedIn by mutableStateOf(session.isSignedIn)
    var tab by mutableStateOf(Tab.HOME)
    var roms by mutableStateOf(emptyList<RommRom>())
    var lists by mutableStateOf(Activity.Lists(emptyList(), emptyList(), emptyList()))
    var installed by mutableStateOf(emptySet<Int>())

    /** Downloaded games that were removed from RomM since. They can only be deleted. */
    var leftovers by mutableStateOf(emptyList<GameFiles.Leftover>())
    var note by mutableStateOf("")
    var open by mutableStateOf<RommRom?>(null)

    /** The RetroAchievements page that's open, over everything else. */
    var ra by mutableStateOf<RaPlace?>(null)

    /** Achievements earned in games played since the app opened, by RomM game: shown before RomM knows about them. */
    var unlocked by mutableStateOf(emptyMap<Int, Set<Int>>())

    /** Goes up when RomM has caught up with your achievements. */
    var raFresh by mutableStateOf(0)

    fun openRa(user: String? = null, game: Int? = null) {
        ra = RaPlace(user, game, ra)
    }

    /** The game whose page was just closed: selected again on the page behind it. */
    var returning: Int? = null
    var console by mutableStateOf<Console?>(null)
    var search by mutableStateOf("")

    /** The game selected on a menu page: its picture is behind the menus. */
    var backdrop by mutableStateOf<RommRom?>(null)

    /** The game being played or prepared, and what it's doing. */
    var busyWith by mutableStateOf<Int?>(null)
    var step by mutableStateOf("")
    var progress by mutableStateOf<Float?>(null)
    var results by mutableStateOf(emptyMap<Int, String>())
    var conflict by mutableStateOf<CompletableDeferred<Boolean?>?>(null)

    /** A newer build's number, and what the update is doing. */
    var update by mutableStateOf<Int?>(null)
    var updating by mutableStateOf("")

    fun rom(id: Int): RommRom? = byId[id]
    private var byId = emptyMap<Int, RommRom>()

    fun show(games: List<RommRom>) {
        byId = games.associateBy { it.id }
        roms = games
    }

    fun load() {
        scope.launch {
            withContext(Dispatchers.IO) { library.saved() to activity.saved() }.let { (games, home) ->
                show(games)
                lists = home
            }
            findInstalled()
            refresh()
            while (true) {
                if (busyWith == null) withContext(Dispatchers.IO) { runCatching { player.retryPending(roms) } }
                delay(5 * 60_000)
            }
        }
    }

    fun watchForUpdates() {
        scope.launch {
            while (update == null) {
                checkForUpdate()
                delay(3 * 3600_000L)
            }
        }
    }

    suspend fun checkForUpdate(): Result<Int?> =
        withContext(Dispatchers.IO) { runCatching { Updater.check() } }
            .onSuccess { update = it }.onFailure { Timber.w(it, "Couldn't check for an update") }

    fun installUpdate() {
        if (updating.isNotEmpty()) return
        if (busyWith != null) {
            note = "Finish your game first, then update."
            return
        }
        updating = "Getting the update…"
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val msi = Updater.download { d, t -> if (t > 0) updating = "Getting the update: ${d * 100 / t}%" }
                    Updater.install(msi)
                }
            }.onSuccess { quit() }.onFailure {
                Timber.e(it, "Update failed")
                updating = ""
                note = "Couldn't update: ${it.message}"
            }
        }
    }

    suspend fun findInstalled() {
        val ids = Dirs.games.list().orEmpty().mapNotNull { it.toIntOrNull() }
        installed = withContext(Dispatchers.IO) { ids.filter { files.isInstalled(it) }.toSet() }
        val library = roms
        // Before the library is here, every game would look like it's gone from it
        if (library.isEmpty()) return
        leftovers =
            withContext(Dispatchers.IO) {
                library.filter { it.id in installed }.forEach { files.rememberTitle(it) }
                files.leftovers(library.map { it.id }.toSet())
            }
    }

    suspend fun refresh() {
        note = if (roms.isEmpty()) "Getting your games…" else "Checking for new games…"
        refreshLists()
        withContext(Dispatchers.IO) {
            runCatching { library.refresh { done, total -> if (roms.isEmpty()) note = "Getting your games: $done of $total" } }
        }.onSuccess {
            show(it)
            note = ""
            findInstalled()
        }.onFailure {
            Timber.w(it, "Couldn't refresh the library")
            note = "Couldn't reach RomM: ${it.message}"
        }
    }

    suspend fun refreshLists() {
        withContext(Dispatchers.IO) { runCatching { activity.load() } }
            .onSuccess { lists = it }.onFailure { Timber.w(it, "Couldn't get your recent games") }
    }

    fun setFavorite(rom: RommRom, on: Boolean) {
        val before = lists
        lists = Activity.Lists(before.recent, before.added, if (on) listOf(rom.id) + before.favorites else before.favorites - rom.id)
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { activity.setFavorite(rom.id, on) } }.onSuccess {
                withContext(Dispatchers.IO) { activity.save(lists) }
            }.onFailure {
                Timber.w(it, "Couldn't change a favorite")
                lists = before
                results = results + (rom.id to "Couldn't change your favorites in RomM: ${it.message}")
            }
        }
    }

    /** Goes up each time the window comes back after a game, so the page selects its button again. */
    var backInFront by mutableStateOf(0)
        private set

    fun play(rom: RommRom, pick: RommSave? = null, state: RommState? = null) {
        val console = Consoles.find(rom.platformSlug, rom.platformFsSlug) ?: return
        if (busyWith != null) return
        busyWith = rom.id
        step = "Getting ready"
        progress = null
        results = results - rom.id
        scope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                        player.play(
                            rom,
                            console,
                            onStep = { text, done, total ->
                                step = text
                                progress = if (total > 0) done.toFloat() / total else null
                            },
                            chooseSave = {
                                val answer = CompletableDeferred<Boolean?>()
                                conflict = answer
                                runBlocking { answer.await() }.also { conflict = null }
                            },
                            pick = pick,
                            state = state,
                        )
                    }.getOrElse {
                        Timber.e(it, "Couldn't play ${rom.title}")
                        it.message ?: "Something went wrong (${it.javaClass.simpleName})."
                    }
                }
            results = results + (rom.id to result)
            if (player.unlocked.isNotEmpty()) unlocked = unlocked + (rom.id to unlocked[rom.id].orEmpty() + player.unlocked.keys)
            busyWith = null
            if (player.ran && RaAccount.current?.enabled == true) {
                launch {
                    withContext(Dispatchers.IO) { runCatching { client.refreshRetroAchievements() } }.onFailure { Timber.w(it, "RomM couldn't get your achievements") }
                    raFresh++
                }
            }
            if (player.ran) {
                launch {
                    withContext(Dispatchers.IO) { Front.take() }
                    backInFront++
                }
            }
            findInstalled()
            refreshLists()
        }
    }

    fun remove(rom: RommRom) {
        scope.launch {
            withContext(Dispatchers.IO) { files.remove(rom.id) }
            findInstalled()
        }
    }

    fun remove(leftover: GameFiles.Leftover) {
        scope.launch {
            withContext(Dispatchers.IO) { files.remove(leftover.romId) }
            findInstalled()
        }
    }

    /** The platform you just came back from, to select it again. */
    var leaving: Console? = null

    /** Opens a platform with its first game selected. */
    fun enter(platform: Console) {
        returning = roms.firstOrNull { consoleOf(it) === platform }?.id
        console = platform
    }

    fun close() {
        returning = open?.id
        open = null
    }

    /** Back: closes what's on top. */
    fun back() {
        val choosing = conflict
        when {
            choosing != null -> choosing.complete(null)
            ra != null -> ra = ra?.from
            open != null -> close()
            console != null -> {
                leaving = console
                console = null
            }
            tab != Tab.HOME -> tab = Tab.HOME
        }
    }

    fun go(to: Tab) {
        returning = null
        ra = null
        open = null
        console = null
        tab = to
    }

    fun signOut() {
        session.signOut()
        library.forget()
        File(Dirs.base, "home.json").delete()
        show(emptyList())
        lists = Activity.Lists(emptyList(), emptyList(), emptyList())
        go(Tab.HOME)
        signedIn = false
    }
}
