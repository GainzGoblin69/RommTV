package rommtv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommSession
import com.swordfish.lemuroid.app.tv.romm.HolidayBackground
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rommtv.Gamepad
import rommtv.RaAccount
import rommtv.Settings
import rommtv.Sounds
import rommtv.Version
import javax.imageio.ImageIO

@Composable
fun App(state: AppState) {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    // The current tab's own button: always there, so there's always somewhere to go on from
    val tabButton = remember { FocusRequester() }
    var selected by remember { mutableStateOf(false) }
    if (state.signedIn) {
        LaunchedEffect(state.tab, state.console?.name, state.open == null, state.ra == null, state.music, state.players) {
            // What was selected left with the old page. The new one may pick something itself (see returnHere)
            delay(120)
            if (!selected && state.open == null && state.ra == null && !state.music && !state.players && state.conflict == null) {
                state.returning = null
                runCatching { tabButton.requestFocus() }
            }
        }
    }
    Box(
        Modifier.fillMaxSize().background(Look.Ground).onFocusChanged { selected = it.hasFocus }.onPreviewKeyEvent { e ->
            // Arrow keys (and a controller's stick, see Gamepad) move between buttons
            val down = e.type == KeyEventType.KeyDown
            val direction =
                when (e.key) {
                    Key.DirectionUp -> FocusDirection.Up
                    Key.DirectionDown -> FocusDirection.Down
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    Key.Escape -> {
                        if (down) {
                            Sounds.back()
                            state.back()
                        }
                        return@onPreviewKeyEvent true
                    }
                    Key.Enter, Key.NumPadEnter -> {
                        if (down) Sounds.select()
                        return@onPreviewKeyEvent false
                    }
                    Key.F11 -> {
                        if (down) Settings.fullScreen = !Settings.fullScreen
                        return@onPreviewKeyEvent true
                    }
                    // A controller's shoulder buttons switch tabs
                    Key.PageUp, Key.PageDown -> {
                        if (down && state.signedIn && state.conflict == null) {
                            Sounds.select()
                            val tabs = Tab.entries
                            state.go(tabs[(state.tab.ordinal + (if (e.key == Key.PageDown) 1 else tabs.size - 1)) % tabs.size])
                        }
                        return@onPreviewKeyEvent true
                    }
                    else -> return@onPreviewKeyEvent false
                }
            if (down) {
                Sounds.navigated()
                // Nothing selected, for whatever reason: start from the tab's button
                if (!selected && state.signedIn && state.open == null && state.ra == null && state.conflict == null) runCatching { tabButton.requestFocus() }
                if (!focus.moveFocus(direction)) {
                    if (direction == FocusDirection.Down) focus.moveFocus(FocusDirection.Next)
                    if (direction == FocusDirection.Up) scope.launch { PageTop.go() }
                }
            }
            true
        },
    ) {
        if (!state.signedIn) {
            SignIn(state)
        } else {
            val open = state.open
            // Remembers where each page was scrolled to while you look at a game
            val places = rememberSaveableStateHolder()
            val ra = state.ra
            if (ra != null) {
                RaPage(state, ra)
            } else if (state.players) {
                PlayersPage(state)
            } else if (state.music) {
                MusicPage(state)
            } else if (open != null) {
                GamePage(state, open)
            } else {
                Backdrop(state, state.backdrop ?: state.lists.recent.firstNotNullOfOrNull { state.rom(it.romId) })
                Column(Modifier.fillMaxSize()) {
                    TopBar(state, tabButton)
                    val console = state.console
                    Box(Modifier.weight(1f)) {
                        places.SaveableStateProvider(console?.name ?: state.tab.name) { when {
                            console != null -> LibraryPage(state, console)
                            state.tab == Tab.HOME -> HomePage(state)
                            state.tab == Tab.PLATFORMS -> PlatformsPage(state)
                            state.tab == Tab.INSTALLED -> InstalledPage(state)
                            state.tab == Tab.SETTINGS -> SettingsPage(state)
                            else -> SearchPage(state)
                        } }
                    }
                }
            }
            if (Gamepad.connected) Hints(Modifier.align(Alignment.BottomEnd).padding(18.dp), onGame = open != null || ra != null || state.music || state.players)
            state.news?.let { news ->
                Selectable(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp).width(620.dp), Gold.Ink, Gold.Deep, onClick = { state.openNews(news) }) {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(3.dp)) {
                        Text(news.title, color = Gold.Bright, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(news.text, color = Look.Words, fontSize = 15.sp, lineHeight = 20.sp)
                    }
                }
            }
        }
        if (state.conflict != null) SaveChoice(state)
    }
}

