package rommtv.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swordfish.lemuroid.lib.romm.Contracts
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommRom
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rommtv.Receipt
import java.awt.image.BufferedImage

/** Which contract page is open, when it isn't a player's or a game's own page. */
sealed interface ContractView {
    class One(val contract: Contracts.Contract) : ContractView

    /** A new one, with [player] in it already. */
    class New(val player: String?) : ContractView

    object Receipts : ContractView
}

object Gold {
    val Bright = Color(0xFFE5B530)
    val Deep = Color(0xFF6E5410)
    val Ink = Color(0xFF241A02)
    val Bad = Color(0xFFFF8A80)
}

@Composable
private fun GoldPill(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Pill(text, modifier, Gold.Bright, Gold.Ink, onClick = onClick)

@Composable
private fun Small(text: String, color: Color = Look.Quiet) = Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)

// ---- the Contracts tab of your profile

fun LazyListScope.contracts(state: AppState, rows: Rows, place: RaPlace, user: String) {
    val all = place.contracts
    val past = all.orEmpty().filter { it.past && it.involves(user) }
    item {
        Row(Modifier.padding(horizontal = 48.dp, vertical = 6.dp), Arrangement.spacedBy(10.dp)) {
            GoldPill("+ Create contract") { state.openContracts(ContractView.New(null)) }
            Pill("Send receipt") { state.openContracts(ContractView.Receipts) }
            Pill(if (place.showPast) "Hide past contracts" else "Past contracts (${past.size})") { place.showPast = !place.showPast }
        }
    }
    item { Note("Challenge friends: who gets furthest in a game before time runs out wins the payout. When it's over, send the loser a receipt.") }
    place.contractsNote?.let { item { Note(it) } }
    if (all == null) {
        item { Note("Loading contracts…") }
        return
    }
    val current = all.filterNot { it.past }
    val (mine, others) = current.partition { it.involves(user) }
    if (current.isEmpty()) item { Note("No open contracts. Create one to challenge your friends.") }

    fun list(kind: String, some: List<Contracts.Contract>) =
        items(some, { kind + it.collectionId }) { c -> rows.Entry("c" + c.collectionId, { state.openContracts(ContractView.One(c)) }) { ContractEntry(state, c, place.standings[c.collectionId], user) } }
    list("c", mine)
    if (others.isNotEmpty()) item { Note("Other contracts on your server") }
    list("o", others)
    if (place.showPast) {
        item { Note(if (past.isEmpty()) "No past contracts yet." else "PAST CONTRACTS") }
        list("p", past.sortedByDescending { maxOf(it.end, it.cancelledAt, it.created) })
    }
}

/** Contracts and everyone's progress in the running ones, fresh every minute while they're on screen. */
@Composable
fun KeepContractsFresh(place: RaPlace, key: String, user: String) {
    LaunchedEffect(place) {
        while (true) {
            ask { Contracts.fetch() }.onSuccess {
                place.contracts = it
                place.contractsNote = null
            }.onFailure {
                if (place.contracts == null) place.contracts = Contracts.cached()
                place.contractsNote = "Couldn't reach your RomM server: ${it.message ?: "no connection"}"
            }
            var ended = false
            for (c in place.contracts.orEmpty().filter { it.started && !it.cancelled && !it.past }) {
                ask {
                    val now = Contracts.standings(key, c)
                    if (c.involves(user)) ended = Contracts.checkFinish(c, now) || ended
                    now
                }.onSuccess { place.standings += c.collectionId to it }
            }
            if (!ended) delay(60_000)
        }
    }
}

