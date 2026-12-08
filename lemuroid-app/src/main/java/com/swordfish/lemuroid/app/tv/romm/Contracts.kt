package com.swordfish.lemuroid.app.tv.romm

import android.content.Context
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
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Contracts: a challenge between friends on the same RomM server. Pick people, a game, a time frame and a reward;
 * whoever gets furthest in that game before time runs out wins the reward.
 *
 * A contract is kept on the RomM server as a public collection (holding the game), so everyone signed in sees it.
 * Its details ride in the collection's description, after a readable summary. Progress comes from
 * RetroAchievements: unlocks earned during the contract, counting the game's progression and win achievements
 * when its set has them (how far you got), or points otherwise.
 */
object Contracts {
    private const val MARKER = "[romm-tv-contract]"
    private const val FINISHED_SHOWN_DAYS = 14L

    val Gold = Color(0xFFE5B530)
    val GoldDeep = Color(0xFF6E5410)
    val GoldInk = Color(0xFF241A02)

    data class Contract(
        val collectionId: Int,
        val owner: String,
        val creator: String,
        val players: List<String>,
        val romId: Int,
        val raGameId: Int,
        val game: String,
        val platform: String,
        val cover: String?,
        val start: Long,
        val end: Long,
        val reward: String,
    ) {
        val active get() = System.currentTimeMillis() < end

        fun involves(user: String?) = user != null && players.any { it.equals(user, ignoreCase = true) }

        /** Everyone but you, for "You vs Alex and Sam". */
        fun opponents(me: String?) = players.filterNot { it.equals(me, ignoreCase = true) }
    }

    // ---- stored on RomM

    private fun parse(c: RommClient.RommCollection): Contract? {
        val at = c.description.indexOf(MARKER)
        if (at < 0) return null
        return runCatching {
            val o = JSONObject(c.description.substring(at + MARKER.length).trim())
            val players = o.getJSONArray("players")
            Contract(
                collectionId = c.id,
                owner = c.ownerUsername,
                creator = o.optString("creator"),
                players = (0 until players.length()).map { players.getString(it) },
                romId = o.getInt("romId"),
                raGameId = o.getInt("raGameId"),
                game = o.optString("game"),
                platform = o.optString("platform"),
                cover = o.optString("cover").ifBlank { null },
                start = o.getLong("start"),
                end = o.getLong("end"),
                reward = o.optString("reward"),
            )
        }.getOrNull()
    }

    private fun cacheFile(context: Context) = File(context.applicationContext.filesDir, "contracts.json")

    /** Contracts from the last time they were fetched (instant, works offline). */
    fun cached(context: Context): List<Contract> =
        runCatching {
            val a = JSONArray(cacheFile(context).readText())
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                parse(RommClient.RommCollection(o.getInt("id"), "", o.getString("d"), o.optString("o"), emptyList()))
            }
        }.getOrDefault(emptyList())

    /** Contracts on the server that are open or finished recently, newest first. Blocking. */
    fun fetch(context: Context): List<Contract> {
        val collections = RommClient(RommSession(context)).collections().filter { it.description.contains(MARKER) }
        runCatching {
            cacheFile(context).writeText(
                JSONArray().apply {
                    collections.forEach { put(JSONObject().put("id", it.id).put("d", it.description).put("o", it.ownerUsername)) }
                }.toString(),
            )
        }
        val cutoff = System.currentTimeMillis() - FINISHED_SHOWN_DAYS * 86_400_000L
        return collections.mapNotNull { parse(it) }.filter { it.end > cutoff }.sortedWith(compareBy<Contract> { !it.active }.thenByDescending { it.start })
    }

    /** The open contract you're in for this game, if any (from the last fetch). */
    fun activeFor(
        context: Context,
        romId: Int,
        me: String?,
    ): Contract? = cached(context).firstOrNull { it.romId == romId && it.active && it.involves(me) }

    class CreateException(message: String) : Exception(message)

    /** Saves a new contract on the RomM server. Blocking. */
    fun create(
        context: Context,
        creator: String,
        players: List<String>,
        romId: Int,
        raGameId: Int,
        game: String,
        platform: String,
        cover: String?,
        durationMillis: Long,
        reward: String,
    ): Contract {
        val start = System.currentTimeMillis()
        val end = start + durationMillis
        val everyone = (listOf(creator) + players).distinctBy { it.lowercase() }
        val data =
            JSONObject()
                .put("v", 1)
                .put("creator", creator)
                .put("players", JSONArray(everyone))
                .put("romId", romId)
                .put("raGameId", raGameId)
                .put("game", game)
                .put("platform", platform)
                .put("cover", cover.orEmpty())
                .put("start", start)
                .put("end", end)
                .put("reward", reward)
        val summary =
            "RomM TV contract: ${everyone.joinToString(" vs ")} in $game.\n" +
                "Runs ${dateTime(start)} to ${dateTime(end)}.\n" +
                "Reward: $reward\n\n"
        val stamp = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(start))
        val name = "Contract: ${game.take(80)} ($stamp)"
        val id =
            try {
                RommClient(RommSession(context)).createCollection(name, summary + MARKER + data.toString(), true, listOf(romId))
            } catch (e: RommException) {
                if (e.code == 403) {
                    throw CreateException(
                        "Your RomM sign-in can't save contracts yet. Sign in to RomM again (Settings, RomM server) and approve it; " +
                            "RomM TV now asks for permission to make collections, which is where contracts are kept.",
                    )
                }
                throw e
            }
        return Contract(id, "", creator, everyone, romId, raGameId, game, platform, cover, start, end, reward)
    }

    fun cancel(
        context: Context,
        contract: Contract,
    ) {
        RommClient(RommSession(context)).deleteCollection(contract.collectionId)
    }

    // ---- progress, from RetroAchievements

    class Standing(
        val user: String,
        val score: Int,
        val total: Int,
        /** "milestones" (progression and win achievements) or "points". */
        val unit: String,
        /** When they last moved forward (for breaking ties: whoever got there first). */
        val lastAt: Long?,
        /** What they're doing in the game now, when it's this game. */
        val presence: String,
    ) {
        val fraction get() = if (total > 0) score.toFloat() / total else 0f
    }

    /** Everyone's progress in the contract, leader first. Blocking; needs your RetroAchievements web API key. */
    fun standings(
        key: String,
        contract: Contract,
    ): List<Standing> =
        contract.players.map { player ->
            val game = runCatching { RaWeb.game(key, player, contract.raGameId) }.getOrNull()
            val profile = runCatching { RaWeb.profile(key, player) }.getOrNull()
            val all = game?.achievements.orEmpty()
            val milestones = all.filter { it.type == "progression" || it.type == "win_condition" }
            val useMilestones = milestones.size >= 2
            val counted = if (useMilestones) milestones else all
            val inWindow =
                counted.mapNotNull { a ->
                    RaWeb.millis(a.firstEarned)?.takeIf { it in contract.start..contract.end }?.let { a to it }
                }
            Standing(
                user = player,
                score = if (useMilestones) inWindow.size else inWindow.sumOf { it.first.points },
                total = if (useMilestones) milestones.size else all.sumOf { it.points },
                unit = if (useMilestones) "milestones" else "points",
                lastAt = inWindow.maxOfOrNull { it.second },
                presence = profile?.takeIf { it.lastGameId == contract.raGameId }?.richPresence.orEmpty(),
            )
        }.sortedWith(compareByDescending<Standing> { it.score }.thenBy { it.lastAt ?: Long.MAX_VALUE })

    // ---- words

    fun dateTime(millis: Long): String = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(millis))

    /** "2h 14m left", "3 days left", or "Ended Dec 9, 8:00 PM". */
    fun timeLeft(contract: Contract): String {
        val left = contract.end - System.currentTimeMillis()
        if (left <= 0) return "Ended ${dateTime(contract.end)}"
        val minutes = left / 60_000
        return when {
            minutes < 1 -> "Less than a minute left"
            minutes < 60 -> "${minutes}m left"
            minutes < 48 * 60 -> "${minutes / 60}h ${minutes % 60}m left"
            else -> "${minutes / (24 * 60)} days left"
        }
    }

    /** How much of the time has gone (0..1), for the countdown bar. */
    fun elapsed(contract: Contract): Float {
        val span = (contract.end - contract.start).coerceAtLeast(1)
        return ((System.currentTimeMillis() - contract.start).toFloat() / span).coerceIn(0f, 1f)
    }

    fun versus(
        contract: Contract,
        me: String?,
    ): String {
        val others = contract.opponents(me)
        return if (contract.involves(me)) "You vs ${others.joinToString(", ")}" else contract.players.joinToString(" vs ")
    }
}