/** The selected game's picture behind the menus: soft and dark, so everything on it stays easy to read. */
@Composable
private fun Backdrop(state: AppState, rom: RommRom?) {
    var shown by remember { mutableStateOf(rom) }
    LaunchedEffect(rom?.id) {
        // A short pause, so moving past games doesn't make it flicker
        if (shown != null) delay(450)
        shown = rom
    }
    SoftPicture(state.session, listOfNotNull(shown?.let { state.client.coverUrl(it) }))
}

@Composable
fun SoftPicture(session: RommSession, urls: List<String>) {
    Box(Modifier.fillMaxSize()) {
        Crossfade(urls, animationSpec = tween(900)) { now ->
            if (now.isNotEmpty()) Picture(session, now, Modifier.fillMaxSize().blur(28.dp), alpha = 0.5f)
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Look.Ground.copy(alpha = 0.55f), Look.Ground.copy(alpha = 0.92f)))))
        // Nothing moves while a game or another window is in front
        HolidayBackground(moving = LocalWindowInfo.current.isWindowFocused)
    }
}

@Composable
private fun TopBar(state: AppState, button: FocusRequester) {
    // Straight away when you change tabs. Not on the way back from a game or into a platform: those have their own place
    LaunchedEffect(state.tab) { if (state.returning == null && state.console == null) runCatching { button.requestFocus() } }
    val icon = remember { BitmapPainter(ImageIO.read(Version::class.java.getResource("/icon.png")).toComposeImageBitmap()) }
    Row(
        Modifier.fillMaxWidth().padding(start = 40.dp, end = 40.dp, top = 18.dp, bottom = 10.dp),
        Arrangement.spacedBy(6.dp),
        Alignment.CenterVertically,
    ) {
        // Signed in to RetroAchievements it's yours, like on the phone
        val account = RaAccount.current
        if (account != null) {
            Selectable(color = Color.Transparent, onClick = { state.openRa() }) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
                    Badge(state, "${RaWeb.MEDIA}/UserPic/${account.username}.png", 34)
                    Column {
                        Text(account.username, color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
                        if (state.gayGuy) GayGuyTag()
                    }
                    if (state.invites > 0) {
                        Text("${state.invites}", Modifier.clip(CircleShape).background(Gold.Bright).padding(horizontal = 8.dp, vertical = 2.dp), color = Gold.Ink, fontSize = 13.sp, fontWeight = FontWeight.Black)
                    }
                }
            }
        } else {
            Image(icon, null, Modifier.size(34.dp))
            Text("RomM TV", color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        }
        Spacer(Modifier.width(14.dp))
        if (Gamepad.connected) PadButton("LB")
        for (tab in Tab.entries) {
            val on = state.tab == tab
            Pill(
                tab.label,
                if (on) Modifier.focusRequester(button) else Modifier,
                if (on) Look.Lime else Color.Transparent,
                if (on) Look.Ground else Look.Quiet,
            ) { state.go(tab) }
        }
        if (Gamepad.connected) PadButton("RB")
        Text(
            state.updating.ifBlank { state.note },
            Modifier.weight(1f).padding(horizontal = 12.dp),
            color = Look.Lime,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (state.update != null && state.updating.isEmpty()) Pill("Update to build ${state.update}", color = Look.Green) { state.installUpdate() }
        PlayerStrip { state.players = true }
    }
}

/** What the controller's buttons do here. */
@Composable
private fun Hints(modifier: Modifier, onGame: Boolean) =
    Row(
        modifier.clip(CircleShape).background(Look.Ground.copy(alpha = 0.85f)).padding(horizontal = 14.dp, vertical = 7.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        PadButton("A", Color(0xFF6CC04A))
        Text("Select", color = Look.Words, fontSize = 14.sp)
        Spacer(Modifier.width(4.dp))
        PadButton("B", Color(0xFFE5484D))
        Text(if (onGame) "Back" else "Home", color = Look.Words, fontSize = 14.sp)
    }

@Composable
private fun PadButton(name: String, color: Color = Look.Quiet) =
    Box(Modifier.border(1.5.dp, color, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp)) {
        Text(name, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