@Composable
private fun ContractEntry(state: AppState, c: Contracts.Contract, standings: List<Contracts.Standing>?, user: String) {
    ContractCover(state, c.cover, Modifier.width(66.dp).height(88.dp))
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        Text(c.game, color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(Contracts.versus(c, user), color = Look.Quiet, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (c.awaitingAnswerFrom(user)) {
            Text("You're invited: open it to accept or decline", color = Gold.Bright, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        } else if (c.pending) {
            Text("Waiting for ${c.waitingOn.joinToString(", ")} to answer", color = Look.Quiet, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row {
            Text(Contracts.timeLeft(c), color = if (c.active) Gold.Bright else Look.Quiet, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text("  ·  Payout: ${c.reward.ifBlank { "Bragging rights" }}", color = Look.Words, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val leader = standings?.firstOrNull()?.takeIf { it.score > 0 }
        for (s in standings.orEmpty().take(4)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name(s.user, user), Modifier.width(140.dp), color = if (s === leader) Gold.Bright else Look.Words, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.weight(1f)) { ContractBar(s.fraction, s === leader) }
                Text("${s.score}/${s.total}", Modifier.padding(start = 10.dp).width(76.dp), color = Look.Quiet, fontSize = 13.sp)
            }
        }
    }
}

private fun name(who: String?, me: String?) = if (who.equals(me, true)) "You" else who.orEmpty()

@Composable
private fun ContractCover(state: AppState, url: String?, modifier: Modifier) =
    Box(modifier.border(3.dp, Gold.Bright, RoundedCornerShape(8.dp)).padding(3.dp).clip(RoundedCornerShape(6.dp)).background(Look.Raised)) {
        if (!url.isNullOrBlank()) Cover(state.session, url, Modifier.fillMaxSize())
    }

/** "aka gay guy", in rainbow letters. */
@Composable
fun GayGuyTag(size: Int = 13) =
    Text(
        "aka gay guy",
        style =
            androidx.compose.ui.text.TextStyle(
                brush = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xFFFF3B30), Color(0xFFFF9500), Color(0xFFFFCC00), Color(0xFF34C759), Color(0xFF0A84FF), Color(0xFFAF52DE))),
                fontSize = size.sp,
                fontWeight = FontWeight.Black,
                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
            ),
        maxLines = 1,
    )

@Composable
fun ContractStamp() =
    Text(
        "CONTRACTED",
        Modifier.rotate(-4f).border(2.dp, Gold.Bright, RoundedCornerShape(4.dp)).background(Gold.Ink.copy(alpha = 0.85f), RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 3.dp),
        color = Gold.Bright,
        fontSize = 14.sp,
        fontWeight = FontWeight.Black,
        letterSpacing = 2.sp,
    )

@Composable
private fun ContractBar(fraction: Float, leader: Boolean) =
    Box(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape).background(Look.Line)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(9.dp).clip(CircleShape).background(if (leader) Gold.Bright else Look.Lime))
    }

