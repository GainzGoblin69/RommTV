package com.swordfish.lemuroid.app.tv.romm

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swordfish.lemuroid.lib.romm.Contracts

object ContractColors {
    val Gold = Color(0xFFE5B530)
    val GoldDeep = Color(0xFF6E5410)
    val GoldInk = Color(0xFF241A02)
}

private const val SHAME_DAYS = 30L

/**
 * Cancelling a contract after the clock started makes you a gay guy for a month (a compliment among friends).
 * True while that month lasts, from the last fetch.
 */
fun Contracts.isGayGuy(
    contracts: List<Contracts.Contract>,
    user: String?,
): Boolean {
    if (user == null) return false
    val since = System.currentTimeMillis() - SHAME_DAYS * Contracts.DAY
    return contracts.any { c ->
        c.cancelledBy.equals(user, ignoreCase = true) && c.started && c.cancelledAt >= c.start && c.cancelledAt > since
    }
}

// ---- shared pieces

/** The gold "CONTRACTED" stamp shown above a contracted game's cover. */
@Composable
fun ContractStamp(
    modifier: Modifier = Modifier,
    text: String = "CONTRACTED",
) {
    Box(
        modifier
            .rotate(-4f)
            .border(2.dp, ContractColors.Gold, RoundedCornerShape(4.dp))
            .background(ContractColors.GoldInk.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text(text, color = ContractColors.Gold, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
    }
}

/** "aka gay guy", in rainbow letters. */
@Composable
fun GayGuyTag(
    modifier: Modifier = Modifier,
    fontSize: androidx.compose.ui.unit.TextUnit = 13.sp,
) {
    Text(
        "aka gay guy",
        modifier = modifier,
        style =
            androidx.compose.ui.text.TextStyle(
                brush =
                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                        listOf(
                            Color(0xFFFF3B30),
                            Color(0xFFFF9500),
                            Color(0xFFFFCC00),
                            Color(0xFF34C759),
                            Color(0xFF0A84FF),
                            Color(0xFFAF52DE),
                        ),
                    ),
                fontSize = fontSize,
                fontWeight = FontWeight.Black,
                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
            ),
        maxLines = 1,
    )
}

/** A progress bar; gold for whoever's ahead. */
@Composable
fun ContractBar(
    fraction: Float,
    leader: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Color(0xFF1E2633))) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(10.dp)
                .clip(CircleShape)
                .background(if (leader) ContractColors.Gold else RommSignInActivity.Lime),
        )
    }
}

