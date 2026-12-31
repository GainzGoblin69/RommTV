package com.swordfish.lemuroid.app.tv.romm

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import com.swordfish.lemuroid.app.shared.game.BaseGameActivity
import com.swordfish.lemuroid.app.shared.game.GameLauncher
import com.swordfish.lemuroid.app.shared.main.GameLaunchTaskHandler
import com.swordfish.lemuroid.app.tv.channel.ChannelUpdateWork
import com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommAchievement
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommGameFiles
import com.swordfish.lemuroid.lib.romm.RommRomDetail
import com.swordfish.lemuroid.lib.romm.RommSave
import com.swordfish.lemuroid.lib.romm.RommState
import com.swordfish.lemuroid.lib.core.CoresSelection
import com.swordfish.lemuroid.lib.core.CoreUpdater
import com.swordfish.lemuroid.lib.bios.BiosManager
import com.swordfish.lemuroid.lib.romm.RommBiosFetcher
import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommExtras
import com.swordfish.lemuroid.lib.storage.DirectoriesManager
import com.swordfish.lemuroid.lib.library.CoreID
import com.swordfish.lemuroid.lib.library.GameSystem
import com.swordfish.lemuroid.lib.saves.StatesManager
import com.swordfish.lemuroid.lib.romm.RommSession
import dagger.android.AndroidInjection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject

/**
 * The page that opens when a game is chosen: what RomM knows about it (summary, time to beat,
 * RetroAchievements, screenshots), Play, and a picker for which RomM save to start from.
 */
@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
class GameDetailActivity : ComponentActivity() {
    @Inject
    lateinit var retrogradeDb: RetrogradeDatabase

    @Inject
    lateinit var gameLauncher: GameLauncher

    @Inject
    lateinit var gameLaunchTaskHandler: GameLaunchTaskHandler

    @Inject
    lateinit var statesManager: StatesManager

    @Inject
    lateinit var coresSelection: CoresSelection

    @Inject
    lateinit var coreUpdater: CoreUpdater

    @Inject
    lateinit var biosManager: BiosManager

    @Inject
    lateinit var inputDeviceManager: com.swordfish.lemuroid.app.shared.input.InputDeviceManager

    private val sync by lazy { RommSync(this, statesManager) }

    /** The "Getting ready" screen's checklist, shown while a game downloads for the first time. */
    private enum class StepState { WAITING, WORKING, DONE, FAILED }

    private data class Prep(
        val core: StepState = StepState.WAITING,
        val bios: StepState = StepState.WAITING,
        val game: StepState = StepState.WAITING,
        val save: StepState = StepState.WAITING,
        val doneBytes: Long = 0,
        val totalBytes: Long = 0,
    )

    private var prep by mutableStateOf<Prep?>(null)

    @Volatile
    private var cancelPrep = false

    /** When the game was started, for reporting play time to RomM. */
    private var launchedAt = 0L

    private lateinit var client: RommClient

    private var game by mutableStateOf<Game?>(null)
    private var detail by mutableStateOf<RommRomDetail?>(null)
    private var earned by mutableStateOf<Map<String, String>>(emptyMap())

    /** Achievement ids RetroAchievements itself says you've unlocked (when signed in on this device). */
    private var raUnlocked by mutableStateOf<Set<Int>>(emptySet())
    private var failedShots by mutableStateOf<Set<String>>(emptySet())
    private var earnedFirst by mutableStateOf(false)
    private var shownAchievement by mutableStateOf<RommAchievement?>(null)
    private var onUsb by mutableStateOf(false)
    private var openRooms by mutableStateOf(0)
    private var status by mutableStateOf("Loading from RomM…")
    private var showSaves by mutableStateOf(false)
    private var showCheats by mutableStateOf(false)
    private var confirmRemove by mutableStateOf(false)
    private var cheatsOn by mutableStateOf(0)
    private var busy by mutableStateOf(false)
    private var onTv by mutableStateOf(false)
    private var favorite by mutableStateOf(false)

