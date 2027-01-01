package rommtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommAchievement
import com.swordfish.lemuroid.lib.romm.RommExtras
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommRomDetail
import com.swordfish.lemuroid.lib.romm.Contracts
import com.swordfish.lemuroid.lib.romm.RommSave
import com.swordfish.lemuroid.lib.romm.RommState
import com.swordfish.lemuroid.lib.romm.RommStates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rommtv.Activity
import rommtv.DolphinGames
import rommtv.RaAccount
import rommtv.Screens
import rommtv.Sharpness
import rommtv.States
import rommtv.SwitchGames
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GamePage(
    state: AppState,
    rom: RommRom,
    /** Only for drawing the page without a server. */
    preview: Pair<RommRomDetail, Activity.History>? = null,
    startPicking: Boolean = false,
    startGraphics: Boolean = false,
    startFrames: Boolean = false,
    startControls: Boolean = false,
    startVersions: Boolean = false,
    startScreens: Boolean = false,
) {
    val play = remember { FocusRequester() }
    var detail by remember(rom.id) { mutableStateOf(preview?.first) }
    var history by remember(rom.id) { mutableStateOf(preview?.second) }
    var picking by remember(rom.id) { mutableStateOf(startPicking) }
    var picture by remember(rom.id) { mutableStateOf<Int?>(null) }
    val busy = state.busyWith == rom.id
    var badge by remember(rom.id) { mutableStateOf<RommAchievement?>(null) }
    // The achievement looked at last, selected again when its card closes
    var looked by remember(rom.id) { mutableStateOf<RommAchievement?>(null) }
    val lookedAt = remember { FocusRequester() }
    var earned by remember(rom.id) { mutableStateOf(emptyMap<String, String>()) }
    var unlocked by remember(rom.id) { mutableStateOf(emptySet<Int>()) }
    var earnedFirst by remember(rom.id) { mutableStateOf(false) }
    val account = RaAccount.current
    val console = consoleOf(rom)
    var graphics by remember(rom.id) { mutableStateOf(startGraphics) }
    var preset by remember(rom.id) { mutableStateOf(SwitchGames.preset(rom.id)) }
    var arranging by remember(rom.id) { mutableStateOf(startScreens) }
    var screens by remember(rom.id) { mutableStateOf(Screens.of(rom.id)) }
    var framing by remember(rom.id) { mutableStateOf(startFrames) }
    var frames by remember(rom.id) { mutableStateOf(SwitchGames.frames(rom.id)) }
    var holding by remember(rom.id) { mutableStateOf(startControls) }
    var controls by remember(rom.id) { mutableStateOf(DolphinGames.wiiControls(rom.id)) }
    var versions by remember(rom.id) { mutableStateOf(startVersions) }
    var updated by remember(rom.id, busy) { mutableStateOf(SwitchGames.usesUpdate(rom.id)) }
    val overlay = picking || graphics || framing || arranging || holding || versions || picture != null
    LaunchedEffect(rom.id, overlay, busy, state.backInFront) { if (!overlay) runCatching { play.requestFocus() } }
    LaunchedEffect(rom.id, busy) {
        if (busy || preview != null) return@LaunchedEffect
        withContext(Dispatchers.IO) { runCatching { state.client.romDetail(rom.id) } }.onSuccess { detail = it }
        withContext(Dispatchers.IO) { runCatching { state.activity.history(rom.id) } }.onSuccess { history = it }
    }
    val info = detail
    var contract by remember(rom.id) { mutableStateOf<Contracts.Contract?>(null) }
    LaunchedEffect(rom.id, account?.username) {
        val me = account?.username ?: return@LaunchedEffect
        contract = ask { Contracts.forGame(rom.id, me) }.getOrNull()
        if (preview == null) ask { Contracts.fetch() }.onSuccess { contract = ask { Contracts.forGame(rom.id, me) }.getOrNull() }
    }
    LaunchedEffect(info?.raId, account?.username, state.raFresh) {
        val raId = info?.raId ?: return@LaunchedEffect
        if (preview != null || info.achievements.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.IO) { runCatching { state.client.earnedAchievements(raId) } }.onSuccess { earned = it }
        withContext(Dispatchers.IO) { RaAccount.unlocked(raId) }?.let { unlocked = it }
    }
    LaunchedEffect(badge) { if (badge == null && looked != null) runCatching { lookedAt.requestFocus() } }

    // Any of these can be the first to know
    fun isEarned(a: RommAchievement) = a.badgeId in earned || a.raId in unlocked || a.raId in state.unlocked[rom.id].orEmpty()
    val shots = remember(info) { info?.screenshots.orEmpty().map { state.client.imageCandidates(it) } }
    var shot by remember(rom.id) { mutableStateOf(0) }
    LaunchedEffect(shots) {
        while (shots.size > 1) {
            delay(10_000)
            shot = (shot + 1) % shots.size
        }
    }
    val installed = rom.id in state.installed
    val places = if (console != null && States.supports(console)) info?.states.orEmpty() else emptyList()
    val extras = remember(info) { if (console?.isSwitch == true) RommExtras.wanted(info?.files ?: rom.files) else emptyList() }
    val dlc = extras.filter { it.first == RommExtras.DLC }.map { it.second }
    val hasUpdate = extras.any { it.first == RommExtras.UPDATE }
    val newest = remember(rom.id, busy) { SwitchGames.version(rom.id) }

    // Back closes the picture or the list of saves first
    if (overlay || badge != null) {
        ClosesOnBack(state) {
            picking = false
            badge = null
            graphics = false
            framing = false
            arranging = false
            holding = false
            versions = false
            picture = null
        }
    }
    Box(Modifier.fillMaxSize()) {
        SoftPicture(state.session, shots.getOrNull(shot) ?: listOfNotNull(state.client.coverUrl(rom)))
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        PageTop.On { scroll.animateScrollTo(0) }
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 48.dp, vertical = 32.dp), Arrangement.spacedBy(22.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(34.dp)) {
                Box(Modifier.width(250.dp).aspectRatio(0.75f).clip(RoundedCornerShape(12.dp)).background(Look.Panel)) {
                    Cover(state.session, state.client.coverUrl(rom), Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f), Arrangement.spacedBy(9.dp)) {
                    Text(consoleOf(rom)?.name.orEmpty().uppercase(), color = Look.Lime, fontSize = 14.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(info?.title ?: rom.title, color = Look.Words, fontSize = 36.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
                    contract?.let { c ->
                        Selectable(color = Gold.Ink, line = Gold.Deep, onClick = { state.openContracts(ContractView.One(c)) }) {
                            Text(
                                (if (c.active) "UNDER CONTRACT" else "CONTRACT PENDING") + "  ·  ${Contracts.versus(c, account?.username)}  ·  ${Contracts.timeLeft(c)}  ·  Payout: ${c.reward}",
                                Modifier.padding(horizontal = 14.dp, vertical = 8.dp), color = Gold.Bright, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    if (info != null) {
                        val about =
                            listOfNotNull(
                                info.releaseDate?.let { year(it) },
                                info.genres.take(3).joinToString(", ").ifBlank { null },
                                info.companies.firstOrNull(),
                                info.playerCount?.takeIf { it.isNotBlank() }?.let { "Players: $it" },
                                info.regions.joinToString(", ").ifBlank { null },
                            ).joinToString("   ·   ")
                        if (about.isNotBlank()) Text(about, color = Look.Quiet, fontSize = 15.sp)
                        Text(
                            info.summary?.replace(Regex("<[^>]*>"), "")?.trim() ?: "RomM has no description for this game.",
                            color = Color(0xFFC9D2DD),
                            fontSize = 16.sp,
                            lineHeight = 23.sp,
                            maxLines = 7,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        // What's above can't be selected, so reaching these scrolls all the way up, if they still fit then
                        Modifier.onFocusChanged {
                            if (it.hasFocus && scroll.viewportSize > 620) scope.launch {
                                delay(200)
                                scroll.animateScrollTo(0)
                            }
                        },
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Pill(if (busy) "Please wait…" else "Play", Modifier.focusRequester(play), Look.Green) { state.play(rom) }
                        Pill("Pick a save" + ((info?.saves.orEmpty().size + places.size).takeIf { it > 0 }?.let { " ($it)" } ?: "")) { if (state.busyWith == null) picking = true }
                        if (console?.addon == true || console?.sharpness != null) Pill("Graphics: ${preset.replaceFirstChar(Char::uppercase)}") { if (state.busyWith == null) graphics = true }
                        if (console?.isWii == true) Pill("Controls: ${DolphinGames.wiiControlsName(controls)}") { if (state.busyWith == null) holding = true }
                        if (console?.screens != null) Pill("Screens: ${Screens.name(screens)}") { if (state.busyWith == null) arranging = true }
                        if (console?.isSwitch == true) Pill("Extra frames: ${SwitchGames.framesName(frames)}") { if (state.busyWith == null) framing = true }
                        if (extras.isNotEmpty()) {
                            val version = if (!hasUpdate) null else if (!updated) "Original version" else if (newest.isBlank()) "Newest version" else "Version $newest"
                            Pill(listOfNotNull(version, "${dlc.size} DLC".takeIf { dlc.isNotEmpty() }).joinToString(" + ")) { if (state.busyWith == null) versions = true }
                        }
                        if (!busy) Pill("Game guide") { state.openPanel(rom, playing = false, withGuide = true) }
                        val favorite = rom.id in state.lists.favorites
                        Pill(if (favorite) "★ Favorite" else "☆ Favorite") { state.setFavorite(rom, !favorite) }
                        val report = remember(rom.id, busy) { SwitchGames.crashReport(rom.id).takeIf { it.exists() } }
                        if (report != null && !busy) Pill("Crash report") { runCatching { ProcessBuilder("explorer.exe", "/select,", report.path).start() } }
                        if (installed && !busy) Pill("Remove from this PC") { state.remove(rom) }
                        Pill("Back") { state.close() }
                    }
                    Spacer(Modifier.height(2.dp))
                    if (busy) {
                        val progress = state.progress
                        Text(state.step + (progress?.let { "  ${(it * 100).toInt()}%" } ?: "…"), color = Look.Words, fontSize = 17.sp)
                        if (progress != null) LinearProgressIndicator({ progress }, Modifier.width(420.dp), color = Look.Lime, trackColor = Look.Line)
                    } else {
                        val result = state.results[rom.id].orEmpty()
                        if (result.isNotBlank()) Text(result, color = Look.Lime, fontSize = 16.sp, lineHeight = 22.sp)
                        Text("To quit a game: Esc, or ${if (console?.addon == true) "hold " else ""}Start + Select on a controller${if (console?.addon == true) " (+ and − on Joy-Cons)" else ""}. Save inside the game first.", color = Look.Quiet, fontSize = 14.sp)
                        Text("While you play: Ctrl + Alt + G, or hold Select + Y on a controller, for the guide and more.", color = Look.Quiet, fontSize = 14.sp)
                        if (console?.screens != null) {
                            Text("Touch screen: click with the mouse, or point with the right stick and " + (if (console.core == "citra") "press it" else "pull the right trigger") + " to tap.", color = Look.Quiet, fontSize = 14.sp)
                        }
                    }
                }
            }
            if (info != null) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(14.dp)) {
                    val card = Modifier.weight(1f).fillMaxHeight()
                    Card("TIME TO BEAT", timeToBeat(info), "From HowLongToBeat", card)
                    val played = history
                    Card(
                        "YOU'VE PLAYED",
                        if (played == null || played.sessions.isEmpty()) "Not yet" else length(played.totalMillis),
                        played?.sessions?.firstOrNull()?.let { "Last played ${ago(it.at)}" } ?: "Counts every device",
                        card,
                    )
                    val total = info.achievements.size
                    Card(
                        "ACHIEVEMENTS",
                        if (total == 0) "None for this game" else "${info.achievements.count { isEarned(it) }} of $total earned",
                        if (total > 0 && account == null) "Sign in under Settings to earn them" else "RetroAchievements",
                        card,
                    )
                    Card("SAVES IN ROMM", listOf("save" to info.saves.size, "save state" to places.size).filter { it.second > 0 }.joinToString(", ") { (what, n) -> "$n $what" + (if (n == 1) "" else "s") }.ifEmpty { "None yet" }, (info.saves.map { it.updatedAt } + places.map { it.updatedAt }).maxOrNull()?.let { "Newest ${when_(it)}" } ?: "They upload after you play", card)
                    Card("ON THIS PC", if (installed) "Downloaded" else "Downloads when you play", size(info.sizeBytes), card)
                }
            }
            if (shots.isNotEmpty()) {
                Heading("SCREENSHOTS")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(shots) { i, urls ->
                        Selectable(Modifier.width(320.dp).height(180.dp), line = Look.Line, onClick = { picture = i }) { Picture(state.session, urls, Modifier.fillMaxSize()) }
                    }
                }
            }
            val achievements = info?.achievements.orEmpty()
            if (achievements.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Heading("ACHIEVEMENTS  ·  ${achievements.count { isEarned(it) }} OF ${achievements.size}")
                    Spacer(Modifier.weight(1f))
                    Pill(if (earnedFirst) "Earned first ✓" else "Earned first") { earnedFirst = !earnedFirst }
                    if (account == null) Pill("Sign in to earn these") { state.openRa() } else info?.raId?.let { id -> Pill("Leaderboards and more") { state.openRa(game = id) } }
                }
                val ordered = if (earnedFirst) achievements.sortedByDescending { isEarned(it) } else achievements
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (row in ordered.chunked(3)) {
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
                            for (a in row) {
                                val on = isEarned(a)
                                Selectable(Modifier.weight(1f).fillMaxHeight().then(if (a == looked) Modifier.focusRequester(lookedAt) else Modifier), line = Look.Line, onClick = {
                                    looked = a
                                    badge = a
                                }) {
                                    Row(Modifier.fillMaxWidth().padding(14.dp).alpha(if (on) 1f else 0.6f), Arrangement.spacedBy(12.dp)) {
                                        Picture(state.session, badgeUrls(state, a, on), Modifier.size(52.dp).clip(RoundedCornerShape(6.dp)))
                                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                                            Text(a.title, color = Look.Words, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold)
                                            Text((if (on) "Earned" else "Locked") + "  ·  ${a.points} points", color = if (on) Look.Lime else Look.Quiet, fontSize = 13.sp)
                                            Text(a.description, color = Look.Quiet, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            val sessions = history?.sessions.orEmpty()
            if (sessions.isNotEmpty()) {
                Heading("PLAY HISTORY")
                Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Look.Panel).padding(horizontal = 20.dp, vertical = 10.dp)) {
                    for (s in sessions.take(8)) {
                        Row(Modifier.width(620.dp).padding(vertical = 7.dp)) {
                            Text(date(s.at), Modifier.weight(1f), color = Look.Words, fontSize = 15.sp)
                            Text(length(s.millis), Modifier.weight(0.6f), color = Look.Lime, fontSize = 15.sp)
                            Text(s.device.orEmpty(), Modifier.weight(1.2f), color = Look.Quiet, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
        if (picking) {
            SavePicker(info?.saves.orEmpty(), places, { picking = false }) { save, place ->
                picking = false
                state.play(rom, save, place)
            }
        }
        if (graphics) {
            val choices =
                if (console?.isSwitch == true) SwitchGames.presets().map { Triple(it.id, it.name, "${it.lines}p, ${it.about}") } else if (console?.sharpness != null) Sharpness.presets(console).map { Triple(it.id, it.name, it.about) } else DolphinGames.presets().map { Triple(it.id, it.name, it.about) }
            Picker("Graphics", choices, "For this game only. If it runs slowly, pick a lower one.", preset, { graphics = false }) {
                SwitchGames.setPreset(rom.id, it)
                preset = it
                graphics = false
            }
        }
        if (arranging) {
            Picker("Screens", Screens.choices, "For this game only.", screens, { arranging = false }) {
                Screens.set(rom.id, it)
                screens = it
                arranging = false
            }
        }
        if (framing) {
            Picker(
                "Extra frames",
                SwitchGames.frameChoices(),
                "For this game only, with Lossless.dll from your RomM server. Makes movement smoother, but takes some graphics power and adds a little delay.",
                frames,
                { framing = false },
            ) {
                SwitchGames.setFrames(rom.id, it)
                frames = it
                framing = false
            }
        }
        if (versions) {
            val with = if (newest.isBlank()) "Newest version" else "Version $newest"
            Picker(
                "Update and DLC",
                if (hasUpdate) listOf(Triple("on", with, "uses the update in RomM"), Triple("off", "Original version", "if the update causes trouble")) else listOf(Triple("on", "Original version", "there's no update for this game in RomM")),
                (if (dlc.isEmpty()) "No DLC in RomM. " else "DLC, always on: " + dlc.joinToString(", ") { it.fileName.substringBeforeLast('.') }.take(300) + ". ") +
                    "Both come from the game's update and dlc folders in RomM. A save made with the update may not open without it.",
                if (updated || !hasUpdate) "on" else "off",
                { versions = false },
            ) {
                if (hasUpdate) SwitchGames.setUsesUpdate(rom.id, it == "on")
                updated = SwitchGames.usesUpdate(rom.id)
                versions = false
            }
        }
        if (holding) {
            Picker("Controls", DolphinGames.wiiChoices, "For this game only. Wii games were made for different controllers; the game's box or manual says which.", controls, { holding = false }) {
                DolphinGames.setWiiControls(rom.id, it)
                controls = it
                holding = false
            }
        }
        badge?.let { a ->
            val on = isEarned(a)
            val close = remember { FocusRequester() }
            LaunchedEffect(a) { runCatching { close.requestFocus() } }
            Shade({ badge = null }) {
                Column(Modifier.width(620.dp).clip(RoundedCornerShape(18.dp)).background(Look.Panel).padding(28.dp), Arrangement.spacedBy(16.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Picture(state.session, badgeUrls(state, a, on), Modifier.size(112.dp).clip(RoundedCornerShape(10.dp)))
                        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                            Text(a.title, color = Look.Words, fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
                            Text(if (on) "Earned" + (earned[a.badgeId]?.let { " on ${RaWeb.prettyDate(it)}" } ?: "") else "Locked", color = if (on) Look.Lime else Look.Quiet, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(
                                    "${a.points} points",
                                    a.type?.ifBlank { null }?.replace('_', ' ')?.replaceFirstChar(Char::uppercase),
                                    a.numAwarded.takeIf { it > 0 }?.let { "Earned by $it players" },
                                ).joinToString("  ·  "),
                                color = Look.Quiet,
                                fontSize = 14.sp,
                            )
                        }
                    }
                    Text(a.description, color = Look.Words, fontSize = 16.sp, lineHeight = 23.sp)
                    Pill("Close", Modifier.focusRequester(close)) { badge = null }
                }
            }
        }
        picture?.let { i -> FullPicture(state, shots, i, { picture = it }, { picture = null }) }
    }
}

private fun badgeUrls(state: AppState, a: RommAchievement, on: Boolean): List<String> =
    if (on) listOfNotNull(a.badgeUrl) + state.client.imageCandidates(a.badgePath)
    else listOfNotNull(a.badgeUrlLock) + state.client.imageCandidates(a.badgePathLock) + listOfNotNull(a.badgeUrl)

@Composable
private fun Card(label: String, value: String, note: String, modifier: Modifier) =
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Look.Panel).padding(18.dp), Arrangement.spacedBy(5.dp)) {
        Text(label, color = Look.Quiet, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
        Text(value, color = Look.Words, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
        Text(note, color = Look.Quiet, fontSize = 13.sp)
    }

@Composable
private fun Shade(onClose: () -> Unit, content: @Composable () -> Unit) =
    Box(Modifier.fillMaxSize().background(Color(0xD9000000)).clickable(remember { MutableInteractionSource() }, null, onClick = onClose), Alignment.Center) { content() }

@Composable
private fun SavePicker(saves: List<RommSave>, places: List<RommState>, onClose: () -> Unit, onPick: (RommSave?, RommState?) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Shade(onClose) {
        Column(
            Modifier.width(680.dp).clip(RoundedCornerShape(18.dp)).background(Look.Panel).clickable(remember { MutableInteractionSource() }, null) {}.padding(26.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Text("Pick a save", color = Look.Words, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                SaveRow("Continue", "Syncs with RomM, then picks up where you left off", Modifier.focusRequester(first)) { onPick(null, null) }
                if (saves.isNotEmpty() && places.isNotEmpty()) PickerLabel("IN-GAME SAVES")
                for (save in saves) {
                    SaveRow(save.fileName, listOfNotNull(when_(save.updatedAt), save.emulator, save.slot?.let { "Slot: $it" }, size(save.size)).joinToString("   ·   ")) { onPick(save, null) }
                }
                if (places.isNotEmpty()) PickerLabel("SAVE STATES")
                for (place in places) {
                    val from = RommStates.NAME.find(place.fileName)?.let { "From your ${it.groupValues[1]}" } ?: place.emulator?.let { "From the web player ($it)" }
                    SaveRow(place.fileName, listOfNotNull(when_(place.updatedAt), from, size(place.size)).joinToString("   ·   ")) { onPick(null, place) }
                }
            }
            Text(
                if (saves.isEmpty() && places.isEmpty()) "Nothing in RomM for this game yet. Your saves upload after you play." else "The save on this PC goes to RomM before another replaces it, so nothing is lost.",
                color = Look.Quiet,
                fontSize = 14.sp,
            )
        }
    }
}

@Composable
private fun PickerLabel(text: String) = Text(text, Modifier.padding(top = 8.dp), color = Look.Quiet, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)

/** One of [choices] (how it's kept, its name, what it's for). */
@Composable
private fun Picker(title: String, choices: List<Triple<String, String, String>>, about: String, current: String, onClose: () -> Unit, onPick: (String) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val chosen = choices.firstOrNull { it.first == current } ?: choices.first()
    Shade(onClose) {
        Column(
            Modifier.width(620.dp).clip(RoundedCornerShape(18.dp)).background(Look.Panel).clickable(remember { MutableInteractionSource() }, null) {}.padding(26.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Text(title, color = Look.Words, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                for (choice in choices) {
                    val mine = choice === chosen
                    SaveRow(choice.second + (if (mine) "  ✓" else ""), choice.third, if (mine) Modifier.focusRequester(first) else Modifier) { onPick(choice.first) }
                }
            }
            Text(about, color = Look.Quiet, fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
private fun SaveRow(title: String, about: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Selectable(modifier.fillMaxWidth(), Look.Raised, onClick = onClick) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Text(title, color = Look.Words, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(about, color = Look.Quiet, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

@Composable
private fun FullPicture(state: AppState, shots: List<List<String>>, index: Int, onShow: (Int) -> Unit, onClose: () -> Unit) {
    val next = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { next.requestFocus() } }
    Shade(onClose) {
        Column(Modifier.padding(40.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Picture(state.session, shots[index], Modifier.weight(1f).fillMaxWidth(), ContentScale.Fit)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Previous") { onShow((index + shots.size - 1) % shots.size) }
                Pill("Next", Modifier.focusRequester(next)) { onShow((index + 1) % shots.size) }
                Pill("Close") { onClose() }
            }
        }
    }
}

private fun date(at: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))

private fun when_(text: String) = Activity.time(text)?.let { ago(it) } ?: text

/** RomM gives milliseconds; older entries can be in seconds. */
private fun year(time: Long) =
    Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = if (time in -99_999_999_999..99_999_999_999) time * 1000 else time }.get(Calendar.YEAR).toString()

private fun timeToBeat(info: RommRomDetail): String {
    fun hours(seconds: Int): String {
        val h = Math.round(seconds / 3600.0 * 2) / 2.0
        return if (h == Math.floor(h)) "${h.toInt()}\u00A0h" else "$h\u00A0h"
    }
    return listOfNotNull(info.hltbMain?.let { "Story\u00A0${hours(it)}" }, info.hltbExtra?.let { "Extras\u00A0${hours(it)}" }, info.hltbComplete?.let { "100%\u00A0${hours(it)}" })
        .joinToString("  ·  ").ifBlank { "Not known" }
}