/** The contract's details: time frame, countdown, reward, and everyone's progress. */
@Composable
fun ContractDetails(
    contract: Contracts.Contract,
    standings: List<Contracts.Standing>?,
    me: String?,
    note: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            when {
                contract.cancelled -> "CONTRACT CANCELLED"
                contract.active -> "UNDER CONTRACT"
                contract.pending -> "WAITING FOR ANSWERS"
                contract.declinedByAll -> "CONTRACT DECLINED"
                else -> "CONTRACT FINISHED"
            },
            color = ContractColors.Gold,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
        )
        Text(
            contract.game,
            color = RommSignInActivity.TextColor,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOf(contract.platform, Contracts.versus(contract, me)).filter { it.isNotBlank() }.joinToString("  ·  "),
            color = RommSignInActivity.Quiet,
            fontSize = 14.sp,
        )

        // Time frame
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(RommSignInActivity.Panel)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("TIME FRAME", color = RommSignInActivity.Quiet, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(
                    Contracts.timeLeft(contract),
                    color = if (contract.active) ContractColors.Gold else RommSignInActivity.Quiet,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                if (contract.started) {
                    "${Contracts.dateTime(contract.start)}  →  ${Contracts.dateTime(contract.end)}"
                } else {
                    "${Contracts.durationName(contract.duration)}, starting when everyone has accepted"
                },
                color = RommSignInActivity.TextColor,
                fontSize = 14.sp,
            )
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0xFF1E2633))) {
                Box(Modifier.fillMaxWidth(Contracts.elapsed(contract)).height(4.dp).clip(CircleShape).background(ContractColors.GoldDeep))
            }
        }

        // Payout
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(ContractColors.GoldInk)
                .border(1.dp, ContractColors.GoldDeep, RoundedCornerShape(12.dp))
                .padding(12.dp),
        ) {
            Text("PAYOUT", color = ContractColors.Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(contract.reward.ifBlank { "Bragging rights" }, color = RommSignInActivity.TextColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }

        // Who's in
        if (contract.invited.isNotEmpty()) {
            Text("PLAYERS", color = RommSignInActivity.Quiet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            val name = { u: String -> if (u.equals(me, ignoreCase = true)) "You" else u }
            Text(
                (listOf("${name(contract.creator)}: made the contract") +
                    contract.invited.map { u ->
                        when (contract.answerOf(u)?.accept) {
                            true -> "${name(u)}: accepted"
                            false -> "${name(u)}: declined"
                            null -> "${name(u)}: hasn't answered yet"
                        }
                    }).joinToString("\n"),
                color = RommSignInActivity.TextColor,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
        }

        // Where everyone started
        val startingRows = (if (contract.started) contract.participants else contract.players).mapNotNull { u -> contract.startingOf(u)?.let { u to it } }
        if (startingRows.isNotEmpty()) {
            Text("STARTING PROGRESS", color = RommSignInActivity.Quiet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            if (startingRows.all { it.second.fresh }) {
                Text("Everyone started fresh.", color = RommSignInActivity.TextColor, fontSize = 14.sp)
            } else {
                startingRows.forEach { (u, p) ->
                    Text(
                        "${if (u.equals(me, ignoreCase = true)) "You" else u}: ${p.describe()}" + if (p.fresh) "" else "  ·  head start",
                        color = if (p.fresh) RommSignInActivity.TextColor else ContractColors.Gold,
                        fontSize = 14.sp,
                    )
                }
                Text(
                    "Achievements earned before the contract don't count again; only new unlocks during it do.",
                    color = RommSignInActivity.Quiet,
                    fontSize = 12.sp,
                )
            }
        }

        // Progress
        if (contract.started) {
        Text("PROGRESS", color = RommSignInActivity.Quiet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        when {
            standings == null -> Text(note ?: "Checking RetroAchievements…", color = RommSignInActivity.Quiet, fontSize = 13.sp)
            else -> {
                val leader = standings.firstOrNull()?.takeIf { it.score > 0 }
                standings.forEach { s ->
                    val isLeader = s === leader
                    val name = (if (s.user.equals(me, ignoreCase = true)) "You" else s.user) + if (s.finished) "  ·  100%" else ""
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                name + if (isLeader) (if (contract.active) "  ·  Leading" else "  ·  Winner") else "",
                                color = if (isLeader) ContractColors.Gold else RommSignInActivity.TextColor,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            Text("${s.score} / ${s.total} ${s.unit}", color = RommSignInActivity.Quiet, fontSize = 13.sp)
                        }
                        ContractBar(s.fraction, isLeader)
                        if (s.presence.isNotBlank() && contract.active) {
                            Text(s.presence, color = RommSignInActivity.Lime, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (contract.paid) {
                    Text(
                        "PAID  ·  marked by ${if (contract.paidBy.equals(me, ignoreCase = true)) "you" else contract.paidBy} on ${Contracts.dateTime(contract.paidAt)}",
                        color = RommSignInActivity.Lime,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (contract.wonEarly) {
                    Text(
                        "WON EARLY  ·  ${if (contract.wonBy.equals(me, ignoreCase = true)) "You" else contract.wonBy} finished the game on ${Contracts.dateTime(contract.wonAt)}",
                        color = ContractColors.Gold,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (contract.finished && leader != null) {
                    Text(
                        "${if (leader.user.equals(me, ignoreCase = true)) "You win" else "${leader.user} wins"}: ${contract.reward.ifBlank { "bragging rights" }}",
                        color = ContractColors.Gold,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                val unit = standings.firstOrNull()?.unit
                Text(
                    if (unit == "milestones") {
                        "Counts this game's progression and win achievements earned during the contract. " +
                            "First to 100% (achievements from before count toward that) wins on the spot."
                    } else {
                        "This game's set doesn't mark progression achievements, so it counts points earned during the contract. " +
                            "First to unlock everything (achievements from before count toward that) wins on the spot."
                    },
                    color = RommSignInActivity.Quiet,
                    fontSize = 12.sp,
                )
            }
        }
        }
    }
}