    /** The open contract you're in for this game, if any. */
    private var contract by mutableStateOf<Contracts.Contract?>(null)
    private var showContract by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        AndroidInjection.inject(this)
        super.onCreate(savedInstanceState)
        com.swordfish.lemuroid.app.tv.romm.PhoneUi.apply(this)
        client = RommClient(RommSession(this))
        setContent { Screen() }
        load(intent.getIntExtra(EXTRA_GAME_ID, -1))
    }

    override fun onResume() {
        super.onResume()
        Idle.touch()
        refreshOnTv()
    }

    /** What happened with RetroAchievements the last time this game was played here. */
    private var achievementSession by mutableStateOf<AchievementSession.Session?>(null)

    private fun refreshOnTv() {
        achievementSession = AchievementSession.read(this)?.takeIf { it.gameUri == game?.fileUri }
        val romId = game?.let { RommSync.romId(it) } ?: return
        val files = RommGameFiles(this)
        onTv = files.isDownloaded(romId)
        onUsb = onTv && files.isOnUsb(romId)
    }

    private fun load(gameId: Int) {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { retrogradeDb.gameDao().selectById(gameId) }
            if (loaded == null) {
                finish()
                return@launch
            }
            game = loaded
            cheatsOn = GameCheats.enabled(this@GameDetailActivity, loaded).size
            favorite = loaded.isFavorite
            refreshOnTv()
            refreshContract(loaded)
            // Achievements earned while playing: have RomM fetch them from RetroAchievements first
            if (RetroAchievementsAccount.load(applicationContext)?.enabled == true && !detail?.achievements.isNullOrEmpty()) {
                withContext(Dispatchers.IO) { runCatching { client.refreshRetroAchievements() } }
            }
            refreshDetail()
        }
    }

    private fun refreshContract(loaded: Game) {
        val me = RetroAchievementsAccount.load(applicationContext)?.username ?: return
        val romId = RommSync.romId(loaded) ?: return
        contract = Contracts.forGame(this, romId, me)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { Contracts.fetch(this@GameDetailActivity) } }
            contract = Contracts.forGame(this@GameDetailActivity, romId, me)
        }
    }

    /** What to say about this device's own save when RomM has none: PSP only. */
    private var localSaveNote by mutableStateOf<String?>(null)

    /** A PSP save that never reached RomM is sent when you open the game's page, so your other devices have it. */
    private suspend fun sendPspSave(info: RommRomDetail) {
        val current = game ?: return
        if (busy || !FolderSaves.isPsp(current)) return
        val word = com.swordfish.lemuroid.lib.romm.Device.word
        val result = withContext(Dispatchers.IO) { runCatching { sync.sendWaiting(current, info) } }
        localSaveNote = null
        result.onSuccess {
            when (it) {
                RommSync.Waiting.SENT -> {
                    status = "Sent this $word's save to RomM. Your other devices can use it now."
                    withContext(Dispatchers.IO) { runCatching { client.romDetail(info.id) } }.onSuccess { fresh -> detail = fresh }
                }
                RommSync.Waiting.BOTH_CHANGED -> status = "This $word's save and RomM's are different. Press Play to choose which one to keep."
                RommSync.Waiting.NO_SAVE -> {
                    localSaveNote = "No in-game save on this $word"
                    if (info.saves.isEmpty() && info.states.isNotEmpty()) {
                        status = "There's only a save state for this game. The Windows app can't use those: load it here, save inside the game, and quit."
                    }
                }
                else -> Unit
            }
        }.onFailure {
            Timber.e(it, "Couldn't send the PSP save")
            status = "Couldn't send this $word's save to RomM: ${it.message}"
        }
    }

    private suspend fun refreshDetail() {
        val romId = game?.let { RommSync.romId(it) } ?: return
        val result = withContext(Dispatchers.IO) { runCatching { client.romDetail(romId) } }
        result.onSuccess {
            detail = it
            if (status.startsWith("Loading")) status = ""
            sendPspSave(it)
        }.onFailure {
            Timber.e(it, "Couldn't load game details")
            status = "Couldn't load details from RomM: ${it.message}"
        }
        openRooms = withContext(Dispatchers.IO) { runCatching { client.netplayRooms(romId) }.getOrDefault(0) }
        val raId = detail?.raId ?: return
        if (detail?.achievements.isNullOrEmpty()) return
        earned = withContext(Dispatchers.IO) { runCatching { client.earnedAchievements(raId) }.getOrDefault(emptyMap()) }
        val account = RetroAchievementsAccount.load(applicationContext)
        if (account != null) {
            raUnlocked = withContext(Dispatchers.IO) { RetroAchievementsAccount.unlockedIds(account, raId) } ?: raUnlocked
        }
    }

    /**
     * Gets everything the game needs before it starts: the emulator core, any BIOS files from RomM, and the game
     * itself. A first download shows the "Getting ready" screen with progress. Returns false if it couldn't finish.
     */
    private suspend fun prepare(current: Game): Boolean {
        // Big games take a while: keep the screen on, and keep going if you switch to another app
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try {
            if (!getReady(current)) return false
            // Android doesn't let an app in the background open a game, so say it's ready and wait until you're back
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                DownloadService.stop(applicationContext)
                DownloadService.ready(applicationContext, current.title)
            }
            untilOnScreen()
            DownloadService.clearReady(applicationContext)
            if (SwitchAddon.isSwitch(current)) wakeAddon()
            return true
        } catch (e: RommException) {
            prep = null
            status = e.message.orEmpty()
            return false
        } finally {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            DownloadService.stop(applicationContext)
        }
    }

    /** So a download's progress, and "ready to play", can show while you're in another app. */
    private fun askForNotifications() {
        if (android.os.Build.VERSION.SDK_INT < 33 || com.swordfish.lemuroid.lib.romm.Device.isTv(this)) return
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        @Suppress("DEPRECATION")
        requestPermissions(arrayOf(permission), REQUEST_NOTIFICATIONS)
    }

    private var driverProblem: String? = null

    /** Something to mention after the game about its update or DLC. */
    private var extrasNote: String? = null

    /** Whether to play with the game's update. */
    private fun chooseVersion() {
        val current = game ?: return
        if (busy) return
        val extras = RommExtras.wanted(detail?.files.orEmpty())
        val dlc = extras.filter { it.first == RommExtras.DLC }.map { it.second.fileName.substringBeforeLast('.') }
        val newest = SwitchAddon.version(applicationContext, current)
        val choices =
            if (extras.any { it.first == RommExtras.UPDATE }) {
                arrayOf(if (newest.isBlank()) "Newest version" else "Version $newest", "Original version, without the update")
            } else {
                arrayOf("Original version (no update in RomM)")
            }
        android.app.AlertDialog.Builder(this)
            .setTitle(if (dlc.isEmpty()) "Update" else "Update, and ${dlc.size} DLC (always on)")
            .setSingleChoiceItems(choices, if (choices.size > 1 && !SwitchAddon.usesUpdate(applicationContext, current)) 1 else 0) { dialog, which ->
                dialog.dismiss()
                if (choices.size > 1) {
                    SwitchAddon.setUsesUpdate(applicationContext, current, which == 0)
                    status = if (which == 0) "Playing with the update." else "Playing without the update. A save made with it may not open."
                }
            }
            .setNegativeButton("Close", null)
            .setNeutralButton("Send log") { _, _ -> sendLog() }
            .show()
    }

    /** The emulator's log of the last game, to whichever app is picked. */
    private fun sendLog() {
        val current = game ?: return
        lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) { SwitchAddon.shareLog(applicationContext, current) } }
                .onSuccess { runCatching { startActivity(it) }.onFailure { status = "There's no app here to send it with." } }
                .onFailure {
                    Timber.w(it, "Couldn't get the log")
                    status = "Couldn't get the log: ${it.message}"
                }
        }
    }

    /** Low, Medium, High or Max for this game, with the graphics driver behind a button. */
    private fun chooseGraphics() {
        val current = game ?: return
        if (busy) return
        if (!SwitchAddon.isInstalled(this)) {
            status = "Choose Play first: that installs the Switch add-on."
            return
        }
        busy = true
        status = "Checking graphics options…"
        lifecycleScope.launch {
            val found =
                runCatching {
                    wakeAddon()
                    withContext(Dispatchers.IO) { SwitchAddon.presets(applicationContext) }
                }
            busy = false
            status = ""
            val presets =
                found.getOrElse {
                    status = "Couldn't get the graphics options. The Switch add-on may need updating: choose Play to check."
                    return@launch
                }
            if (isFinishing) return@launch
            android.app.AlertDialog.Builder(this@GameDetailActivity)
                .setTitle("Graphics for ${current.title}")
                .setSingleChoiceItems(
                    presets.map { it.second }.toTypedArray(),
                    presets.indexOfFirst { it.first == SwitchAddon.preset(applicationContext, current) },
                ) { dialog, which ->
                    dialog.dismiss()
                    SwitchAddon.setPreset(applicationContext, current, presets[which].first)
                    status = "${presets[which].second.substringBefore(':')} graphics, from the next time you play."
                }
                .setNeutralButton("Driver") { _, _ -> chooseDriver() }
                .setPositiveButton("Extra frames") { _, _ -> chooseFrames() }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    /** Frame generation for this game: extra frames made between the real ones, using the owner's Lossless.dll. */
    private fun chooseFrames() {
        val current = game ?: return
        if (busy) return
        busy = true
        status = "Checking frame generation…"
        lifecycleScope.launch {
            val found =
                runCatching {
                    wakeAddon()
                    withContext(Dispatchers.IO) { SwitchAddon.frames(applicationContext) }
                }
            busy = false
            status = ""
            val frames =
                found.getOrElse {
                    status = "Couldn't check frame generation: ${it.message}"
                    return@launch
                }
            if (!frames.supported) {
                status = "This device's graphics chip can't do frame generation."
                return@launch
            }
            if (isFinishing) return@launch
            android.app.AlertDialog.Builder(this@GameDetailActivity)
                .setTitle("Extra frames for ${current.title}")
                .setSingleChoiceItems(
                    frames.options.map { it.second }.toTypedArray(),
                    frames.options.indexOfFirst { it.first == SwitchAddon.frameChoice(applicationContext, current) },
                ) { dialog, which ->
                    dialog.dismiss()
                    val (id, title) = frames.options[which]
                    onAddon(if (id == "off" || frames.installed) "Saving…" else "Setting up Lossless.dll… this can take a minute.") {
                        SwitchAddon.setFrames(applicationContext, current, id)
                        if (id == "off") "Extra frames are off." else "Extra frames: $title, from the next time you play."
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    /** Which graphics driver Switch games use, and clearing the shaders they've built. */
    private fun chooseDriver() {
        if (busy) return
        if (!SwitchAddon.isInstalled(this)) {
            status = "Choose Play first: that installs the Switch add-on and the recommended graphics driver."
            return
        }
        busy = true
        status = "Checking graphics drivers…"
        lifecycleScope.launch {
            val found =
                runCatching {
                    wakeAddon()
                    withContext(Dispatchers.IO) { SwitchAddon.drivers(applicationContext) }
                }
            busy = false
            val drivers =
                found.getOrElse {
                    status = "Couldn't get the graphics drivers: ${it.message}"
                    return@launch
                }
            status = listOfNotNull(
                driverProblem?.let { "The recommended driver couldn't be installed: $it." },
                drivers.lastCrash?.let { "Last crash: $it." },
            ).joinToString(" ")
            if (isFinishing) return@launch
            android.app.AlertDialog.Builder(this@GameDetailActivity)
                .setTitle("Graphics driver (${drivers.gpu.ifBlank { "unknown chip" }})")
                .setSingleChoiceItems(
                    drivers.options.map { it.second }.toTypedArray(),
                    drivers.options.indexOfFirst { it.first == drivers.choice },
                ) { dialog, which ->
                    dialog.dismiss()
                    onAddon("Getting that driver…") { "Using ${SwitchAddon.useDriver(applicationContext, drivers.options[which].first)} for Switch games." }
                }
                .setNeutralButton("Clear shaders") { _, _ ->
                    onAddon("Clearing…") {
                        SwitchAddon.clearShaders(applicationContext)
                        "Shaders cleared. The game builds them again as you play."
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    /** Runs [task] with the add-on and shows what it says. */
    private fun onAddon(
        working: String,
        task: () -> String,
    ) {
        if (busy) return
        busy = true
        status = working
        lifecycleScope.launch {
            val result =
                runCatching {
                    wakeAddon()
                    withContext(Dispatchers.IO) { task() }
                }
            busy = false
            driverProblem = null
            status = result.getOrElse { "That didn't work: ${it.message}" }
        }
    }

    private suspend fun untilOnScreen() {
        while (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) kotlinx.coroutines.delay(300)
    }

    private var addonAnswer: kotlinx.coroutines.CompletableDeferred<Intent?>? = null

    /**
     * Gets the Switch add-on running by opening its invisible screen for a moment. Phones often refuse to start
     * another app in the background, and it can't answer questions until it has started. Returns what it says
     * about the last time it closed.
     */
    private suspend fun wakeAddon(): Intent? {
        untilOnScreen()
        val intent =
            SwitchAddon.readyIntent(this)
                ?: throw RommException(
                    "The Switch add-on needs updating. Put the newest RommTV-Switch.apk in the Switch platform's firmware " +
                        "in RomM, scan, and choose Play again.",
                )
        val answer = kotlinx.coroutines.CompletableDeferred<Intent?>()
        addonAnswer = answer
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_WAKE_ADDON)
        try {
            return kotlinx.coroutines.withTimeoutOrNull(45_000) { answer.await() }
                ?: throw RommException("The Switch add-on closed while starting on this ${com.swordfish.lemuroid.lib.romm.Device.word}. Try again.")
        } finally {
            addonAnswer = null
        }
    }

    private suspend fun getReady(current: Game): Boolean {
        val romId = RommSync.romId(current) ?: return true
        val files = RommGameFiles(applicationContext)
        val switch = SwitchAddon.isSwitch(current)
        val show = withContext(Dispatchers.IO) { !files.isDownloaded(romId) } || (switch && !SwitchAddon.isInstalled(this))
        cancelPrep = false
        var p = Prep()

        fun set(next: Prep) {
            p = next
            if (show) prep = next
        }
        try {
            val config = coresSelection.getCoreConfigForSystem(GameSystem.findById(current.systemId))
            set(p.copy(core = StepState.WORKING))
            withContext(Dispatchers.IO) { coreUpdater.downloadCores(applicationContext, listOf(config.coreID)) }
            if (switch) {
                // The add-on app, then your keys and firmware, all from your own server
                val problem =
                    withContext(Dispatchers.IO) { SwitchAddon.ensureInstalled(this@GameDetailActivity, current) }
                        ?: run {
                            set(p.copy(core = StepState.DONE, bios = StepState.WORKING))
                            wakeAddon()
                            withContext(Dispatchers.IO) {
                                SwitchAddon.ensureKeys(applicationContext, current).also {
                                    // Without it the game still runs, on the device's own driver
                                    if (it == null) {
                                        runCatching { SwitchAddon.applyPreset(applicationContext, current) }
                                            .onFailure { e -> Timber.w(e, "Couldn't set the graphics preset") }
                                        runCatching { SwitchAddon.applyFrames(applicationContext, current) }
                                            .onFailure { e -> Timber.w(e, "Couldn't set frame generation") }
                                        driverProblem =
                                            runCatching { SwitchAddon.prepareDriver(applicationContext) }
                                                .onFailure { e -> Timber.w(e, "Couldn't set the graphics driver") }
                                                .exceptionOrNull()?.message
                                    }
                                }
                            }
                        }
                if (problem != null) {
                    prep = null
                    status = problem
                    return false
                }
            }

            set(p.copy(core = StepState.DONE, bios = StepState.WORKING))
            val missing =
                withContext(Dispatchers.IO) {
                    RommBiosFetcher(applicationContext, DirectoriesManager(applicationContext))
                        .fetchMissing(current, biosManager.getMissingBiosFiles(config, current))
                }
            if (missing.isNotEmpty()) {
                prep = null
                status = "This system needs BIOS files that aren't in your RomM firmware: ${missing.joinToString(", ")}. " +
                    "Upload them to this platform's firmware in RomM, then try again."
                return false
            }

            set(p.copy(bios = StepState.DONE, game = StepState.WORKING))
            if (show) {
                askForNotifications()
                DownloadService.start(applicationContext, current.title, current.id)
            }
            withContext(Dispatchers.IO) {
                files.onProgress = { done, total ->
                    if (cancelPrep) throw RommException("Cancelled")
                    DownloadService.progress(applicationContext, done, total)
                    runOnUiThread { if (prep != null) prep = prep?.copy(doneBytes = done, totalBytes = total) }
                }
                files.prepare(romId, current.systemId)
            }
            if (switch) {
                extrasNote = null
                withContext(Dispatchers.IO) {
                    // The game is playable without them
                    runCatching {
                        files.syncExtras(romId) { done, total ->
                            if (cancelPrep) throw RommException("Cancelled")
                            runOnUiThread {
                                if (prep != null) prep = prep?.copy(doneBytes = done, totalBytes = total)
                                if (total > 0) status = "Getting its update and DLC… ${done * 100 / total}%"
                            }
                        }
                    }.onFailure {
                        if (cancelPrep) throw it
                        Timber.w(it, "Couldn't get updates and DLC")
                        if (it is RommException) extrasNote = "Couldn't get this game's update or DLC: ${it.message}."
                    }
                    runCatching { SwitchAddon.checkExtras(applicationContext, current) }
                        .onFailure { Timber.w(it, "Couldn't check updates and DLC") }
                        .getOrNull()?.let { extrasNote = it }
                }
                status = ""
            }
            set(p.copy(game = StepState.DONE))
            refreshOnTv()
            return true
        } catch (e: Throwable) {
            Timber.e(e, "Couldn't get the game ready")
            prep = null
            // Cancelled: clear the half-finished copy. Anything else keeps it, so Play carries on from there
            if (cancelPrep) withContext(Dispatchers.IO) { if (!files.isDownloaded(romId)) files.remove(romId) }
            status = if (cancelPrep) "Download cancelled." else "Couldn't get this game ready: ${e.message}"
            return false
        }
    }

    private fun startGame(
        current: Game,
        loadSave: Boolean,
    ) {
        prep = null
        launchedAt = System.currentTimeMillis()
        // On a phone or tablet the game opens with on-screen touch controls; on a TV with the controller-only screen
        gameLauncher.launchGameAsync(this, current, loadSave, com.swordfish.lemuroid.lib.romm.Device.isTv(this))
    }

    /**
     * Play: first ask RomM whether the TV's save is current. A newer RomM save (from the website or another
     * device) is downloaded and the game starts from it; a newer TV save is uploaded; if both changed,
     * the player chooses. Without a connection the game just starts from the TV's save.
     */
    private fun play(loadSave: Boolean) {
        val current = game ?: return
        val info = detail
        if (busy) return
        showSaves = false
        busy = true
        status = ""
        lifecycleScope.launch {
            if (!prepare(current)) {
                busy = false
                return@launch
            }
            if (info == null) {
                busy = false
                startGame(current, loadSave)
                return@launch
            }
            if (prep != null) prep = prep?.copy(save = StepState.WORKING) else status = "Syncing your save with RomM…"
            val before = withContext(Dispatchers.IO) { runCatching { sync.beforePlay(current, info) } }
            val result =
                before.getOrElse {
                    Timber.e(it, "Sync before play failed")
                    busy = false
                    status = syncProblem(it)
                    startGame(current, loadSave)
                    return@launch
                }
            var downloaded = result.downloaded
            var completed = result.completed
            var failed = result.failed
            if (result.conflict != null) {
                val useRomm = askConflict(result)
                val resolved = withContext(Dispatchers.IO) { runCatching { sync.resolveConflict(current, result, useRomm) } }
                resolved.onSuccess {
                    downloaded = it
                    completed++
                }.onFailure {
                    failed++
                    status = "Couldn't finish syncing: ${it.message}. Playing the ${com.swordfish.lemuroid.lib.romm.Device.word}'s save."
                }
            }
            withContext(Dispatchers.IO) { sync.finishBeforePlay(result, completed, failed) }
            busy = false
            status = result.message ?: if (downloaded) "Loaded your RomM save." else ""
            // Played more recently on another device? Continue from where it stopped there
            var fromOtherDevice = false
            if (loadSave) {
                val pulled =
                    withContext(Dispatchers.IO) {
                        runCatching { sync.pullNewerAutoState(current, info, coreFor(current), if (downloaded) result.downloadedAt else null) }
                            .onFailure { Timber.e(it, "Couldn't get the resume point from another device") }
                            .getOrNull()
                    }
                if (pulled != null) {
                    fromOtherDevice = true
                    status = "Continuing from where you left off on another device (${GameDates.dateTime(pulled.updatedAt)})."
                }
            }
            // A save that just came from RomM is newer than the TV's last position, so start the game from it
            // (unless the other device's resume point is newer still)
            startGame(current, loadSave && (!downloaded || fromOtherDevice))
        }
    }

    /** RomM and the TV both changed the save since they last agreed: the player picks one. */
    private suspend fun askConflict(before: RommSync.BeforePlay): Boolean =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val tvTime = before.local?.updatedAtMillis?.let { java.text.SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(it) } ?: "unknown"
            val rommTime = GameDates.dateTime(before.conflict?.serverUpdatedAt)
            var answered = false
            android.app.AlertDialog.Builder(this)
                .setTitle("Which save do you want?")
                .setMessage(
                    "This game's save changed on the ${com.swordfish.lemuroid.lib.romm.Device.word} and in RomM since they last matched.\n\n" +
                        "${com.swordfish.lemuroid.lib.romm.Device.word.replaceFirstChar { it.uppercase() }} save: $tvTime\nRomM save: $rommTime\n\n" +
                        "The one you don't pick is kept in RomM's save history.",
                )
                .setPositiveButton("Use RomM save") { _, _ ->
                    answered = true
                    cont.resumeWith(Result.success(true))
                }
                .setNegativeButton("Keep ${com.swordfish.lemuroid.lib.romm.Device.word} save") { _, _ ->
                    answered = true
                    cont.resumeWith(Result.success(false))
                }
                .setOnDismissListener { if (!answered) cont.resumeWith(Result.success(false)) }
                .show()
        }

    private fun syncProblem(e: Throwable): String =
        if ((e as? com.swordfish.lemuroid.lib.romm.RommException)?.code == 400) {
            "Sync is turned off for this ${com.swordfish.lemuroid.lib.romm.Device.word} in RomM (Devices). Playing the ${com.swordfish.lemuroid.lib.romm.Device.word}'s save."
        } else {
            "Couldn't sync with RomM (${e.message}). Playing the ${com.swordfish.lemuroid.lib.romm.Device.word}'s save."
        }

    private fun playWithSave(save: RommSave) {
        val current = game ?: return
        if (busy) return
        busy = true
        showSaves = false
        status = "Getting the save from RomM…"
        lifecycleScope.launch {
            if (!prepare(current)) {
                busy = false
                return@launch
            }
            val result = withContext(Dispatchers.IO) { runCatching { sync.useServerSave(current, save) } }
            busy = false
            result.onSuccess {
                status = ""
                // Start from the save itself, not from where the TV last left off
                startGame(current, false)
            }.onFailure {
                Timber.e(it, "Couldn't fetch save")
                status = "Couldn't get that save from RomM: ${it.message}"
            }
        }
    }

    /** A RomM save state: it becomes the TV's resume point, and the game starts there. */
    private fun playWithState(state: RommState) {
        val current = game ?: return
        if (busy) return
        busy = true
        showSaves = false
        status = "Getting the save state from RomM…"
        lifecycleScope.launch {
            if (!prepare(current)) {
                busy = false
                return@launch
            }
            val result =
                withContext(Dispatchers.IO) {
                    runCatching { sync.useServerState(current, coreFor(current), state) }
                }
            busy = false
            result.onSuccess {
                status = ""
                startGame(current, true)
            }.onFailure {
                Timber.e(it, "Couldn't fetch state")
                status = "Couldn't get that save state from RomM: ${it.message}"
            }
        }
    }

    private suspend fun coreFor(game: Game): CoreID =
        coresSelection.getCoreConfigForSystem(GameSystem.findById(game.systemId)).coreID

    private fun toggleFavorite() {
        val current = game ?: return
        favorite = !favorite
        val updated = current.copy(isFavorite = favorite)
        game = updated
        lifecycleScope.launch(Dispatchers.IO) { retrogradeDb.gameDao().update(updated) }
    }

    private fun removeFromTv() {
        val romId = game?.let { RommSync.romId(it) } ?: return
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { RommGameFiles(applicationContext).remove(romId) }
            onTv = false
            status = "Removed from this ${com.swordfish.lemuroid.lib.romm.Device.word}. It downloads again the next time you play. Your saves are kept."
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_WAKE_ADDON) {
            // No answer at all means it closed before it could give one
            addonAnswer?.complete(data.takeIf { resultCode == Activity.RESULT_OK })
            return
        }
        if (requestCode != BaseGameActivity.REQUEST_PLAY_GAME) return
        lifecycleScope.launch {
            val current = game ?: return@launch
            // The Switch add-on only says it's done; if it never got going, it says why
            val switch = SwitchAddon.isSwitch(current)
            val reason = data?.getStringExtra("reason")
            if (switch && reason != null) {
                status = reason
                return@launch
            }
            var crash: String? = null
            if (switch) {
                // Running again for the save; it also knows whether the game crashed
                val last = runCatching { wakeAddon() }.onFailure { Timber.w(it, "Add-on didn't start for the save") }.getOrNull()
                if (last != null && last.getLongExtra("lastExitAt", 0L) >= launchedAt) crash = last.getStringExtra("lastExit")
            }
            @Suppress("NAME_SHADOWING")
            val resultCode = if (switch) Activity.RESULT_OK else resultCode
            @Suppress("NAME_SHADOWING")
            val data = if (switch) Intent().putExtra(BaseGameActivity.PLAY_GAME_RESULT_GAME, current) else data
            runCatching { gameLaunchTaskHandler.handleGameFinish(false, this@GameDetailActivity, resultCode, data) }
            ChannelUpdateWork.enqueue(applicationContext)
            val info = detail
            if (resultCode == Activity.RESULT_OK && info != null) {
                // Sync the save and states, and report how long you played
                val end = System.currentTimeMillis()
                val duration =
                    data?.getLongExtra(BaseGameActivity.PLAY_GAME_RESULT_SESSION_DURATION, 0L)?.takeIf { it > 0 }
                        ?: (end - launchedAt)
                val start = if (launchedAt > 0) launchedAt else end - duration
                status = "Syncing with RomM…"
                val note =
                    withContext(Dispatchers.IO) {
                        runCatching { sync.afterPlay(current, info, coreFor(current), start, end, duration) }
                            .getOrElse {
                                Timber.e(it, "Sync after play failed")
                                "Couldn't sync with RomM after playing: ${it.message}"
                            }
                    }
                status = listOfNotNull(crash?.let {
                        val advice =
                            SwitchAddon.crashAdvice(applicationContext)
                                ?: driverProblem?.let { why -> "The recommended graphics driver couldn't be installed: $why." }
                                ?: "Playing again may get further; if not, try lower Graphics or another driver there."
                        "The game closed because of a problem ($it). $advice"
                    }, extrasNote.takeIf { switch }, note).joinToString(" ")
            }
            refreshOnTv()
            refreshDetail()
        }
    }

    /** A game controller's A button presses the focused item, and B goes back. */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (Idle.consumeTouch(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    /** Whether anything on the page is selected (a finger scroll can leave nothing selected). */
    private var pageHasFocus = false
    private var selectPlay: (() -> Unit)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (Idle.consumeKey(event)) return true
        // Nothing selected: the controller's first press selects Play (and scrolls back to it) instead of vanishing
        if (!pageHasFocus && prep == null && FocusRescue.isNavigation(event)) {
            val select = selectPlay
            if (select != null) {
                select()
                return true
            }
        }
        UiSounds.onKey(this, event)
        return when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A ->
                super.dispatchKeyEvent(KeyEvent(event.downTime, event.eventTime, event.action, KeyEvent.KEYCODE_DPAD_CENTER, event.repeatCount))
            KeyEvent.KEYCODE_BUTTON_B -> {
                if (event.action == KeyEvent.ACTION_UP) finish()
                true
            }
            else -> super.dispatchKeyEvent(event)
        }
    }

    // ---- the page

    @Composable
    private fun Screen() {
        val current = game
        val info = detail
        val playFocus = remember { FocusRequester() }
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        // Selecting anything in the top section asks the page to show the whole section (from the title down to
        // the selected button), not just the button. At the top that means no scrolling at all; coming up from
        // the achievements it means one scroll back to the top. If the section is taller than the screen, the
        // usual "just show the button" applies, so the buttons never end up off screen.
        val screenHeightPx = with(LocalDensity.current) { (LocalConfiguration.current.screenHeightDp.dp - 56.dp).toPx() }
        var headerWidth by remember { mutableStateOf(0f) }
        val headerResponder =
            remember(screenHeightPx) {
                object : BringIntoViewResponder {
                    override fun calculateRectForParent(localRect: Rect): Rect =
                        if (localRect.bottom <= screenHeightPx) Rect(0f, 0f, headerWidth, localRect.bottom) else localRect

                    override suspend fun bringChildIntoView(localRect: () -> Rect?) = Unit
                }
            }
        LaunchedEffect(current != null) {
            if (current != null) runCatching { playFocus.requestFocus() }
        }

        val preparing = prep
        // Coming back from the "Getting ready" screen (or a game), the Play button is selected again
        LaunchedEffect(preparing == null) {
            if (preparing == null && current != null) runCatching { playFocus.requestFocus() }
        }

        // This game's screenshots, softened and dimmed behind the page (the cover if RomM has none)
        val backdrop =
            remember(info, current?.coverFrontUrl) {
                info?.screenshots?.map { client.imageCandidates(it) }?.takeIf { it.isNotEmpty() }
                    ?: listOfNotNull(current?.coverFrontUrl?.let { listOf(it) })
            }

        val slides = remember { SlideSource(this@GameDetailActivity, retrogradeDb) }
        Box(Modifier.fillMaxSize().background(Ground)) {
            ScreenshotBackdrop(backdrop, background = Ground, secondsEach = 10)
            if (current == null) return@Box
            if (preparing != null) {
                PrepScreen(preparing, current)
                return@Box
            }
            androidx.compose.runtime.SideEffect {
                selectPlay = {
                    runCatching { playFocus.requestFocus() }
                    scope.launch { scroll.animateScrollTo(0) }
                }
            }
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .onFocusChanged { pageHasFocus = it.hasFocus }
                        .verticalScroll(scroll)
                        .padding(horizontal = 48.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Row(
                    modifier =
                        Modifier
                            .onSizeChanged { headerWidth = it.width.toFloat() }
                            .bringIntoViewResponder(headerResponder),
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    val underContract = contract
                    if (underContract == null) {
                        RommImage(
                            urls = listOfNotNull(current.coverFrontUrl),
                            description = "Cover",
                            modifier = Modifier.width(190.dp).height(254.dp).clip(RoundedCornerShape(10.dp)),
                        )
                    } else {
                        // Under contract: a gold border and a stamp; select the cover for the contract's details
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContractStamp(text = if (underContract.active) "CONTRACTED" else "PENDING")
                            var coverFocused by remember { mutableStateOf(false) }
                            Box(
                                Modifier
                                    .width(196.dp)
                                    .height(260.dp)
                                    .onFocusChanged { coverFocused = it.isFocused }
                                    .border(if (coverFocused) 5.dp else 3.dp, if (coverFocused) Color.White else Contracts.Gold, RoundedCornerShape(12.dp))
                                    .padding(3.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .tapClickable { showContract = true },
                            ) {
                                RommImage(
                                    urls = listOfNotNull(current.coverFrontUrl),
                                    description = "Cover, under contract",
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        contract?.let { c ->
                            val me = RetroAchievementsAccount.load(this@GameDetailActivity)?.username
                            Text(
                                if (c.active) {
                                    "UNDER CONTRACT  ·  ${Contracts.versus(c, me)}  ·  ${Contracts.timeLeft(c)}  ·  Payout: ${c.reward}"
                                } else {
                                    "CONTRACT PENDING  ·  ${Contracts.versus(c, me)}  ·  " +
                                        (if (c.awaitingAnswerFrom(me)) "waiting for your answer" else "waiting for ${c.waitingOn.joinToString(", ")}") +
                                        "  ·  ${Contracts.durationName(c.duration)} once accepted  ·  Payout: ${c.reward}"
                                },
                                color = Contracts.Gold,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                            )
                        }
                        Text(
                            (info?.platformName ?: "").uppercase(),
                            color = Lime,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.5.sp,
                        )
                        Text(
                            info?.title ?: current.title,
                            color = TextColor,
                            fontSize = 32.sp,
                            lineHeight = 36.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (info != null) {
                            val meta =
                                listOfNotNull(
                                    info.releaseDate?.let { year(it) },
                                    info.genres.take(3).joinToString(", ").ifBlank { null },
                                    info.companies.firstOrNull(),
                                    info.playerCount?.takeIf { it.isNotBlank() }?.let { "Players: $it" },
                                    info.regions.joinToString(", ").ifBlank { null },
                                ).joinToString("   ·   ")
                            if (meta.isNotBlank()) Text(meta, color = Quiet, fontSize = 13.sp)
                            Text(
                                info.summary?.let { clean(it) } ?: "RomM has no description for this game.",
                                color = Color(0xFFC9D2DD),
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        // Buttons that don't fit go to a second line instead of being squeezed
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            TvButton("Play", primary = true, modifier = Modifier.focusRequester(playFocus)) { play(true) }
                            TvButton("Pick a save" + (info?.saves?.size?.takeIf { it > 0 }?.let { " ($it)" } ?: "")) { showSaves = true }
                            if (SwitchAddon.isSwitch(current)) {
                                TvButton("Graphics") { chooseGraphics() }
                                if (RommExtras.wanted(info?.files.orEmpty()).isNotEmpty()) TvButton("Update and DLC") { chooseVersion() }
                            } else {
                                TvButton(if (cheatsOn > 0) "Cheats ($cheatsOn on)" else "Cheats") { showCheats = true }
                            }
                            if (info != null && supportsMultiplayer(info) && !SwitchAddon.isSwitch(current)) {
                                TvButton(
                                    "Play online" + (if (openRooms > 0) " ($openRooms room" + (if (openRooms == 1) "" else "s") + " open)" else ""),
                                ) { NetplayActivity.launch(this@GameDetailActivity, info.id) }
                            }
                            TvButton(if (favorite) "★ Favorite" else "☆ Favorite") { toggleFavorite() }
                            if (onTv) {
                                // Just the bin; the first press asks, the second removes, so a stray press does nothing
                                TvButton(
                                    if (confirmRemove) "Remove?" else "",
                                    icon = { TrashIcon(height = 20.dp, description = "Remove from this ${com.swordfish.lemuroid.lib.romm.Device.word}") },
                                    danger = confirmRemove,
                                ) {
                                    if (confirmRemove) {
                                        confirmRemove = false
                                        removeFromTv()
                                    } else {
                                        confirmRemove = true
                                        status = "Press the bin again to remove this game from this ${com.swordfish.lemuroid.lib.romm.Device.word}. Your saves are kept."
                                    }
                                }
                                LaunchedEffect(confirmRemove) {
                                    if (confirmRemove) {
                                        kotlinx.coroutines.delay(5000)
                                        confirmRemove = false
                                        if (status.startsWith("Press the bin")) status = ""
                                    }
                                }
                            }
                        }
                        if (status.isNotBlank()) Text(status, color = if (confirmRemove) Danger else Lime, fontSize = 13.sp, lineHeight = 18.sp)
                        // Who's player 1, 2, 3, 4 before you start
                        PlayersPanel(inputDeviceManager)
                    }
                }

                if (info != null) {
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatCard("TIME TO BEAT", timeToBeat(info), "From HowLongToBeat", Modifier.weight(1f).fillMaxHeight())
                        StatCard(
                            "ACHIEVEMENTS",
                            if (info.achievements.isEmpty()) "None for this game" else "${earnedCount(info)} of ${info.achievements.size} earned",
                            "RetroAchievements",
                            Modifier.weight(1f).fillMaxHeight(),
                        )
                        StatCard(
                            "SAVES IN ROMM",
                            if (info.saves.isEmpty()) "None yet" else "${info.saves.size} save" + (if (info.saves.size == 1) "" else "s"),
                            localSaveNote ?: info.lastPlayed?.let { "Last played ${date(it)}" } ?: "Not played yet",
                            Modifier.weight(1f).fillMaxHeight(),
                        )
                        StatCard(
                            "ON THIS ${com.swordfish.lemuroid.lib.romm.Device.word.uppercase()}",
                            if (onUsb) "On the USB drive" else if (onTv) "Downloaded" else "Downloads when you play",
                            size(info.sizeBytes),
                            Modifier.weight(1f).fillMaxHeight(),
                        )
                    }

                    if (info.achievements.isNotEmpty()) {
                        val session = achievementSession
                        val line =
                            when {
                                session != null -> "Last play here: ${session.summary}"
                                RetroAchievementsAccount.load(this@GameDetailActivity) == null ->
                                    "To earn these here, sign in under Settings → RetroAchievements."
                                else -> null
                            }
                        line?.let {
                            Text(
                                it,
                                color = if (session?.problem != null) Color(0xFFFFB74D) else RommSignInActivity.Quiet,
                                fontSize = 13.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }

                    // Screenshots the server can't deliver are left out instead of showing empty boxes
                    val shots = info.screenshots.filter { it !in failedShots }
                    if (shots.isNotEmpty()) {
                        SectionTitle("SCREENSHOTS")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(shots) { path ->
                                FocusCard(Modifier.width(264.dp).height(150.dp)) {
                                    RommImage(client.imageCandidates(path), "Screenshot", Modifier.fillMaxSize()) {
                                        failedShots = failedShots + path
                                    }
                                }
                            }
                        }
                    }

                    if (info.achievements.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            SectionTitle("ACHIEVEMENTS  ·  ${earnedCount(info)} / ${info.achievements.size}")
                            TvButton(if (earnedFirst) "Sort: Earned first" else "Sort: Game order") { earnedFirst = !earnedFirst }
                        }
                        val ordered = if (earnedFirst) info.achievements.sortedByDescending { isEarned(it) } else info.achievements
                        // A grid that scrolls down with the page, three across
                        ordered.chunked(3).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                rowItems.forEach { a ->
                                    AchievementCard(a, isEarned(a), Modifier.weight(1f).fillMaxHeight()) { shownAchievement = a }
                                }
                                repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
            NowPlayingChip(Modifier.align(Alignment.TopEnd).padding(top = 16.dp, end = 20.dp))
            // After a while with nothing pressed: full-screen screenshots, starting from this game's
            IdleSlideshowHost(
                start = BackdropNow.url?.let { slides.slideFor(current, listOf(it)) },
                source = slides,
            )
        }

        if (showSaves && current != null) SavePicker(info?.saves.orEmpty(), info?.states.orEmpty(), info?.id)
        val shown = contract
        if (showContract && shown != null) ContractDialog(shown)
        if (showCheats && current != null) {
            CheatPicker(current, onChanged = { cheatsOn = it }, onDismiss = { showCheats = false })
        }
        shownAchievement?.let { AchievementDetail(it) }
    }

    /** RomM descriptions sometimes carry line breaks as stray "rn" letters; turn them back into paragraphs. */
    private fun clean(text: String): String =
        text.replace("\\r\\n", "\n").replace("\\n", "\n").replace("\r\n", "\n")
            .replace(Regex("(?<=[.!?\"”)])(?:rn)+(?=[A-Z\"“(])"), "\n\n")
            .trim()

    /** One achievement in full: large badge, whether it's earned and when, points, and the whole description. */
    @Composable
    private fun AchievementDetail(a: RommAchievement) {
        val close = remember { FocusRequester() }
        LaunchedEffect(a) { runCatching { close.requestFocus() } }
        val isEarned = isEarned(a)
        Dialog(onDismissRequest = { shownAchievement = null }) {
            Column(
                modifier =
                    Modifier
                        .width(560.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Panel)
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    RommImage(badgeUrls(a, isEarned), null, Modifier.size(112.dp).clip(RoundedCornerShape(10.dp)))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(a.title, color = TextColor, fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (isEarned) {
                                "Earned" + (a.badgeId?.let { earned[it] }?.let { date(it) }?.takeIf { it.isNotBlank() }?.let { " on $it" } ?: "")
                            } else {
                                "Locked"
                            },
                            color = if (isEarned) Lime else Quiet,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            listOfNotNull(
                                "${a.points} points",
                                a.type?.takeIf { it.isNotBlank() }?.replace('_', ' ')?.replaceFirstChar { it.uppercase() },
                                a.numAwarded.takeIf { it > 0 }?.let { "Earned by $it players" },
                            ).joinToString("   ·   "),
                            color = Quiet,
                            fontSize = 13.sp,
                        )
                    }
                }
                Text(a.description, color = Color(0xFFC9D2DD), fontSize = 15.sp, lineHeight = 21.sp)
                TvButton("Close", modifier = Modifier.focusRequester(close)) { shownAchievement = null }
            }
        }
    }

    private fun badgeUrls(
        a: RommAchievement,
        isEarned: Boolean,
    ): List<String> =
        if (isEarned) {
            listOfNotNull(a.badgeUrl) + client.imageCandidates(a.badgePath)
        } else {
            listOfNotNull(a.badgeUrlLock) + client.imageCandidates(a.badgePathLock) + listOfNotNull(a.badgeUrl)
        }

    /** Multiplayer when RomM says so; shown too when RomM has no player information for the game. */
    private fun supportsMultiplayer(info: RommRomDetail): Boolean {
        val maxPlayers = Regex("\\d+").findAll(info.playerCount ?: "").mapNotNull { it.value.toIntOrNull() }.maxOrNull() ?: 0
        val modes = info.gameModes.map { it.lowercase() }
        if (maxPlayers > 1 || modes.any { "multi" in it || "co-op" in it || "coop" in it || "split" in it || "versus" in it }) return true
        return modes.isEmpty() && maxPlayers == 0
    }

    /**
     * Earned if RomM says so, if RetroAchievements says so (RomM can lag behind), or if it unlocked in the last
     * session here (shows straight away, even before either has caught up).
     */
    private fun isEarned(a: RommAchievement): Boolean =
        (a.badgeId?.let { earned.containsKey(it) } ?: false) ||
            (a.raId?.let { it in raUnlocked } == true) ||
            (achievementSession?.unlocks?.contains(a.title) == true)

    private fun earnedCount(info: RommRomDetail) = info.achievements.count { isEarned(it) }

    @Composable
    private fun SavePicker(
        saves: List<RommSave>,
        states: List<RommState>,
        romId: Int?,
    ) {
        val fromTv = remember(romId) { romId?.let { sync.uploadedStateIds(it) } ?: emptySet() }
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Dialog(onDismissRequest = { showSaves = false }) {
            Column(
                modifier =
                    Modifier
                        .width(560.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Panel)
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Pick a save", color = TextColor, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Column(
                    modifier = Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SaveRow("Continue", "Syncs with RomM, then picks up where you left off", Modifier.focusRequester(first)) { play(true) }
                    if (saves.isNotEmpty()) PickerHeading("IN-GAME SAVES")
                    saves.forEach { save ->
                        SaveRow(
                            save.fileName,
                            listOfNotNull(
                                save.slot?.let { "Slot: $it" },
                                save.emulator,
                                date(save.updatedAt),
                                size(save.size),
                            ).joinToString("   ·   "),
                        ) { playWithSave(save) }
                    }
                    if (states.isNotEmpty()) PickerHeading("SAVE STATES")
                    states.forEach { state ->
                        SaveRow(
                            state.fileName,
                            listOfNotNull(
                                when {
                                    state.id in fromTv -> "From this ${com.swordfish.lemuroid.lib.romm.Device.word}"
                                    // RomM TV names its states "<game> - TV autosave.state", "- phone slot 2.state"…
                                    Regex(" - (TV|phone|tablet) (autosave|slot \\d+)\\.state$").containsMatchIn(state.fileName) ->
                                        "From your other " + Regex(" - (TV|phone|tablet) ").find(state.fileName)!!.groupValues[1]
                                    else -> state.emulator?.let { "From the web player ($it)" }
                                },
                                date(state.updatedAt),
                                size(state.size),
                            ).joinToString("   ·   "),
                        ) { playWithState(state) }
                    }
                }
                Text(
                    if (saves.isEmpty() && states.isEmpty()) {
                        "Nothing in RomM for this game yet. Your saves and save states upload after you play."
                    } else {
                        "In-game saves replace this ${com.swordfish.lemuroid.lib.romm.Device.word}'s save (the old one is kept as a backup). A save state starts the game " +
                            "exactly where it was made; states from the web player may not load if its emulator version differs."
                    },
                    color = Quiet,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }

    /** "Getting ready": cover, a progress bar for the download, and a checklist of what's being fetched. */
    @Composable
    private fun PrepScreen(
        p: Prep,
        current: Game,
    ) {
        val cancel = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 80.dp, vertical = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RommImage(
                urls = listOfNotNull(current.coverFrontUrl),
                description = "Cover",
                modifier = Modifier.width(210.dp).height(280.dp).clip(RoundedCornerShape(10.dp)),
            )
            // scrolls on short (phone) screens
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("GETTING READY", color = Quiet, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                Text(detail?.title ?: current.title, color = TextColor, fontSize = 32.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)

                val fraction =
                    when {
                        p.game == StepState.DONE -> 1f
                        p.totalBytes > 0 -> (p.doneBytes.toFloat() / p.totalBytes).coerceIn(0f, 1f)
                        else -> 0f
                    }
                Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Raised)) {
                    Box(Modifier.fillMaxWidth(fraction).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Lime))
                }
                Text(
                    when {
                        p.game == StepState.WORKING && p.totalBytes > 0 ->
                            "Downloading the game from your server: ${size(p.doneBytes)} of ${size(p.totalBytes)}. This only happens the first time."
                        p.game == StepState.WORKING -> "Downloading the game from your server. This only happens the first time."
                        p.save == StepState.WORKING -> "Checking your save with RomM…"
                        else -> "Getting the emulator and system files…"
                    },
                    color = Quiet,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )

                Column {
                    PrepRow("Emulator for ${detail?.platformName ?: "this system"}", p.core)
                    PrepRow("System files (BIOS) from your server", p.bios)
                    PrepRow("Game file", p.game)
                    PrepRow("Your latest save", p.save)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvButton("Cancel", modifier = Modifier.focusRequester(cancel)) {
                        cancelPrep = true
                        status = "Cancelling…"
                    }
                    Text(
                        if (com.swordfish.lemuroid.lib.romm.Device.isTv(this@GameDetailActivity)) {
                            "The game starts by itself when everything is ready."
                        } else {
                            "You can use other apps or turn the screen off; the download keeps going. The game starts when you're back here."
                        },
                        color = Quiet,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }

    @Composable
    private fun PrepRow(
        label: String,
        state: StepState,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when (state) {
                    StepState.DONE -> "✓"
                    StepState.WORKING -> "↓"
                    StepState.FAILED -> "!"
                    StepState.WAITING -> "○"
                },
                color = if (state == StepState.DONE) Lime else if (state == StepState.WAITING) Quiet else TextColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(20.dp),
            )
            Text(label, color = if (state == StepState.WAITING) Quiet else TextColor, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text(
                when (state) {
                    StepState.DONE -> "Ready"
                    StepState.WORKING -> "Working"
                    StepState.FAILED -> "Failed"
                    StepState.WAITING -> "Next"
                },
                color = if (state == StepState.DONE) Lime else if (state == StepState.WAITING) Quiet else TextColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }

    @Composable
    private fun PickerHeading(text: String) {
        Text(text, color = Quiet, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp, modifier = Modifier.padding(top = 6.dp))
    }

    @Composable
    private fun SaveRow(
        title: String,
        subtitle: String,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        FocusCard(modifier.fillMaxWidth(), onClick = onClick) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(title, color = TextColor, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = Quiet, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    @Composable
    private fun AchievementCard(
        a: RommAchievement,
        isEarned: Boolean,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        FocusCard(modifier, onClick = onClick) {
            Row(
                Modifier.fillMaxWidth().padding(10.dp).alpha(if (isEarned) 1f else 0.6f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RommImage(badgeUrls(a, isEarned), null, Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)))
                Column {
                    Text(a.title, color = TextColor, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        (if (isEarned) "Earned" else "Locked") + "  ·  ${a.points} pts",
                        color = if (isEarned) Lime else Quiet,
                        fontSize = 11.sp,
                    )
                    Text(a.description, color = Quiet, fontSize = 11.sp, lineHeight = 14.sp)
                }
            }
        }
    }

    @Composable
    private fun SectionTitle(text: String) {
        Text(text, color = Quiet, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
    }

    @Composable
    private fun StatCard(
        label: String,
        value: String,
        note: String,
        modifier: Modifier = Modifier,
    ) {
        Column(
            modifier =
                modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Panel)
                    .border(1.dp, Line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(label, color = Quiet, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
            Text(value, color = TextColor, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
            Text(note, color = Quiet, fontSize = 11.sp, lineHeight = 14.sp)
        }
    }

    @Composable
    private fun TvButton(
        text: String,
        primary: Boolean = false,
        modifier: Modifier = Modifier,
        icon: (@Composable () -> Unit)? = null,
        danger: Boolean = false,
        onFocused: () -> Unit = {},
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val shape = RoundedCornerShape(8.dp)
        Box(
            modifier
                .focusSound().onFocusChanged {
                    if (it.isFocused && !focused) onFocused()
                    focused = it.isFocused
                }
                .border(2.dp, if (focused) Lime else Color.Transparent, RoundedCornerShape(11.dp))
                .padding(4.dp)
                .clip(shape)
                .background(if (danger) Danger else if (primary) Green else Raised)
                .tapClickable(onClick)
                .padding(horizontal = if (icon != null && text.isEmpty()) 12.dp else 16.dp, vertical = 9.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                icon?.invoke()
                if (text.isNotEmpty()) {
                    Text(
                        text,
                        color = if (primary || danger) Color.White else TextColor,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }

    /** A card that shows a lime outline while the controller is on it. */
    @Composable
    private fun FocusCard(
        modifier: Modifier = Modifier,
        onClick: () -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val shape = RoundedCornerShape(10.dp)
        Box(
            modifier
                .focusSound().onFocusChanged { focused = it.isFocused }
                .border(2.dp, if (focused) Lime else Line, shape)
                .clip(shape)
                .background(Raised)
                .tapClickable(onClick),
        ) {
            content()
        }
    }

    /** Shows the first address that loads (the server keeps images under more than one file type). */
    @Composable
    private fun RommImage(
        urls: List<String>,
        description: String?,
        modifier: Modifier = Modifier,
        onFailed: () -> Unit = {},
    ) {
        var index by remember(urls) { mutableStateOf(0) }
        if (urls.isEmpty()) {
            Box(modifier.background(Raised))
            return
        }
        AsyncImage(
            model = urls[index.coerceAtMost(urls.lastIndex)],
            contentDescription = description,
            contentScale = ContentScale.Crop,
            modifier = modifier.background(Raised),
            onError = { if (index < urls.lastIndex) index++ else onFailed() },
        )
    }

    // ---- wording

    private fun timeToBeat(info: RommRomDetail): String {
        val parts =
            listOfNotNull(
                info.hltbMain?.let { "Story ${hours(it)}" },
                info.hltbExtra?.let { "Extras ${hours(it)}" },
                info.hltbComplete?.let { "100% ${hours(it)}" },
            )
        return if (parts.isEmpty()) "Not known" else parts.joinToString("  ·  ")
    }

    private fun hours(seconds: Int): String {
        val h = Math.round(seconds / 3600.0 * 2) / 2.0
        return if (h == Math.floor(h)) "${h.toInt()} h" else "$h h"
    }

    private fun year(value: Long): String {
        val millis = if (value > 100_000_000_000L) value else value * 1000
        return Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.YEAR).toString()
    }

    private fun date(iso: String): String =
        runCatching {
            val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val parsed = parser.parse(iso.take(19).replace(' ', 'T'))!!
            SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault()).format(parsed)
        }.getOrDefault("")

    private fun size(bytes: Long): String =
        when {
            bytes >= 1_000_000_000 -> String.format(Locale.US, "%.1f GB", bytes / 1e9)
            bytes >= 1_000_000 -> String.format(Locale.US, "%.0f MB", bytes / 1e6)
            bytes > 0 -> String.format(Locale.US, "%.0f KB", bytes / 1e3)
            else -> ""
        }

    @Composable
    private fun ContractDialog(c: Contracts.Contract) {
        val me = remember { RetroAchievementsAccount.load(this@GameDetailActivity)?.username }
        val key = remember { RaWeb.apiKey(this@GameDetailActivity) }
        var standings by remember(c) { mutableStateOf<List<Contracts.Standing>?>(null) }
        var tick by remember { mutableStateOf(0) }
        LaunchedEffect(c) {
            if (key == null) return@LaunchedEffect
            while (true) {
                standings = withContext(Dispatchers.IO) { runCatching { Contracts.standings(key, c) }.getOrNull() } ?: standings
                standings?.let { st -> withContext(Dispatchers.IO) { Contracts.checkFinish(this@GameDetailActivity, c, st) } }
                kotlinx.coroutines.delay(30_000)
            }
        }
        LaunchedEffect(Unit) {
            while (true) {
                kotlinx.coroutines.delay(1_000)
                tick++
            }
        }
        val close = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
        Dialog(onDismissRequest = { showContract = false }) {
            Column(
                Modifier
                    .width(620.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Ground)
                    .border(2.dp, Contracts.Gold, RoundedCornerShape(16.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                androidx.compose.runtime.key(tick) {
                    ContractDetails(
                        c,
                        standings,
                        me,
                        note = if (key == null) "Add your RetroAchievements web API key (select your picture on the home screen) to see everyone's progress." else null,
                    )
                }
                TvButton("Close", primary = true, modifier = Modifier.focusRequester(close)) { showContract = false }
            }
        }
    }

    companion object {
        private const val REQUEST_WAKE_ADDON = 4107
        private const val REQUEST_NOTIFICATIONS = 4108
        private const val EXTRA_GAME_ID = "game_id"

        private val Ground = RommSignInActivity.Ground
        private val Panel = RommSignInActivity.Panel
        private val Raised = Color(0xFF1E2633)
        private val Danger = Color(0xFFC62828)
        private val Line = RommSignInActivity.Line
        private val TextColor = RommSignInActivity.TextColor
        private val Quiet = RommSignInActivity.Quiet
        private val Lime = RommSignInActivity.Lime
        private val Green = RommSignInActivity.Green

        /** Brings this game's page back if it's still open, else opens it. */
        fun returnIntent(
            context: Context,
            gameId: Int,
        ): Intent =
            Intent(context, GameDetailActivity::class.java).putExtra(EXTRA_GAME_ID, gameId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun launch(
            context: Context,
            game: Game,
        ) {
            context.startActivity(Intent(context, GameDetailActivity::class.java).putExtra(EXTRA_GAME_ID, game.id))
        }
    }
}
