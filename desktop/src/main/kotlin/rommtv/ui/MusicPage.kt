package rommtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import rommtv.JohnnyMusic
import rommtv.MenuMusic

@Composable
fun MusicPage(state: AppState) {
    var address by remember { mutableStateOf(MenuMusic.url) }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val first = remember(hidden) { FocusRequester() }
    LaunchedEffect(hidden) { runCatching { first.requestFocus() } }

    fun work(call: () -> String) {
        if (busy) return
        busy = true
        message = "Looking in the music folder…"
        scope.launch {
            message = ask(call).getOrElse { "Couldn't read that folder: ${it.message ?: "no answer from the server"}." }
            busy = false
        }
    }
    Column(Modifier.fillMaxSize().background(Look.Ground).padding(horizontal = 48.dp, vertical = 40.dp), Arrangement.spacedBy(16.dp)) {
        Text(if (hidden) "Johnny Music" else "Menu music", color = Look.Words, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text(
            if (hidden) "Shuffles a second folder instead of a game's own sound. While you play, open the panel (Ctrl + Alt + G, or hold Select + Y) to turn it on."
            else "Shuffles every song in your music folder while you're in the menus. It fades out when a game starts.",
            Modifier.width(860.dp), color = Look.Quiet, fontSize = 16.sp, lineHeight = 23.sp,
        )
        Field(address, "Music folder's address, like https://music.example.com/music/", Modifier.width(620.dp).focusRequester(first)) { address = it }
        Field(password, if (!hidden && MenuMusic.isSet) "Password (leave empty to keep the saved one)" else "Password", Modifier.width(620.dp), secret = true) { password = it }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (busy) "Checking…" else "Test and save", color = Look.Green) {
                if (hidden) {
                    work {
                        JohnnyMusic.unlock(address, password)
                        "Johnny Music is on. Open the panel while you play to use it."
                    }
                } else if (address.trim().equals("johnny", true)) {
                    // The way in
                    address = JohnnyMusic.suggested()
                    password = ""
                    message = ""
                    hidden = true
                } else {
                    val kept = password.ifEmpty { MenuMusic.password }
                    work { MenuMusic.save(address, kept) }
                }
            }
            if (hidden) {
                if (JohnnyMusic.unlocked) {
                    Pill("Turn off and hide") {
                        JohnnyMusic.lock()
                        message = "Johnny Music is off and hidden again."
                    }
                }
            } else if (MenuMusic.isSet) {
                Pill("Music: ${if (MenuMusic.on) "On" else "Off"}") { MenuMusic.switch(!MenuMusic.on) }
                Pill("Volume: ${MenuMusic.VOLUMES[MenuMusic.volume].first}") { MenuMusic.louder() }
                Pill("Skip song") { MenuMusic.skip() }
                Pill("Forget this folder") {
                    MenuMusic.forget()
                    address = ""
                    message = "Forgotten."
                }
            }
            Pill("Back") { state.back() }
        }
        if (message.isNotBlank()) Text(message, color = Look.Lime, fontSize = 16.sp)
        MenuMusic.playing?.let { if (!hidden) Text("♪ $it", color = Look.Quiet, fontSize = 16.sp) }
        Text("The password is kept encrypted on this PC.", color = Look.Quiet, fontSize = 14.sp)
    }
}
