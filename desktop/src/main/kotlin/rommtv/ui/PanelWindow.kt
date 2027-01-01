package rommtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.swordfish.lemuroid.lib.romm.Contracts
import com.swordfish.lemuroid.lib.romm.GuideFinder
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommRom
import kotlinx.coroutines.delay
import rommtv.Front
import rommtv.GamePause
import rommtv.Gamepad
import rommtv.Guide
import rommtv.JohnnyMusic
import rommtv.Players
import rommtv.RaAccount
import rommtv.Sounds
import java.awt.Rectangle
import kotlin.concurrent.thread

/** The panel over a game (or over a game's page): its guide, its contract, and Johnny Music. */
class Panel(val rom: RommRom, val playing: Boolean, val screen: Front.Screen, val guide: Guide) {
    /** Beside the panel, in real pixels. */
    val guideArea: Rectangle
        get() = screen.real.let { Rectangle(it.x, it.y, it.width - (WIDTH * screen.scale).toInt(), it.height) }

    /** The button that's selected, for the build's own test. */
    @Volatile
    var selected = ""

    companion object {
        const val WIDTH = 400
    }
}

@Composable
fun PanelWindow(state: AppState, panel: Panel) {
    val at = panel.screen.bounds
    Window(
        onCloseRequest = { state.closePanel() },
        state = rememberWindowState(position = WindowPosition((at.x + at.width - Panel.WIDTH).dp, at.y.dp), width = Panel.WIDTH.dp, height = at.height.dp),
        title = "RomM TV panel",
        undecorated = true,
        resizable = false,
        alwaysOnTop = true,
    ) {
        LaunchedEffect(Unit) {
            thread(isDaemon = true) {
                Front.panel = window
                Front.raise(window)
                // Only then: a game that stands still can't hand over to another window
                if (panel.playing) javax.swing.SwingUtilities.invokeLater { if (state.panel === panel) GamePause.hold() }
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(LocalPanel provides panel) { PanelContent(state, panel) }
    }
}

@Composable
fun PanelContent(state: AppState, panel: Panel) {
    val focus = LocalFocusManager.current
    val first = remember { FocusRequester() }
    val guide = panel.guide
    LaunchedEffect(guide.isShown, guide.choices.isEmpty()) {
        delay(150)
        runCatching { first.requestFocus() }
    }
    // Another window was in front for a while (the guide's, say): something has to be selected again
    var inside by remember { mutableStateOf(false) }
    val front = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(front) {
        if (!front) return@LaunchedEffect
        delay(80)
        if (!inside) runCatching { first.requestFocus() }
    }
    // The right stick scrolls the guide
    LaunchedEffect(Unit) {
        while (true) {
            val push = Gamepad.rightStick
            if (guide.isShown && push != 0f) guide.scroll((-push * 60).toInt())
            delay(40)
        }
    }
    val account = RaAccount.current
    val key = account?.webKey
    var contract by remember { mutableStateOf<Contracts.Contract?>(null) }
    var standings by remember { mutableStateOf<List<Contracts.Standing>?>(null) }
    LaunchedEffect(Unit) {
        if (account == null || key == null) return@LaunchedEffect
        contract = ask { Contracts.forGame(panel.rom.id, account.username) }.getOrNull()
        val ra = ask { state.client.romDetail(panel.rom.id).raId }.getOrNull()
        while (true) {
            if (ra != null) ask { RaWeb.profile(key, account.username) }.onSuccess { if (it.lastGameId == ra) guide.places = GuideFinder.locationsIn(it.richPresence) }
            contract?.takeIf { it.started }?.let { c -> ask { Contracts.standings(key, c) }.onSuccess { standings = it } }
            delay(45_000)
        }
    }
    Column(
        Modifier.fillMaxSize().background(Look.Ground).border(1.dp, Look.Line).onFocusChanged { inside = it.hasFocus }.onPreviewKeyEvent { e ->
            val down = e.type == KeyEventType.KeyDown
            val way =
                when (e.key) {
                    Key.DirectionUp -> FocusDirection.Previous
                    Key.DirectionDown -> FocusDirection.Next
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    Key.PageUp, Key.PageDown -> {
                        if (down) guide.page(if (e.key == Key.PageUp) -1 else 1)
                        return@onPreviewKeyEvent true
                    }
                    Key.Escape -> {
                        if (down) {
                            Sounds.back()
                            if (guide.choices.isNotEmpty()) guide.keep() else state.closePanel()
                        }
                        return@onPreviewKeyEvent true
                    }
                    else -> return@onPreviewKeyEvent false
                }
            if (down) {
                Sounds.navigated()
                focus.moveFocus(way)
            }
            true
        }.verticalScroll(rememberScrollState()).padding(20.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        Text(panel.rom.title, color = Look.Words, fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (panel.playing) Text("Paused while this is open", color = Look.Quiet, fontSize = 14.sp)
        val choosing = guide.choices.isNotEmpty()
        Wide(if (panel.playing) "Back to the game" else "Close", if (guide.isShown || choosing) Modifier else Modifier.focusRequester(first), Look.Green) { state.closePanel() }

        Part("GAME GUIDE") {
            if (guide.status.isNotBlank()) Text(guide.status, color = Look.Lime, fontSize = 14.sp, lineHeight = 19.sp)
            if (choosing) {
                guide.choices.forEachIndexed { i, (name, address) -> Wide(name, if (i == 0) Modifier.focusRequester(first) else Modifier) { guide.choose(address) } }
                Wide(if (guide.isGuide) "Keep the one I had" else "None of these") { guide.keep() }
            } else if (!guide.isShown) {
                Wide("Open the guide") { guide.open(panel.guideArea) }
            } else {
                Wide("Go to where I am in the game", Modifier.focusRequester(first)) { guide.jump() }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Wide("Page up", Modifier.weight(1f)) { guide.page(-1) }
                    Wide("Page down", Modifier.weight(1f)) { guide.page(1) }
                }
                var words by remember { mutableStateOf("") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Field(words, "Find in the guide", Modifier.weight(1f)) { words = it }
                    Pill("Find") { if (words.isNotBlank()) guide.find(words.trim()) }
                }
                Wide("To the top") { guide.top() }
                Wide("Choose another guide") { guide.others() }
                Wide("Close the guide") { guide.close() }
                Text("Right stick or mouse wheel scrolls, LB and RB turn the page.", color = Look.Quiet, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
        val pads = Players.pads
        if (pads.size > 1) {
            Part("PLAYERS") {
                pads.forEachIndexed { i, pad ->
                    androidx.compose.runtime.key(pad.key) {
                        val number = Players.number(pad)
                        val color = number?.let { playerColor(it) } ?: Look.Quiet
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            PadIcon(pad.kind, color, 40.dp)
                            Column(Modifier.weight(1f)) {
                                Text(number?.let { "Player $it" } ?: "Off", color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Text(pad.name, color = Look.Words, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (i > 0) Pill("▲") { Players.move(pad, -1) }
                        }
                    }
                }
                if (panel.playing && consoleOf(panel.rom)?.isSwitch == true) Text("A Switch game uses a new order the next time it starts.", color = Look.Quiet, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
        contract?.let { c ->
            Part("CONTRACT", true) {
                Text(Contracts.versus(c, account?.username), color = Look.Words, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("${Contracts.timeLeft(c)}  ·  Payout: ${c.reward.ifBlank { "Bragging rights" }}", color = Gold.Bright, fontSize = 14.sp, lineHeight = 19.sp)
                for (s in standings.orEmpty()) {
                    Row {
                        Text(if (s.user.equals(account?.username, true)) "You" else s.user, Modifier.weight(1f), color = Look.Words, fontSize = 15.sp, maxLines = 1)
                        Text("${s.score} / ${s.total} ${s.unit}", color = Look.Quiet, fontSize = 14.sp)
                    }
                }
            }
        }
        if (JohnnyMusic.unlocked && panel.playing) {
            Part("JOHNNY MUSIC") {
                Wide(if (JohnnyMusic.on) "Turn off, and the game's sound on" else "Play instead of the game's sound") { JohnnyMusic.switch(!JohnnyMusic.on) }
                if (JohnnyMusic.on) {
                    Text(JohnnyMusic.playing ?: "Finding a song…", color = Look.Lime, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Wide("Next song") { JohnnyMusic.skip() }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Part(title: String, gold: Boolean = false, content: @Composable ColumnScope.() -> Unit) =
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (gold) Gold.Ink else Look.Panel).border(1.dp, if (gold) Gold.Deep else Look.Line, RoundedCornerShape(14.dp)).padding(14.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Text(title, color = if (gold) Gold.Bright else Look.Quiet, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
        content()
    }

private val LocalPanel = androidx.compose.runtime.staticCompositionLocalOf<Panel?> { null }

@Composable
private fun Wide(text: String, modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = Look.Raised, onClick: () -> Unit) {
    val panel = LocalPanel.current
    Pill(text, modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) panel?.selected = text }, color, onClick = onClick)
}