// ---- one contract

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContractPage(state: AppState, contract: Contracts.Contract, key: String, user: String) {
    var c by remember { mutableStateOf(contract) }
    var standings by remember { mutableStateOf<List<Contracts.Standing>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var cancelling by remember { mutableStateOf(false) }
    var headStart by remember { mutableStateOf<Map<String, Contracts.Progress>?>(null) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }

    LaunchedEffect(refresh) {
        while (true) {
            ask { Contracts.fetch() }.getOrNull()?.firstOrNull { it.collectionId == contract.collectionId }?.let { c = it }
            var ended = false
            if (c.started && !c.cancelled) {
                ask { Contracts.standings(key, c) }.onSuccess { now ->
                    standings = now
                    ended = ask { Contracts.checkFinish(c, now) }.getOrDefault(false)
                }
            }
            if (!ended) delay(30_000)
        }
    }
    LaunchedEffect(c.awaitingAnswerFrom(user), headStart == null, cancelling) {
        delay(60)
        if (headStart == null && !cancelling) runCatching { first.requestFocus() }
    }

    fun work(problem: String, done: () -> Unit = { refresh++ }, call: () -> Unit) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            ask(call).onSuccess { done() }.onFailure { status = "$problem: ${it.message ?: "no connection"}" }
            busy = false
        }
    }

    fun answer(accept: Boolean, anyway: Boolean = false) {
        headStart = null
        if (!accept) return work("Couldn't send your answer") { Contracts.answer(c, user, false) }
        if (busy) return
        busy = true
        status = null
        scope.launch {
            // Whether anyone has progress already is shown before you say yes
            val found = ask { Contracts.startingProgress(key, c.raGameId, listOf(user) + c.participants) }.getOrNull()
            if (found == null) {
                status = "Couldn't check everyone's progress on RetroAchievements. Try again."
            } else if (!anyway && found.values.any { !it.fresh }) {
                headStart = found
            } else {
                ask { Contracts.answer(c, user, true, found.entries.firstOrNull { it.key.equals(user, true) }?.value) }
                    .onSuccess { refresh++ }.onFailure { status = "Couldn't send your answer: ${it.message ?: "no connection"}" }
            }
            busy = false
        }
    }

    val scroll = rememberScrollState()
    PageTop.On { scroll.animateScrollTo(0) }
    Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 48.dp, vertical = 32.dp), Arrangement.spacedBy(32.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ContractStamp()
            ContractCover(state, c.cover, Modifier.width(210.dp).height(280.dp))
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(14.dp)) {
            ContractTerms(c, user)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val invited = c.awaitingAnswerFrom(user) && !c.cancelled
                if (invited) {
                    GoldPill(if (busy) "Sending…" else "Accept contract", Modifier.focusRequester(first)) { answer(true) }
                    Pill("Decline") { answer(false) }
                }
                Pill("Open game", if (invited) Modifier else Modifier.focusRequester(first), if (c.active) Look.Green else Look.Raised) {
                    val rom = state.rom(c.romId)
                    if (rom == null) status = "This game isn't in your library here yet. Sync the library under Settings, then try again." else state.openGame(rom)
                }
                if (c.finished && !c.paid && c.participants.any { it.equals(user, true) }) {
                    Pill(if (busy) "Saving…" else "Mark as paid") { work("Couldn't mark it paid") { Contracts.markPaid(c, user) } }
                }
                if (c.cancelableBy(user)) Pill("Cancel contract") { cancelling = true }
                Pill("Back") { state.back() }
            }
            status?.let { Text(it, color = Gold.Bad, fontSize = 15.sp) }
            Standings(c, standings, user)
        }
    }
    headStart?.let { progress ->
        Question(state, Gold.Bright, "Heads up: someone has a head start", { headStart = null }) { focus ->
            StartingProgress(progress, user)
            Text(
                "Achievements already earned don't count again, so only new unlocks during the contract score. Someone further along may still know the game better.",
                color = Look.Quiet, fontSize = 14.sp, lineHeight = 20.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldPill("Accept anyway", Modifier.focusRequester(focus)) { answer(true, anyway = true) }
                Pill("Decline") { answer(false) }
                Pill("Back") { headStart = null }
            }
        }
    }
    if (cancelling) {
        Question(state, Look.Danger, "Cancel this contract?", { cancelling = false }) { focus ->
            Text(if (c.started) "Are you sure you want to cancel? You will be considered a gay guy for 1 month." else "Nothing's started yet, so calling it off now is free.", color = Look.Words, fontSize = 17.sp, lineHeight = 24.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldPill("Keep the contract", Modifier.focusRequester(focus)) { cancelling = false }
                Pill(if (busy) "Cancelling…" else "Yes, cancel it", color = Look.Danger) {
                    val removed = c.isCreator(user) && c.accepted.isEmpty()
                    work("Couldn't cancel it", {
                        cancelling = false
                        if (removed) state.back() else refresh++
                    }) { Contracts.cancel(c, user) }
                }
            }
        }
    }
}