// ---- shared pieces

/** The gold "CONTRACTED" stamp shown above a contracted game's cover. */
@Composable
fun ContractStamp(modifier: Modifier = Modifier) {
    Box(
        modifier
            .rotate(-4f)
            .border(2.dp, Contracts.Gold, RoundedCornerShape(4.dp))
            .background(Contracts.GoldInk.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text("CONTRACTED", color = Contracts.Gold, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
    }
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
                .background(if (leader) Contracts.Gold else RommSignInActivity.Lime),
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
            if (contract.active) "UNDER CONTRACT" else "CONTRACT FINISHED",
            color = Contracts.Gold,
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
                    color = if (contract.active) Contracts.Gold else RommSignInActivity.Quiet,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                "${Contracts.dateTime(contract.start)}  →  ${Contracts.dateTime(contract.end)}",
                color = RommSignInActivity.TextColor,
                fontSize = 14.sp,
            )
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0xFF1E2633))) {
                Box(Modifier.fillMaxWidth(Contracts.elapsed(contract)).height(4.dp).clip(CircleShape).background(Contracts.GoldDeep))
            }
        }

        // Payout
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Contracts.GoldInk)
                .border(1.dp, Contracts.GoldDeep, RoundedCornerShape(12.dp))
                .padding(12.dp),
        ) {
            Text("PAYOUT", color = Contracts.Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(contract.reward.ifBlank { "Bragging rights" }, color = RommSignInActivity.TextColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }

        // Progress
        Text("PROGRESS", color = RommSignInActivity.Quiet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        when {
            standings == null -> Text(note ?: "Checking RetroAchievements…", color = RommSignInActivity.Quiet, fontSize = 13.sp)
            else -> {
                val leader = standings.firstOrNull()?.takeIf { it.score > 0 }
                standings.forEach { s ->
                    val isLeader = s === leader
                    val name = if (s.user.equals(me, ignoreCase = true)) "You" else s.user
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                name + if (isLeader) (if (contract.active) "  ·  Leading" else "  ·  Winner") else "",
                                color = if (isLeader) Contracts.Gold else RommSignInActivity.TextColor,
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
                if (!contract.active && leader != null) {
                    Text(
                        "${if (leader.user.equals(me, ignoreCase = true)) "You win" else "${leader.user} wins"}: ${contract.reward.ifBlank { "bragging rights" }}",
                        color = Contracts.Gold,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                val unit = standings.firstOrNull()?.unit
                Text(
                    if (unit == "milestones") {
                        "Counts this game's progression and win achievements earned during the contract."
                    } else {
                        "This game's set doesn't mark progression achievements, so it counts points earned during the contract."
                    },
                    color = RommSignInActivity.Quiet,
                    fontSize = 12.sp,
                )
            }
        }
    }
}
