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
import com.swordfish.lemuroid.lib.romm.RaWeb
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
    private const val TAG = "romm-tv-contract"
    private const val FINISHED_SHOWN_DAYS = 14L

    val Gold = Color(0xFFE5B530)
    val GoldDeep = Color(0xFF6E5410)
    val GoldInk = Color(0xFF241A02)

    const val HOUR = 3_600_000L
    const val DAY = 24 * HOUR
    const val WEEK = 7 * DAY
    const val MONTH = 30 * DAY
    const val YEAR = 365 * DAY

    /** Someone's answer to an invitation, and when they gave it. */
    data class Answer(val accept: Boolean, val at: Long)

    data class Contract(
        val collectionId: Int,
        val owner: String,
        val creator: String,
        /** Everyone invited, the creator first. */
        val players: List<String>,
        val romId: Int,
        val raGameId: Int,
        val game: String,
        val platform: String,
        val cover: String?,
        val created: Long,
        val duration: Long,
        val reward: String,
        /** Invited players' answers, by lowercase RetroAchievements username. */
        val answers: Map<String, Answer> = emptyMap(),
        /** Who called it off (anyone in it can, any time), and when. */
        val cancelledBy: String? = null,
        val cancelledAt: Long = 0L,
        /** Who marked the payout as paid, and when. */
        val paidBy: String? = null,
        val paidAt: Long = 0L,
        /** Each player's progress in the game when they signed up (lowercase username). */
        val starting: Map<String, Progress> = emptyMap(),
        /** Someone finished the game (100%) before the deadline: they win and it ends right then. */
        val wonBy: String? = null,
        val wonAt: Long = 0L,
    ) {
        val wonEarly get() = wonBy != null

        fun startingOf(user: String?) = user?.let { starting[it.lowercase()] }

        val cancelled get() = cancelledBy != null
        val paid get() = paidBy != null

        /** Ended more than two weeks ago (shown under Past contracts). */
        val past: Boolean
            get() {
                val cutoff = System.currentTimeMillis() - FINISHED_SHOWN_DAYS * DAY
                return when {
                    cancelled -> cancelledAt < cutoff
                    started -> end < cutoff
                    declinedByAll -> created < cutoff
                    else -> false
                }
            }

        val invited get() = players.filterNot { it.equals(creator, ignoreCase = true) }

        fun answerOf(user: String?) = user?.let { answers[it.lowercase()] }

        val accepted get() = invited.filter { answerOf(it)?.accept == true }
        val declined get() = invited.filter { answerOf(it)?.accept == false }
        val waitingOn get() = invited.filter { answerOf(it) == null }

        /** Still waiting for someone to accept or decline. */
        val pending get() = !cancelled && waitingOn.isNotEmpty()

        /** Everyone invited said no. */
        val declinedByAll get() = !cancelled && waitingOn.isEmpty() && accepted.isEmpty()

        /** Everyone answered and at least one accepted: the clock is running (or has run out). */
        val started get() = waitingOn.isEmpty() && accepted.isNotEmpty()

        /** The clock starts with the last answer. */
        val start: Long get() = if (started) invited.mapNotNull { answerOf(it)?.at }.maxOrNull() ?: created else 0L
        val end: Long get() = if (started) (if (wonAt > 0) minOf(wonAt, start + duration) else start + duration) else 0L

        val active get() = !cancelled && started && System.currentTimeMillis() < end
        val finished get() = !cancelled && started && System.currentTimeMillis() >= end

        /** Who's actually competing: the creator and everyone who accepted. */
        val participants get() = listOf(creator) + accepted

        fun involves(user: String?) = user != null && players.any { it.equals(user, ignoreCase = true) }

        fun isCreator(user: String?) = user != null && creator.equals(user, ignoreCase = true)

        /** Anyone in it can call it off until it's over: the creator any time, the others once they've accepted. */
        fun cancelableBy(user: String?) =
            !cancelled && !finished && !declinedByAll && (isCreator(user) || accepted.any { it.equals(user, ignoreCase = true) })

        /** You've been invited and haven't answered yet. */
        fun awaitingAnswerFrom(user: String?) = user != null && invited.any { it.equals(user, ignoreCase = true) } && answerOf(user) == null

        fun opponents(me: String?) = (if (started) participants else players).filterNot { it.equals(me, ignoreCase = true) }
    }

    // ---- stored on RomM: the contract is a public collection; answers are public notes on the game

    private fun parse(
        collectionId: Int,
        owner: String,
        description: String,
    ): Contract? {
        val at = description.indexOf(MARKER)
        if (at < 0) return null
        return runCatching { fromJson(collectionId, owner, JSONObject(description.substring(at + MARKER.length).trim())) }.getOrNull()
    }

    private fun fromJson(
        collectionId: Int,
        owner: String,
        o: JSONObject,
    ): Contract {
        val players = o.getJSONArray("players")
        val created = o.optLong("created", o.optLong("start"))
        val cancelledBy = o.optString("cancelledBy").ifBlank { null }
        val paidBy = o.optString("paidBy").ifBlank { null }
        val starting =
            o.optJSONObject("starting")?.let { a ->
                a.keys().asSequence().associateWith { k -> Progress.from(a.getJSONObject(k)) }
            }.orEmpty()
        val answers =
            o.optJSONObject("answers")?.let { a ->
                a.keys().asSequence().associateWith { k -> a.getJSONObject(k).let { Answer(it.getBoolean("accept"), it.getLong("at")) } }
            }.orEmpty()
        return Contract(
            collectionId = collectionId,
            owner = owner,
            creator = o.optString("creator"),
            players = (0 until players.length()).map { players.getString(it) },
            romId = o.getInt("romId"),
            raGameId = o.getInt("raGameId"),
            game = o.optString("game"),
            platform = o.optString("platform"),
            cover = o.optString("cover").ifBlank { null },
            created = created,
            duration = o.optLong("duration", o.optLong("end") - created).coerceAtLeast(HOUR),
            reward = o.optString("reward"),
            answers = answers,
            cancelledBy = cancelledBy,
            cancelledAt = o.optLong("cancelledAt"),
            paidBy = paidBy,
            paidAt = o.optLong("paidAt"),
            starting = starting,
            wonBy = o.optString("wonBy").ifBlank { null },
            wonAt = o.optLong("wonAt"),
        )
    }

    private fun toJson(c: Contract): JSONObject =
        JSONObject()
            .put("v", 2)
            .put("creator", c.creator)
            .put("players", JSONArray(c.players))
            .put("romId", c.romId)
            .put("raGameId", c.raGameId)
            .put("game", c.game)
            .put("platform", c.platform)
            .put("cover", c.cover.orEmpty())
            .put("created", c.created)
            .put("duration", c.duration)
            .put("reward", c.reward)
            .put("starting", JSONObject().apply { c.starting.forEach { (k, v) -> put(k, v.toJson()) } })

    private fun cacheFile(context: Context) = File(context.applicationContext.filesDir, "contracts.json")

    /** Contracts from the last time they were fetched (instant, works offline). */
    fun cached(context: Context): List<Contract> =
        runCatching {
            val a = JSONArray(cacheFile(context).readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                fromJson(o.getInt("id"), o.optString("owner"), o)
            }
        }.getOrDefault(emptyList())

    private fun saveCache(
        context: Context,
        contracts: List<Contract>,
    ) {
        runCatching {
            val array = JSONArray()
            contracts.forEach { c ->
                val answers = JSONObject()
                c.answers.forEach { (k, v) -> answers.put(k, JSONObject().put("accept", v.accept).put("at", v.at)) }
                array.put(
                    toJson(c)
                        .put("id", c.collectionId)
                        .put("owner", c.owner)
                        .put("answers", answers)
                        .put("cancelledBy", c.cancelledBy.orEmpty())
                        .put("cancelledAt", c.cancelledAt)
                        .put("paidBy", c.paidBy.orEmpty())
                        .put("paidAt", c.paidAt)
                        .put("wonBy", c.wonBy.orEmpty())
                        .put("wonAt", c.wonAt),
                )
            }
            cacheFile(context).writeText(array.toString())
        }
    }

    private val NOTE_TIME = Regex("^(\\d{4}-\\d{2}-\\d{2})[T ](\\d{2}:\\d{2}:\\d{2})")

    /** RomM's note times ("2026-12-08T20:06:00.123456+00:00" and the like, UTC) as epoch millis. */
    private fun noteTime(value: String): Long? {
        val m = NOTE_TIME.find(value) ?: return null
        return RaWeb.millis("${m.groupValues[1]} ${m.groupValues[2]}")
    }

    /** Every contract on the server (use [Contract.past] to split off old ones). Blocking. */
    fun fetch(context: Context): List<Contract> {
        val client = RommClient(RommSession(context))
        val base = client.collections().mapNotNull { c -> parse(c.id, c.ownerUsername, c.description) }
        // Everyone's answers, from the notes on each contracted game
        val notesByRom =
            base.map { it.romId }.distinct().associateWith { romId ->
                runCatching { client.romNotes(romId, TAG) }.getOrDefault(emptyList())
            }
        val contracts =
            base.map { c ->
                val answers = mutableMapOf<String, Answer>()
                var cancelledBy: String? = null
                var cancelledAt = 0L
                var paidBy: String? = null
                var paidAt = 0L
                val starting = c.starting.toMutableMap()
                var wonBy: String? = null
                var wonAt = 0L
                // Notes come newest first, so someone's latest answer wins
                notesByRom[c.romId].orEmpty().forEach { note ->
                    val at = note.content.indexOf(MARKER)
                    if (at < 0) return@forEach
                    val o = runCatching { JSONObject(note.content.substring(at + MARKER.length).trim()) }.getOrNull() ?: return@forEach
                    if (o.optInt("contract") != c.collectionId) return@forEach
                    val user = o.optString("user").lowercase()
                    if (o.optString("answer") == "won") {
                        // Someone hit 100%: the earliest finish (by RetroAchievements' unlock time) wins
                        val at = o.optLong("at")
                        val name = c.participants.firstOrNull { it.equals(o.optString("user"), ignoreCase = true) } ?: return@forEach
                        if (at > 0 && (wonBy == null || at < wonAt)) {
                            wonBy = name
                            wonAt = at
                        }
                        return@forEach
                    }
                    if (o.optString("answer") == "paid") {
                        val time = noteTime(note.createdAt) ?: return@forEach
                        val name = c.players.firstOrNull { it.equals(user, ignoreCase = true) } ?: return@forEach
                        if (paidBy == null || time < paidAt) {
                            paidBy = name
                            paidAt = time
                        }
                        return@forEach
                    }
                    if (o.optString("answer") == "cancel") {
                        // The earliest call-off by someone in it counts
                        val time = noteTime(note.createdAt) ?: return@forEach
                        val name = c.players.firstOrNull { it.equals(user, ignoreCase = true) } ?: return@forEach
                        if (cancelledBy == null || time < cancelledAt) {
                            cancelledBy = name
                            cancelledAt = time
                        }
                        return@forEach
                    }
                    if (user.isBlank() || user in answers) return@forEach
                    if (c.invited.none { it.equals(user, ignoreCase = true) }) return@forEach
                    val time = noteTime(note.createdAt) ?: return@forEach
                    answers[user] = Answer(o.optString("answer") == "accept", time)
                    // Their progress when they accepted
                    o.optJSONObject("progress")?.let { starting[user] = Progress.from(it) }
                }
                c.copy(answers = answers, cancelledBy = cancelledBy, cancelledAt = cancelledAt, paidBy = paidBy, paidAt = paidAt, starting = starting, wonBy = wonBy, wonAt = wonAt)
            }
        saveCache(context, contracts)
        return contracts
            .sortedWith(compareBy<Contract> { if (it.active) 0 else if (it.pending) 1 else 2 }.thenByDescending { it.created })
    }

    /** The running contract you're in for this game, if any (from the last fetch). */
    fun activeFor(
        context: Context,
        romId: Int,
        me: String?,
    ): Contract? =
        cached(context).firstOrNull { c ->
            c.romId == romId && c.active && c.participants.any { it.equals(me, ignoreCase = true) }
        }

    private const val SHAME_DAYS = 30L

    /**
     * Cancelling a contract after the clock started makes you a gay guy for a month (a compliment among friends).
     * True while that month lasts, from the last fetch.
     */
    fun isGayGuy(
        contracts: List<Contract>,
        user: String?,
    ): Boolean {
        if (user == null) return false
        val since = System.currentTimeMillis() - SHAME_DAYS * DAY
        return contracts.any { c ->
            c.cancelledBy.equals(user, ignoreCase = true) && c.started && c.cancelledAt >= c.start && c.cancelledAt > since
        }
    }

    /** The contract you're in for this game that's running or waiting for answers, if any (from the last fetch). */
    fun forGame(
        context: Context,
        romId: Int,
        me: String?,
    ): Contract? =
        cached(context)
            .filter { c -> c.romId == romId && c.involves(me) && c.answerOf(me)?.accept != false }
            .filter { c -> c.active || c.pending }
            .sortedBy { if (it.active) 0 else 1 }
            .firstOrNull()

    /** Someone's progress in the game before the contract: achievements and points already earned. */
    data class Progress(val earned: Int, val total: Int, val points: Int, val totalPoints: Int) {
        val fresh get() = earned == 0

        fun describe() = if (fresh) "Fresh start" else "$earned of $total achievements ($points of $totalPoints points)"

        fun toJson(): JSONObject = JSONObject().put("earned", earned).put("total", total).put("points", points).put("totalPoints", totalPoints)

        companion object {
            fun from(o: JSONObject) = Progress(o.optInt("earned"), o.optInt("total"), o.optInt("points"), o.optInt("totalPoints"))
        }
    }

    /**
     * Where everyone stands in the game right now. Someone with progress already has a head start (and can't earn
     * those achievements again), so the app warns before creating or accepting. Blocking.
     */
    fun startingProgress(
        key: String,
        raGameId: Int,
        users: List<String>,
    ): Map<String, Progress> =
        users.distinctBy { it.lowercase() }.associateWith { u ->
            val g = RaWeb.game(key, u, raGameId)
            Progress(g.earned, g.achievements.size, g.earnedPoints, g.points)
        }

    class CreateException(message: String, val needsSignIn: Boolean = false) : Exception(message)

    /** Saves a new contract on the RomM server. The clock starts once everyone invited has answered. Blocking. */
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
        starting: Map<String, Progress> = emptyMap(),
    ): Contract {
        val everyone = (listOf(creator) + players).distinctBy { it.lowercase() }
        val draft =
            Contract(
                0, "", creator, everyone, romId, raGameId, game, platform, cover, System.currentTimeMillis(), durationMillis, reward,
                starting = starting.mapKeys { it.key.lowercase() },
            )
        val summary =
            "RomM TV contract: ${everyone.joinToString(" vs ")} in $game.\n" +
                "Runs ${durationName(durationMillis)} from when everyone has accepted.\n" +
                "Payout: $reward\n\n"
        val stamp = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(draft.created))
        val name = "Contract: ${game.take(80)} ($stamp)"
        val id =
            try {
                RommClient(RommSession(context)).createCollection(name, summary + MARKER + toJson(draft).toString(), true, listOf(romId))
            } catch (e: RommException) {
                if (e.code == 403) {
                    throw CreateException(
                        "Your RomM sign-in can't save contracts yet: RomM TV now needs permission to make collections, which is " +
                            "where contracts are kept. Choose Sign in to RomM again, approve it, and the contract is created right after.",
                        needsSignIn = true,
                    )
                }
                throw e
            }
        return draft.copy(collectionId = id)
    }

    /** Accept or decline an invitation (kept as a public note on the game, so everyone sees it). Blocking. */
    fun answer(
        context: Context,
        contract: Contract,
        user: String,
        accept: Boolean,
        progress: Progress? = null,
    ) {
        val data = JSONObject().put("contract", contract.collectionId).put("user", user).put("answer", if (accept) "accept" else "decline")
        progress?.let { data.put("progress", it.toJson()) }
        RommClient(RommSession(context)).createRomNote(
            contract.romId,
            title = if (accept) "$user accepted a contract" else "$user declined a contract",
            content =
                (if (accept) "Accepted" else "Declined") + " the RomM TV contract from ${contract.creator} " +
                    "(payout: ${contract.reward}).\n\n" + MARKER + data.toString(),
            public = true,
            tags = listOf(TAG),
        )
    }

    /**
     * Calls a contract off. Before anyone has accepted, the creator's cancel just removes it; otherwise it's
     * marked cancelled (a public note on the game, like answers) so everyone sees who called it off. Blocking.
     */
    fun cancel(
        context: Context,
        contract: Contract,
        user: String,
    ) {
        val client = RommClient(RommSession(context))
        if (contract.isCreator(user) && contract.accepted.isEmpty()) {
            client.deleteCollection(contract.collectionId)
            return
        }
        val data = JSONObject().put("contract", contract.collectionId).put("user", user).put("answer", "cancel")
        client.createRomNote(
            contract.romId,
            title = "$user cancelled a contract",
            content = "Cancelled the RomM TV contract from ${contract.creator} early (payout was: ${contract.reward}).\n\n" + MARKER + data.toString(),
            public = true,
            tags = listOf(TAG),
        )
    }

    /** "6 hours", "3 days", "2 weeks", "6 months", "1 year". */
    /** Marks a finished contract's payout as paid; it can't be sent as a receipt after that. Blocking. */
    fun markPaid(
        context: Context,
        contract: Contract,
        user: String,
    ) {
        val data = JSONObject().put("contract", contract.collectionId).put("user", user).put("answer", "paid")
        RommClient(RommSession(context)).createRomNote(
            contract.romId,
            title = "Contract payout paid",
            content = "$user marked the payout (${contract.reward}) of the RomM TV contract from ${contract.creator} as paid.\n\n" + MARKER + data.toString(),
            public = true,
            tags = listOf(TAG),
        )
    }

    fun durationName(millis: Long): String {
        fun plural(
            n: Long,
            word: String,
        ) = if (n == 1L) "1 $word" else "$n ${word}s"
        return when {
            millis % YEAR == 0L -> plural(millis / YEAR, "year")
            millis % MONTH == 0L -> plural(millis / MONTH, "month")
            millis % WEEK == 0L -> plural(millis / WEEK, "week")
            millis % DAY == 0L -> plural(millis / DAY, "day")
            else -> plural((millis / HOUR).coerceAtLeast(1), "hour")
        }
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
        /** When they reached 100% during the contract (counting achievements from before it too), or null. */
        val finishedAt: Long? = null,
    ) {
        val finished get() = finishedAt != null
        val fraction get() = if (finished) 1f else if (total > 0) score.toFloat() / total else 0f
    }

    /** Everyone's progress in the contract, leader first. Blocking; needs your RetroAchievements web API key. */
    fun standings(
        key: String,
        contract: Contract,
    ): List<Standing> =
        contract.participants.map { player ->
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
            // 100%: every counted achievement earned, whenever; it counts as a finish if the last one came during the contract
            val allTimes = counted.map { RaWeb.millis(it.firstEarned) }
            val completedAt = if (counted.isNotEmpty() && allTimes.all { it != null }) allTimes.maxOf { it!! } else null
            Standing(
                user = player,
                finishedAt = completedAt?.takeIf { it in contract.start..contract.end },
                score = if (useMilestones) inWindow.size else inWindow.sumOf { it.first.points },
                total = if (useMilestones) milestones.size else all.sumOf { it.points },
                unit = if (useMilestones) "milestones" else "points",
                lastAt = inWindow.maxOfOrNull { it.second },
                presence = profile?.takeIf { it.lastGameId == contract.raGameId }?.richPresence.orEmpty(),
            )
        }.sortedWith(
            compareBy<Standing> { it.finishedAt ?: Long.MAX_VALUE }
                .thenByDescending { it.score }
                .thenBy { it.lastAt ?: Long.MAX_VALUE },
        )

    /**
     * If someone has finished the game during a running contract, records it on the server (a note on the game, like
     * answers) so the contract ends for everyone right away with them as the winner. Returns true if it just ended. Blocking.
     */
    fun checkFinish(
        context: Context,
        contract: Contract,
        standings: List<Standing>,
    ): Boolean {
        if (!contract.active || contract.wonEarly) return false
        val first = standings.filter { it.finished }.minByOrNull { it.finishedAt!! } ?: return false
        val data = JSONObject().put("contract", contract.collectionId).put("user", first.user).put("answer", "won").put("at", first.finishedAt)
        runCatching {
            RommClient(RommSession(context)).createRomNote(
                contract.romId,
                title = "${first.user} won a contract early",
                content = "${first.user} finished ${contract.game} on ${dateTime(first.finishedAt!!)}, winning the RomM TV contract " +
                    "(payout: ${contract.reward}).\n\n" + MARKER + data.toString(),
                public = true,
                tags = listOf(TAG),
            )
        }.onFailure { return false }
        return true
    }

    // ---- words

    fun dateTime(millis: Long): String = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(millis))

    /** "2h 14m left", "3 days left", or "Ended Dec 9, 8:00 PM". */
    fun timeLeft(contract: Contract): String {
        if (contract.cancelled) return "Cancelled by ${contract.cancelledBy}"
        if (contract.declinedByAll) return "Declined"
        if (contract.wonEarly) return "Won early by ${contract.wonBy} on ${dateTime(contract.wonAt)}"
        if (contract.pending) return "Starts when everyone accepts"
        val left = contract.end - System.currentTimeMillis()
        if (left <= 0) return "Ended ${dateTime(contract.end)}"
        val minutes = left / 60_000
        return when {
            minutes < 1 -> "Less than a minute left"
            minutes < 60 -> "${minutes}m left"
            minutes < 48 * 60 -> "${minutes / 60}h ${minutes % 60}m left"
            minutes < 60L * 24 * 60 -> "${minutes / (24 * 60)} days left"
            else -> "${minutes / (30L * 24 * 60)} months left"
        }
    }

    /** How much of the time has gone (0..1), for the countdown bar. */
    fun elapsed(contract: Contract): Float {
        if (!contract.started) return 0f
        val span = (contract.end - contract.start).coerceAtLeast(1)
        return ((System.currentTimeMillis() - contract.start).toFloat() / span).coerceIn(0f, 1f)
    }

    fun versus(
        contract: Contract,
        me: String?,
    ): String {
        val others = contract.opponents(me)
        val everyone = if (contract.started) contract.participants else contract.players
        return if (contract.involves(me)) "You vs ${others.joinToString(", ")}" else everyone.joinToString(" vs ")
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
            .border(2.dp, Contracts.Gold, RoundedCornerShape(4.dp))
            .background(Contracts.GoldInk.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text(text, color = Contracts.Gold, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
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
            when {
                contract.cancelled -> "CONTRACT CANCELLED"
                contract.active -> "UNDER CONTRACT"
                contract.pending -> "WAITING FOR ANSWERS"
                contract.declinedByAll -> "CONTRACT DECLINED"
                else -> "CONTRACT FINISHED"
            },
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
                if (contract.started) {
                    "${Contracts.dateTime(contract.start)}  →  ${Contracts.dateTime(contract.end)}"
                } else {
                    "${Contracts.durationName(contract.duration)}, starting when everyone has accepted"
                },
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
                        color = if (p.fresh) RommSignInActivity.TextColor else Contracts.Gold,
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
                        color = Contracts.Gold,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (contract.finished && leader != null) {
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