/** A question over the page. Back answers it with "never mind". */
@Composable
private fun Question(state: AppState, edge: Color, title: String, onClose: () -> Unit, content: @Composable (FocusRequester) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(60)
        runCatching { focus.requestFocus() }
    }
    ClosesOnBack(state, onClose)
    Box(Modifier.fillMaxSize().background(Color(0xD9000000)).clickable(remember { MutableInteractionSource() }, null, onClick = onClose), Alignment.Center) {
        Column(
            Modifier.width(640.dp).clip(RoundedCornerShape(18.dp)).background(Look.Panel).border(2.dp, edge, RoundedCornerShape(18.dp)).clickable(remember { MutableInteractionSource() }, null) {}.padding(28.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Text(title, color = Look.Words, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            content(focus)
        }
    }
}

/** While this is on screen, Back does [onClose] instead of leaving the page. */
@Composable
fun ClosesOnBack(state: AppState, onClose: () -> Unit) =
    DisposableEffect(state) {
        state.closers += onClose
        onDispose { state.closers -= onClose }
    }

/** What was agreed: the game, who's in, the time and the payout. */
@Composable
private fun ContractTerms(c: Contracts.Contract, me: String) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            tick++
        }
    }
    Small(
        when {
            c.cancelled -> "CONTRACT CANCELLED"
            c.active -> "UNDER CONTRACT"
            c.pending -> "WAITING FOR ANSWERS"
            c.declinedByAll -> "CONTRACT DECLINED"
            else -> "CONTRACT FINISHED"
        },
        Gold.Bright,
    )
    Text(c.game, color = Look.Words, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold)
    Text(listOf(c.platform, Contracts.versus(c, me)).filter { it.isNotBlank() }.joinToString("  ·  "), color = Look.Quiet, fontSize = 16.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Look.Panel).padding(16.dp), Arrangement.spacedBy(7.dp)) {
            Row {
                Box(Modifier.weight(1f)) { Small("TIME FRAME") }
                Text(remember(tick, c) { Contracts.timeLeft(c) }, color = if (c.active) Gold.Bright else Look.Quiet, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Text(
                if (c.started) "${Contracts.dateTime(c.start)}  →  ${Contracts.dateTime(c.end)}" else "${Contracts.durationName(c.duration)}, starting when everyone has accepted",
                color = Look.Words, fontSize = 16.sp,
            )
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Look.Line)) {
                Box(Modifier.fillMaxWidth(remember(tick, c) { Contracts.elapsed(c) }).height(4.dp).clip(CircleShape).background(Gold.Deep))
            }
        }
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Gold.Ink).border(1.dp, Gold.Deep, RoundedCornerShape(12.dp)).padding(16.dp),
            Arrangement.spacedBy(7.dp),
        ) {
            Small("PAYOUT", Gold.Bright)
            Text(c.reward.ifBlank { "Bragging rights" }, color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun Standings(c: Contracts.Contract, standings: List<Contracts.Standing>?, me: String) {
    if (c.started) {
        Small("PROGRESS")
        if (standings == null) Text("Checking RetroAchievements…", color = Look.Quiet, fontSize = 15.sp)
        val leader = standings?.firstOrNull()?.takeIf { it.score > 0 }
        for (s in standings.orEmpty()) {
            Column(Modifier.width(760.dp), Arrangement.spacedBy(5.dp)) {
                Row {
                    Text(
                        listOfNotNull(name(s.user, me), "100%".takeIf { s.finished }, (if (c.active) "Leading" else "Winner").takeIf { s === leader }).joinToString("  ·  "),
                        Modifier.weight(1f), color = if (s === leader) Gold.Bright else Look.Words, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    )
                    Text("${s.score} / ${s.total} ${s.unit}", color = Look.Quiet, fontSize = 15.sp)
                }
                ContractBar(s.fraction, s === leader)
                if (s.presence.isNotBlank() && c.active) Text(s.presence, color = Look.Lime, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (c.wonEarly) Text("WON EARLY  ·  ${name(c.wonBy, me)} finished the game on ${Contracts.dateTime(c.wonAt)}", color = Gold.Bright, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (c.finished && leader != null) {
            Text("${if (leader.user.equals(me, true)) "You win" else "${leader.user} wins"}: ${c.reward.ifBlank { "bragging rights" }}", color = Gold.Bright, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        if (c.paid) Text("PAID  ·  marked by ${if (c.paidBy.equals(me, true)) "you" else c.paidBy} on ${Contracts.dateTime(c.paidAt)}", color = Look.Lime, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (standings != null) {
            Text(
                (if (standings.firstOrNull()?.unit == "milestones") "Counts this game's progression and win achievements earned during the contract." else "This game's set doesn't mark progression achievements, so it counts points earned during the contract.") +
                    " First to 100% (achievements from before count toward that) wins on the spot.",
                color = Look.Quiet, fontSize = 14.sp, lineHeight = 20.sp,
            )
        }
    }
    if (c.invited.isNotEmpty()) {
        Small("PLAYERS")
        Text("${name(c.creator, me)}: made the contract", color = Look.Words, fontSize = 16.sp)
        for (u in c.invited) {
            Text("${name(u, me)}: " + when (c.answerOf(u)?.accept) { true -> "accepted"; false -> "declined"; null -> "hasn't answered yet" }, color = Look.Words, fontSize = 16.sp)
        }
    }
    val started = (if (c.started) c.participants else c.players).mapNotNull { u -> c.startingOf(u)?.let { u to it } }
    if (started.isNotEmpty()) {
        Small("STARTING PROGRESS")
        if (started.all { it.second.fresh }) {
            Text("Everyone started fresh.", color = Look.Words, fontSize = 16.sp)
        } else {
            for ((u, p) in started) Text("${name(u, me)}: ${p.describe()}" + if (p.fresh) "" else "  ·  head start", color = if (p.fresh) Look.Words else Gold.Bright, fontSize = 16.sp)
        }
    }
}

/** Where each person already is in the game. */
@Composable
private fun StartingProgress(progress: Map<String, Contracts.Progress>, me: String) =
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((who, p) in progress) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name(who, me), Modifier.width(160.dp), color = Look.Words, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(p.describe(), color = if (p.fresh) Look.Lime else Gold.Bright, fontSize = 16.sp)
            }
        }
    }

// ---- a new contract

private val DURATIONS =
    listOf(
        Contracts.HOUR, 6 * Contracts.HOUR, Contracts.DAY, 3 * Contracts.DAY, Contracts.WEEK, 2 * Contracts.WEEK, Contracts.MONTH,
        3 * Contracts.MONTH, 6 * Contracts.MONTH, Contracts.YEAR,
    )
private val UNITS = listOf(Contracts.HOUR to "Hours", Contracts.DAY to "Days", Contracts.WEEK to "Weeks", Contracts.MONTH to "Months", Contracts.YEAR to "Years")
private val REWARDS = listOf("Loser buys the next round", "Loser buys a 6-pack", "Loser buys a case of beer", "Loser buys a pitcher", "Loser buys a round of shots", "Loser buys a bottle of whiskey")

/** What's been filled in so far. Outlives the page, so looking at something else doesn't lose it. */
class Draft(player: String?) {
    val people = mutableStateListOf<String>().apply { player?.let { add(it) } }
    var step by mutableStateOf(0)
    var rom by mutableStateOf<RommRom?>(null)
    var raGame = 0
    var platform = ""
    var progress by mutableStateOf<Map<String, Contracts.Progress>>(emptyMap())
    var headStart by mutableStateOf(false)
    var duration by mutableStateOf(Contracts.WEEK)
    var custom by mutableStateOf(false)
    var count by mutableStateOf("")
    var unit by mutableStateOf(Contracts.DAY)
    var reward by mutableStateOf("")
    var search by mutableStateOf("")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewContractPage(state: AppState, place: RaPlace, key: String, user: String) {
    val draft = place.draft
    var friends by remember { mutableStateOf<List<String>?>(null) }
    var typed by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val first = remember(draft.step) { FocusRequester() }
    LaunchedEffect(Unit) { friends = ask { RaWeb.friendList(key).map { it.user } }.getOrDefault(emptyList()).filterNot { it.equals(user, true) } }
    LaunchedEffect(draft.step, draft.headStart) {
        status = null
        delay(100)
        if (!draft.headStart) runCatching { first.requestFocus() }
    }
    // Back goes one step back before it leaves
    if (draft.step > 0) androidx.compose.runtime.key(draft.step) { ClosesOnBack(state) { draft.step-- } }

    fun pick(rom: RommRom) {
        if (busy) return
        busy = true
        status = "Checking everyone's progress in ${rom.title}…"
        scope.launch {
            val detail = ask { state.client.romDetail(rom.id) }.getOrNull()
            val ra = detail?.raId?.takeIf { it > 0 }
            val found = ra?.let { ask { Contracts.startingProgress(key, it, listOf(user) + draft.people) }.getOrNull() }
            busy = false
            status =
                if (detail == null) "Couldn't reach your RomM server. Try again."
                else if (ra == null) "${rom.title} has no RetroAchievements set, so progress can't be tracked. Pick another game."
                else if (found == null) "Couldn't check everyone's progress on RetroAchievements. Try again."
                else null
            if (ra == null || found == null) return@launch
            draft.rom = rom
            draft.raGame = ra
            draft.platform = detail.platformName
            draft.progress = found
            if (found.values.any { !it.fresh }) draft.headStart = true else draft.step = 2
        }
    }

    fun create() {
        val rom = draft.rom ?: return
        if (busy) return
        busy = true
        status = null
        scope.launch {
            ask {
                Contracts.create(
                    user, draft.people.toList(), rom.id, draft.raGame, rom.title, draft.platform, state.client.coverUrl(rom), draft.duration,
                    draft.reward.trim().ifBlank { "Loser buys the next round" }, draft.progress,
                )
            }.onSuccess { state.replaceContracts(ContractView.One(it)) }.onFailure {
                status = if ((it as? Contracts.CreateException)?.needsSignIn == true) "This PC's RomM sign-in can't save contracts yet. Sign out under Settings, sign in again, and create it then." else it.message ?: "Couldn't create it."
            }
            busy = false
        }
    }

    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    PageTop.On { list.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = 48.dp, vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(6.dp)) {
                Small("NEW CONTRACT  ·  STEP ${draft.step + 1} OF 4", Gold.Bright)
                Text(listOf("Who's in?", "Choose a game", "How long?", "What's the payout?")[draft.step], color = Look.Words, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                val sum =
                    listOfNotNull(
                        draft.people.takeIf { it.isNotEmpty() }?.let { "You vs ${it.joinToString(", ")}" },
                        draft.rom?.title,
                        Contracts.durationName(draft.duration).takeIf { draft.step > 2 },
                    ).joinToString("  ·  ")
                if (sum.isNotBlank()) Text(sum, color = Look.Quiet, fontSize = 16.sp)
                status?.let { Text(it, color = if (busy) Look.Lime else Gold.Bad, fontSize = 16.sp) }
            }
        }
        when (draft.step) {
            0 -> {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Field(typed, "RetroAchievements username", Modifier.width(380.dp).focusRequester(first)) { typed = it }
                        Pill("Add") {
                            val name = typed.trim()
                            if (name.isNotBlank() && !name.equals(user, true) && draft.people.none { it.equals(name, true) }) draft.people += name
                            typed = ""
                        }
                        GoldPill("Next") { if (draft.people.isEmpty()) status = "Pick at least one person." else draft.step = 1 }
                        Pill("Cancel") { state.back() }
                    }
                }
                item { Text(if (friends == null) "Loading your friends…" else "Pick one or more friends from RetroAchievements, or add a username.", color = Look.Quiet, fontSize = 15.sp) }
                items(draft.people.filter { p -> friends.orEmpty().none { it.equals(p, true) } } + friends.orEmpty(), { "p$it" }) { person ->
                    val on = draft.people.any { it.equals(person, true) }
                    Choice({ if (on) draft.people.removeAll { it.equals(person, true) } else draft.people += person }) {
                        Badge(state, "${RaWeb.MEDIA}/UserPic/$person.png", 44)
                        Text(person, Modifier.weight(1f), color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (on) "✓ In" else "Add", color = if (on) Gold.Bright else Look.Quiet, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            1 -> {
                val query = draft.search.trim()
                val games =
                    if (query.isEmpty()) state.lists.recent.mapNotNull { state.rom(it.romId) }.distinct().take(40)
                    else state.roms.filter { it.title.contains(query, true) }.take(40)
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Field(draft.search, "Search your library", Modifier.width(440.dp).focusRequester(first)) { draft.search = it }
                        Pill("Back") { draft.step = 0 }
                    }
                }
                item { Text(if (games.isEmpty()) "No games match." else if (query.isEmpty()) "Recently played. Search to find any game in your library." else "${games.size} found", color = Look.Quiet, fontSize = 15.sp) }
                items(games, { "g" + it.id }) { rom ->
                    Choice({ pick(rom) }) {
                        Cover(state.session, state.client.coverUrl(rom), Modifier.width(48.dp).height(64.dp).clip(RoundedCornerShape(5.dp)))
                        Column {
                            Text(rom.title, color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(consoleOf(rom)?.name.orEmpty(), color = Look.Quiet, fontSize = 14.sp)
                        }
                    }
                }
            }
            2 -> {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DURATIONS.forEachIndexed { i, d ->
                            val on = !draft.custom && d == draft.duration
                            Pill(Contracts.durationName(d), if (i == 0) Modifier.focusRequester(first) else Modifier, if (on) Gold.Bright else Look.Raised, if (on) Gold.Ink else Look.Words) {
                                draft.custom = false
                                draft.duration = d
                            }
                        }
                        Pill("Custom…", color = if (draft.custom) Gold.Bright else Look.Raised, textColor = if (draft.custom) Gold.Ink else Look.Words) { draft.custom = true }
                    }
                }
                if (draft.custom) {
                    item {
                        fun set() = draft.count.toLongOrNull()?.takeIf { it > 0 }?.let { draft.duration = it * draft.unit }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Field(draft.count, "How many", Modifier.width(150.dp)) {
                                draft.count = it.filter(Char::isDigit).take(3)
                                set()
                            }
                            for ((unit, label) in UNITS) {
                                val on = unit == draft.unit
                                Pill(label, color = if (on) Gold.Bright else Look.Raised, textColor = if (on) Gold.Ink else Look.Words) {
                                    draft.unit = unit
                                    set()
                                }
                            }
                        }
                    }
                }
                item { Text("The clock starts when everyone you invited has answered, and the contract ends ${Contracts.durationName(draft.duration)} later.", color = Look.Quiet, fontSize = 15.sp) }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GoldPill("Next") { if (draft.custom && (draft.count.toLongOrNull() ?: 0) <= 0) status = "Type how many." else draft.step = 3 }
                        Pill("Back") { draft.step = 1 }
                    }
                }
            }
            else -> {
                item { Field(draft.reward, "The payout, e.g. loser buys the next round", Modifier.width(620.dp).focusRequester(first)) { draft.reward = it.take(200) } }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (r in REWARDS) Pill(r) { draft.reward = r }
                    }
                }
                item {
                    Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
                        GoldPill(if (busy) "Creating…" else "Create contract") { create() }
                        Pill("Back") { draft.step = 2 }
                    }
                }
            }
        }
    }
    if (draft.headStart) {
        val later = {
            draft.headStart = false
            draft.rom = null
        }
        Question(state, Gold.Bright, "Heads up: someone has a head start in ${draft.rom?.title}", later) { focus ->
            StartingProgress(draft.progress, user)
            Text("Achievements already earned don't count again, so only new unlocks during the contract score. Everyone you invite sees this too before they accept.", color = Look.Quiet, fontSize = 14.sp, lineHeight = 20.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldPill("Continue with this game", Modifier.focusRequester(focus)) {
                    draft.headStart = false
                    draft.step = 2
                }
                Pill("Choose a different game", onClick = later)
            }
        }
    }
}

