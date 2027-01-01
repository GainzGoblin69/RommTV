package rommtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import rommtv.Pad
import rommtv.Players

/** In the top bar: who's connected, as the controllers they hold. */
@Composable
fun PlayerStrip(onClick: () -> Unit) {
    val playing = Players.playing
    if (playing.isEmpty()) return
    Selectable(color = Color.Transparent, onClick = onClick) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            playing.take(4).forEachIndexed { i, pad -> PlayerPad(pad, i + 1) }
            if (playing.size > 4) Text("+${playing.size - 4}", color = Look.Quiet, fontSize = 14.sp)
        }
    }
}

@Composable
private fun PlayerPad(pad: Pad, number: Int) =
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        PadIcon(pad.kind, playerColor(number), 38.dp, pad.pressed)
        Text("P$number", color = playerColor(number), fontSize = 11.sp, lineHeight = 12.sp, fontWeight = FontWeight.Black)
    }

/** Every connected controller in player order, to change who's who. Used on a page of its own, like on the phone. */
@Composable
fun PlayersPage(state: AppState) {
    val pads = Players.pads
    val first = remember { FocusRequester() }
    LaunchedEffect(pads.isEmpty()) {
        delay(60)
        runCatching { first.requestFocus() }
    }
    val scroll = rememberScrollState()
    PageTop.On { scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().background(Look.Ground).verticalScroll(scroll).padding(horizontal = 48.dp, vertical = 40.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        Text("Players", color = Look.Words, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text(
            "The controller at the top is player 1. Move one up or down to change who's who, or switch one off so games ignore it. " +
                "Not sure which is which? Press a button on it: its picture lights up.",
            Modifier.width(900.dp), color = Look.Quiet, fontSize = 16.sp, lineHeight = 23.sp,
        )
        if (pads.isEmpty()) Text("No controllers are connected.", color = Look.Words, fontSize = 18.sp)
        pads.forEachIndexed { i, pad ->
            // The selection goes with a controller as it moves
            key(pad.key) {
                val number = Players.number(pad)
                val color = number?.let { playerColor(it) } ?: Look.Quiet
                Row(
                    Modifier.width(900.dp).clip(RoundedCornerShape(14.dp)).background(Look.Panel).border(1.dp, if (pad.pressed) color else Look.Line, RoundedCornerShape(14.dp)).padding(horizontal = 20.dp, vertical = 14.dp),
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    Column(Modifier.alpha(if (pad.on) 1f else 0.4f)) { PadIcon(pad.kind, color, 76.dp, pad.pressed) }
                    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                        Text(pad.name, color = if (pad.on) Look.Words else Look.Quiet, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when {
                                number == null -> "Off: games ignore it"
                                number > 4 -> "Player $number, in Switch games only"
                                else -> "Player $number"
                            },
                            color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    Pill("▲ Up", Modifier.alpha(if (i > 0) 1f else 0.35f)) { Players.move(pad, -1) }
                    Pill("▼ Down", Modifier.alpha(if (i < pads.lastIndex) 1f else 0.35f)) { Players.move(pad, 1) }
                    Pill(if (pad.on) "On" else "Off", if (i == 0) Modifier.focusRequester(first) else Modifier, if (pad.on) Look.Green else Look.Raised) { Players.switch(pad) }
                }
            }
        }
        Text("The order is remembered, and works in every emulator.", color = Look.Quiet, fontSize = 15.sp)
        Pill("Done", if (pads.isEmpty()) Modifier.focusRequester(first) else Modifier) { state.back() }
    }
}
