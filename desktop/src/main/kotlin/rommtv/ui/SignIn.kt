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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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

@Composable
fun SignIn(state: AppState) {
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
fun Field(value: String, hint: String, modifier: Modifier, secret: Boolean = false, onChange: (String) -> Unit) {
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
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        )
    }
}

@Composable
fun SaveChoice(state: AppState) {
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
