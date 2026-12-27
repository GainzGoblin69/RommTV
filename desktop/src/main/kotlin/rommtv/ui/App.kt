package rommtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommDeviceCode
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommSession
import com.swordfish.lemuroid.lib.romm.RommTokenPoll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import rommtv.Console
import rommtv.Consoles
import rommtv.GameFiles
import rommtv.Library
import rommtv.Player
import rommtv.RetroArch
import rommtv.Sync
import rommtv.Version
import timber.log.Timber
import java.awt.Desktop
import java.net.URI

/** What the screens show. Kept outside them so a game going on isn't lost when you look at another page. */
class AppState(val scope: CoroutineScope, val session: RommSession = RommSession()) {
    val client = RommClient(session)
    val files = GameFiles(client)
    private val library = Library(client)
    private val player = Player(client, files, RetroArch(), Sync(session, client))

    var signedIn by mutableStateOf(session.isSignedIn)
    var roms by mutableStateOf(emptyList<RommRom>())
    var note by mutableStateOf("")
    var open by mutableStateOf<RommRom?>(null)
    var console by mutableStateOf<Console?>(null)
    var search by mutableStateOf("")

    /** The game being played or prepared, and what it's doing. */
    var busyWith by mutableStateOf<Int?>(null)
    var step by mutableStateOf("")
    var progress by mutableStateOf<Float?>(null)
    var results by mutableStateOf(emptyMap<Int, String>())
    var conflict by mutableStateOf<CompletableDeferred<Boolean?>?>(null)

    fun load() {
        scope.launch {
            roms = withContext(Dispatchers.IO) { library.saved() }
            refresh()
            while (true) {
                if (busyWith == null) withContext(Dispatchers.IO) { runCatching { player.retryPending(roms) } }
                delay(5 * 60_000)
            }
        }
    }

    suspend fun refresh() {
        note = if (roms.isEmpty()) "Getting your games…" else "Checking for new games…"
        runCatching {
            withContext(Dispatchers.IO) {
                library.refresh { done, total -> if (roms.isEmpty()) note = "Getting your games: $done of $total" }
            }
        }.onSuccess {
            roms = it
            note = ""
        }.onFailure {
            Timber.w(it, "Couldn't refresh the library")
            note = "Couldn't reach RomM: ${it.message}"
        }
    }

    fun play(rom: RommRom) {
        val console = Consoles.find(rom.platformSlug, rom.platformFsSlug) ?: return
        if (busyWith != null) return
        busyWith = rom.id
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
                        )
                    }.getOrElse {
                        Timber.e(it, "Couldn't play ${rom.title}")
                        it.message ?: "Something went wrong (${it.javaClass.simpleName})."
                    }
                }
            results = results + (rom.id to result)
            busyWith = null
        }
    }

    fun signOut() {
        session.signOut()
        library.forget()
        roms = emptyList()
        open = null
        signedIn = false
    }
}

@Composable
fun App(state: AppState) {
    val focus = LocalFocusManager.current
    Box(
        Modifier.fillMaxSize().background(Look.Ground).onPreviewKeyEvent { e ->
            // Arrow keys (and a controller's stick, see Gamepad) move between buttons
            val direction =
                when (e.key) {
                    Key.DirectionUp -> FocusDirection.Up
                    Key.DirectionDown -> FocusDirection.Down
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    Key.Escape -> {
                        if (e.type == KeyEventType.KeyDown) {
                            state.conflict?.complete(null) ?: run { state.open = null }
                        }
                        return@onPreviewKeyEvent true
                    }
                    else -> return@onPreviewKeyEvent false
                }
            if (e.type == KeyEventType.KeyDown && !focus.moveFocus(direction)) focus.moveFocus(FocusDirection.Next)
            true
        },
    ) {
        val open = state.open
        when {
            !state.signedIn -> SignIn(state)
            open != null -> GamePage(state, open)
            else -> LibraryPage(state)
        }
        if (state.conflict != null) SaveChoice(state)
    }
}

