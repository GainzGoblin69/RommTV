package rommtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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

/** A button for mouse, keyboard and controller: the lime outline shows which one is selected. */
@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Look.Raised,
    textColor: Color = Look.Words,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .clip(shape)
            .background(color)
            .border(3.dp, if (focused) Look.Lime else Color.Transparent, shape)
            .clickable(source, null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (enabled) textColor else Look.Quiet,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
