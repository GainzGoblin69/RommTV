package rommtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import rommtv.Sounds

/** RomM TV's colors, as on Android. */
object Look {
    val Ground = Color(0xFF0D1117)
    val Panel = Color(0xFF161C26)
    val Raised = Color(0xFF1E2633)
    val Line = Color(0xFF2A3444)
    val Words = Color(0xFFEEF2F6)
    val Quiet = Color(0xFFA7B2C2)
    val Lime = Color(0xFF8FDC4E)
    val Green = Color(0xFF107C10)
    val Danger = Color(0xFFC62828)
}

/** Pages whose top can't be selected: pressing up with nothing left to go to scrolls there. */
object PageTop {
    private val pages = mutableListOf<suspend () -> Unit>()

    suspend fun go() = pages.lastOrNull()?.invoke()

    @Composable
    fun On(up: suspend () -> Unit) =
        androidx.compose.runtime.DisposableEffect(Unit) {
            pages += up
            onDispose { pages -= up }
        }
}

/** A button for mouse, keyboard and controller: the lime outline shows which one is selected. */
@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Look.Raised,
    textColor: Color = Look.Words,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = Selectable(modifier, color, enabled = enabled, onClick = onClick) {
    Text(
        text,
        Modifier.padding(horizontal = 20.dp, vertical = 11.dp).align(Alignment.Center),
        color = if (enabled) textColor else Look.Quiet,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Anything you can select: a tile, a card, a button. */
@Composable
fun Selectable(
    modifier: Modifier = Modifier,
    color: Color = Look.Panel,
    line: Color = Color.Transparent,
    enabled: Boolean = true,
    onFocus: () -> Unit = {},
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val hovered by source.collectIsHoveredAsState()
    LaunchedEffect(focused) {
        if (focused) {
            Sounds.moved()
            onFocus()
        }
    }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .clip(shape)
            .background(color)
            .clickable(source, null, enabled = enabled, onClick = onClick)
            .drawWithContent {
                // Over the picture, so a cover never hides the outline
                drawContent()
                val edge = if (focused) Look.Lime else if (hovered) Look.Quiet else line
                val width = (if (focused) 3.dp else 1.5.dp).toPx()
                drawRoundRect(edge, Offset(width / 2, width / 2), Size(size.width - width, size.height - width), CornerRadius(12.dp.toPx() - width / 2), Stroke(width))
            },
        content = content,
    )
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = Look.Quiet, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