@Composable
private fun Choice(onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    Selectable(Modifier.fillMaxWidth(), line = Look.Line, onClick = onClick) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically, content)
    }

// ---- receipts for finished contracts

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReceiptPage(state: AppState, key: String, user: String) {
    var lines by remember { mutableStateOf<List<Receipt.Line>?>(null) }
    val chosen = remember { mutableStateListOf<Int>() }
    var picture by remember { mutableStateOf<BufferedImage?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    LaunchedEffect(reload) {
        lines = null
        lines =
            ask {
                runCatching { Contracts.fetch() }.getOrElse { Contracts.cached() }
                    .filter { c -> c.finished && !c.paid && c.participants.any { it.equals(user, true) } }.sortedByDescending { it.end }
                    .map { Receipt.Line(it, runCatching { Contracts.standings(key, it) }.getOrDefault(emptyList())) }
            }.getOrDefault(emptyList())
    }
    LaunchedEffect(picture, reload) {
        delay(100)
        runCatching { first.requestFocus() }
    }
    val on = lines.orEmpty().filter { it.contract.collectionId in chosen }
    val shown = picture
    if (shown != null) {
        ClosesOnBack(state) { picture = null }
        val losers = on.flatMap { it.losers }.distinctBy { it.lowercase() }
        Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp), Arrangement.spacedBy(36.dp)) {
            Box(Modifier.width(460.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Image(remember(shown) { shown.toComposeImageBitmap() }, "Contract receipt", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(14.dp)) {
                Text("Your receipt", color = Look.Words, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                Text("${on.size} contract${if (on.size == 1) "" else "s"}, billed to ${losers.joinToString(", ").ifBlank { "nobody" }}.", color = Look.Quiet, fontSize = 17.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GoldPill("Copy picture", Modifier.focusRequester(first)) {
                        status = runCatching { Receipt.copy(shown) }.fold({ "Copied. Paste it in Discord or any chat with Ctrl + V." }, { "Couldn't copy it: ${it.message}" })
                    }
                    Pill("Save picture") { status = runCatching { Receipt.save(shown, Receipt.number(on)) }.fold({ "Saved in your Pictures folder, under RomM TV." }, { "Couldn't save it: ${it.message}" }) }
                    Pill(if (busy) "Saving…" else "Mark as paid") {
                        if (busy) return@Pill
                        busy = true
                        scope.launch {
                            ask { on.forEach { Contracts.markPaid(it.contract, user) } }.onSuccess {
                                picture = null
                                chosen.clear()
                                status = "Marked as paid. Those contracts won't show up for receipts anymore."
                                reload++
                            }.onFailure { status = "Couldn't mark it paid: ${it.message ?: "no connection"}" }
                            busy = false
                        }
                    }
                    Pill("Back") { picture = null }
                }
                status?.let { Text(it, color = Look.Lime, fontSize = 16.sp) }
            }
        }
        return
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    PageTop.On { list.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = 48.dp, vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Small("SEND A RECEIPT", Gold.Bright)
                Text("Which contracts are owed?", color = Look.Words, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                Text("Finished contracts that haven't been paid. Pick one or more and RomM TV makes an official receipt to send the loser.", color = Look.Quiet, fontSize = 16.sp)
                status?.let { Text(it, color = Look.Lime, fontSize = 16.sp) }
                Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(10.dp)) {
                    GoldPill("Make receipt (${on.size})", Modifier.focusRequester(first)) {
                        if (on.isEmpty()) {
                            status = "Pick at least one contract."
                        } else {
                            scope.launch { ask { Receipt.draw(on, user, state.session.serverUrl) }.onSuccess { status = null; picture = it }.onFailure { status = "Couldn't make the receipt: ${it.message}" } }
                        }
                    }
                    Pill("Back") { state.back() }
                }
                Spacer(Modifier.height(4.dp))
                if (lines.isNullOrEmpty()) Text(if (lines == null) "Loading finished contracts…" else "Nothing is owed: no finished contracts waiting to be paid.", color = Look.Quiet, fontSize = 16.sp)
            }
        }
        items(lines.orEmpty(), { "r" + it.contract.collectionId }) { line ->
            val c = line.contract
            val added = c.collectionId in chosen
            Choice({ if (added) chosen -= c.collectionId else chosen += c.collectionId }) {
                ContractCover(state, c.cover, Modifier.width(54.dp).height(72.dp))
                Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                    Text(c.game, color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Ended ${Contracts.dateTime(c.end)}  ·  ${Contracts.versus(c, user)}", color = Look.Quiet, fontSize = 14.sp)
                    Text((line.winner?.let { "${if (it.equals(user, true)) "You" else it} won" } ?: "Nobody scored") + "  ·  ${c.reward}", color = Gold.Bright, fontSize = 14.sp)
                }
                Text(if (added) "✓ On receipt" else "Add", color = if (added) Gold.Bright else Look.Quiet, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