@Composable
private fun SignIn(state: AppState) {
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(state.session.serverUrl) }
    var code by remember { mutableStateOf<RommDeviceCode?>(null) }
    var message by remember { mutableStateOf("") }

    fun start() =
        scope.launch {
            message = "Connecting…"
            code = null
            val started =
                withContext(Dispatchers.IO) {
                    runCatching { state.client.startDeviceLogin(server, state.session.clientIdentifier, Sync.deviceName(), Version.name) }
                }.getOrElse {
                    message = "Couldn't reach that server: ${it.message}"
                    return@launch
                }
            code = started
            message = ""
            runCatching { Desktop.getDesktop().browse(URI(started.verificationUrlComplete)) }
            var wait = started.intervalSeconds
            val end = System.currentTimeMillis() + started.expiresInSeconds * 1000L
            while (System.currentTimeMillis() < end) {
                delay(wait * 1000L)
                val poll = withContext(Dispatchers.IO) { runCatching { state.client.pollDeviceLogin(server, started.deviceCode) } }
                when (val answer = poll.getOrNull()) {
                    is RommTokenPoll.Approved -> {
                        withContext(Dispatchers.IO) { state.session.signIn(server, answer.token, answer.deviceId) }
                        state.signedIn = true
                        state.load()
                        return@launch
                    }
                    RommTokenPoll.Denied -> {
                        code = null
                        message = "That sign-in was declined in RomM."
                        return@launch
                    }
                    RommTokenPoll.Expired -> break
                    RommTokenPoll.SlowDown -> wait += 5
                    else -> Unit
                }
            }
            code = null
            message = "That code ran out. Try again."
        }

    Column(Modifier.fillMaxSize().padding(48.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("RomM TV", color = Look.Words, fontSize = 44.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("for Windows", color = Look.Lime, fontSize = 20.sp)
        Spacer(Modifier.height(36.dp))
        val now = code
        if (now == null) {
            Text("Your RomM server's address", color = Look.Quiet, fontSize = 16.sp)
            Spacer(Modifier.height(10.dp))
            Field(server, "https://romm.example.com", Modifier.width(520.dp)) { server = it }
            Spacer(Modifier.height(18.dp))
            Pill("Sign in", color = Look.Green, enabled = server.isNotBlank()) { start() }
        } else {
            Text("Approve this PC in your browser", color = Look.Words, fontSize = 22.sp)
            Spacer(Modifier.height(10.dp))
            Text(now.userCode, color = Look.Lime, fontSize = 48.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text("If no page opened, go to ${now.verificationUrl}", color = Look.Quiet, fontSize = 15.sp, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(18.dp))
        Text(message, color = Look.Quiet, fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Field(value: String, hint: String, modifier: Modifier, onChange: (String) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier.clip(shape).background(Look.Panel).border(2.dp, if (focused) Look.Lime else Look.Line, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (value.isEmpty()) Text(hint, color = Look.Quiet, fontSize = 17.sp)
        BasicTextField(
            value,
            onChange,
            Modifier.fillMaxWidth(),
            textStyle = TextStyle(color = Look.Words, fontSize = 17.sp),
            singleLine = true,
            cursorBrush = SolidColor(Look.Lime),
            interactionSource = source,
        )
    }
}

@Composable
private fun LibraryPage(state: AppState) {
    val consoles = remember(state.roms) { state.roms.mapNotNull { Consoles.find(it.platformSlug, it.platformFsSlug) }.toSet() }
    val shown =
        remember(state.roms, state.console, state.search) {
            state.roms.filter {
                (state.console == null || Consoles.find(it.platformSlug, it.platformFsSlug) === state.console) &&
                    (state.search.isBlank() || it.title.contains(state.search.trim(), ignoreCase = true))
            }
        }
    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 22.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("RomM TV", color = Look.Words, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(24.dp))
            Field(state.search, "Search your games", Modifier.width(340.dp)) { state.search = it }
            Spacer(Modifier.width(20.dp))
            Text(state.note.ifBlank { "${shown.size} games" }, Modifier.weight(1f), color = Look.Quiet, fontSize = 15.sp, maxLines = 1)
            Pill("Refresh") { state.scope.launch { state.refresh() } }
            Spacer(Modifier.width(10.dp))
            Pill("Sign out") { state.signOut() }
        }
        Spacer(Modifier.height(16.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Chip("All", state.console == null) { state.console = null } }
            items(Consoles.all.filter { it in consoles }) { c -> Chip(c.name, state.console === c) { state.console = c } }
        }
        Spacer(Modifier.height(16.dp))
        LazyVerticalGrid(
            GridCells.Adaptive(150.dp),
            Modifier.fillMaxSize(),
            state = rememberLazyGridState(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(shown, key = { it.id }) { rom -> Tile(state, rom) }
        }
    }
}

@Composable
private fun Chip(text: String, on: Boolean, onClick: () -> Unit) =
    Pill(text, color = if (on) Look.Lime else Look.Raised, textColor = if (on) Look.Ground else Look.Words, onClick = onClick)

@Composable
private fun Tile(state: AppState, rom: RommRom) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.clickable(source, null) { state.open = rom }) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.75f).clip(shape).background(Look.Panel)
                .border(3.dp, if (focused) Look.Lime else Look.Line, shape),
            contentAlignment = Alignment.Center,
        ) {
            Text(rom.title, Modifier.padding(12.dp), color = Look.Quiet, fontSize = 15.sp, textAlign = TextAlign.Center)
            Cover(state.session, state.client.coverUrl(rom), Modifier.fillMaxSize().padding(3.dp).clip(shape))
        }
        Spacer(Modifier.height(6.dp))
        Text(rom.title, color = if (focused) Look.Lime else Look.Words, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GamePage(state: AppState, rom: RommRom) {
    val play = remember { FocusRequester() }
    val console = Consoles.find(rom.platformSlug, rom.platformFsSlug)
    var installed by remember { mutableStateOf(false) }
    var summary by remember(rom.id) { mutableStateOf("") }
    val busy = state.busyWith == rom.id
    LaunchedEffect(rom.id) {
        runCatching { play.requestFocus() }
        withContext(Dispatchers.IO) { runCatching { state.client.romDetail(rom.id).summary.orEmpty() } }.onSuccess { summary = it }
    }
    LaunchedEffect(rom.id, state.busyWith) { installed = withContext(Dispatchers.IO) { state.files.isInstalled(rom.id) } }
    Row(Modifier.fillMaxSize().padding(48.dp)) {
        Box(Modifier.width(300.dp).aspectRatio(0.75f).clip(RoundedCornerShape(16.dp)).background(Look.Panel)) {
            Cover(state.session, state.client.coverUrl(rom), Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(44.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text(console?.name.orEmpty().uppercase(), color = Look.Lime, fontSize = 15.sp, letterSpacing = 2.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(rom.title, color = Look.Words, fontSize = 38.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            Text(summary, color = Look.Quiet, fontSize = 17.sp, lineHeight = 25.sp, maxLines = 8, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Pill(if (busy) "Please wait…" else "Play", Modifier.focusRequester(play), Look.Green, enabled = state.busyWith == null) { state.play(rom) }
                if (installed && !busy) {
                    Pill("Remove from this PC") {
                        state.scope.launch {
                            withContext(Dispatchers.IO) { state.files.remove(rom.id) }
                            installed = false
                        }
                    }
                }
                Pill("Back") { state.open = null }
            }
            Spacer(Modifier.height(20.dp))
            if (busy) {
                val progress = state.progress
                Text(state.step + (progress?.let { "  ${(it * 100).toInt()}%" } ?: "…"), color = Look.Words, fontSize = 17.sp)
                Spacer(Modifier.height(10.dp))
                if (progress != null) {
                    LinearProgressIndicator({ progress }, Modifier.width(420.dp), color = Look.Lime, trackColor = Look.Line)
                }
            } else {
                Text(
                    state.results[rom.id] ?: if (installed) "Ready to play." else "Downloads when you play: ${size(rom.size)}.",
                    color = Look.Lime,
                    fontSize = 17.sp,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    "To quit a game: Esc, or Start + Select on a controller. Save inside the game first.",
                    color = Look.Quiet,
                    fontSize = 15.sp,
                )
            }
        }
    }
}

private fun size(bytes: Long) =
    when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
        bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
        else -> "${(bytes / 1000).coerceAtLeast(1)} KB"
    }

@Composable
private fun SaveChoice(state: AppState) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)).clickable(remember { MutableInteractionSource() }, null) {}, Alignment.Center) {
        Column(Modifier.width(640.dp).clip(RoundedCornerShape(18.dp)).background(Look.Panel).padding(32.dp)) {
            Text("Which save do you want?", color = Look.Words, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text(
                "This game was saved both on this PC and on another device since they last matched. Whichever you leave is kept as an older version.",
                color = Look.Quiet,
                fontSize = 17.sp,
                lineHeight = 25.sp,
            )
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Pill("The other device's", Modifier.focusRequester(first), Look.Green) { state.conflict?.complete(true) }
                Pill("This PC's") { state.conflict?.complete(false) }
                Pill("Cancel") { state.conflict?.complete(null) }
            }
        }
    }
}
