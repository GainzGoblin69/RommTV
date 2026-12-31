package rommtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swordfish.lemuroid.lib.romm.Contracts
import com.swordfish.lemuroid.lib.romm.RaWeb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rommtv.RaAccount
import java.awt.Desktop
import java.net.URI

/**
 * One RetroAchievements page: a player's profile, or a [game] with that player's progress. Keeps what it loaded and
 * where it was scrolled to, so going back to it ([from]) is instant.
 */
class RaPlace(val user: String?, val game: Int?, val from: RaPlace?, val view: ContractView? = null) {
    val list = LazyListState()
    var tab by mutableStateOf(0)
    var problem by mutableStateOf<String?>(null)

    /** The row that was opened, to select it again when you come back. */
    var opened by mutableStateOf<String?>(null)

    var profile by mutableStateOf<RaWeb.Profile?>(null)
    var played by mutableStateOf(emptyList<RaWeb.PlayedGame>())
    var unlocks by mutableStateOf<List<RaWeb.Unlock>?>(null)
    var awards by mutableStateOf<RaWeb.Awards?>(null)
    var friends by mutableStateOf<List<RaWeb.Friend>?>(null)

    var progress by mutableStateOf<RaWeb.GameProgress?>(null)
    var boards by mutableStateOf<List<RaWeb.Leaderboard>?>(null)
    var comments by mutableStateOf<List<RaWeb.Comment>?>(null)
    var files by mutableStateOf<List<RaWeb.FileHash>?>(null)

    var contracts by mutableStateOf<List<Contracts.Contract>?>(null)
    var contractsNote by mutableStateOf<String?>(null)
    var standings by mutableStateOf<Map<Int, List<Contracts.Standing>>>(emptyMap())
    var showPast by mutableStateOf(false)
    val draft by lazy { Draft((view as? ContractView.New)?.player) }
}

@Composable
fun RaPage(state: AppState, place: RaPlace) {
    val account = RaAccount.current
    Box(Modifier.fillMaxSize().background(Look.Ground)) {
        key(place, account?.username, account?.webKey != null) {
            val webKey = account?.webKey
            when {
                account == null -> RaSignIn(state)
                webKey == null -> RaKey(state, account)
                place.view != null ->
                    when (place.view) {
                        is ContractView.One -> ContractPage(state, place.view.contract, webKey, account.username)
                        is ContractView.New -> NewContractPage(state, place, webKey, account.username)
                        ContractView.Receipts -> ReceiptPage(state, webKey, account.username)
                    }
                place.game != null -> RaGame(state, place, webKey, place.user ?: account.username, place.game)
                else -> RaProfile(state, place, webKey, account)
            }
        }
    }
}

private fun browse(url: String) = runCatching { Desktop.getDesktop().browse(URI(url)) }

suspend fun <T> ask(call: () -> T): Result<T> = withContext(Dispatchers.IO) { runCatching(call) }

// ---- signing in

@Composable
private fun RaSignIn(state: AppState) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        runCatching { first.requestFocus() }
        ask { state.client.raUsername() }.getOrNull()?.let { if (username.isBlank()) username = it }
    }

    fun signIn() {
        if (busy) return
        if (username.isBlank() || password.isEmpty()) {
            message = "Enter your RetroAchievements username and password."
            return
        }
        busy = true
        message = "Signing in…"
        scope.launch {
            val result = ask { RaAccount.signIn(username, password) }
            password = ""
            busy = false
            // When it worked, the next page takes over by itself
            result.onFailure { message = it.message ?: "Sign in didn't work." }
        }
    }
    Column(Modifier.width(860.dp).padding(horizontal = 48.dp, vertical = 40.dp), Arrangement.spacedBy(16.dp)) {
        Text("RetroAchievements", color = Look.Words, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text(
            "Earn achievements while you play on this PC, and see your profile here. Works for the consoles in RetroArch, and for GameCube and Wii. Not for Switch and 3DS: RetroAchievements doesn't have those.",
            color = Look.Quiet,
            fontSize = 16.sp,
            lineHeight = 23.sp,
        )
        Field(username, "RetroAchievements username", Modifier.width(420.dp).focusRequester(first)) { username = it }
        Field(password, "Password", Modifier.width(420.dp), secret = true) { password = it }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (busy) "Signing in…" else "Sign in", color = Look.Green) { signIn() }
            Pill("Cancel") { state.back() }
        }
        if (message.isNotBlank()) Text(message, color = Look.Lime, fontSize = 16.sp)
        Text("Your password isn't kept on this PC, only a sign-in key from RetroAchievements.", color = Look.Quiet, fontSize = 14.sp)
    }
}

@Composable
private fun RaKey(state: AppState, account: RaAccount.Account) {
    var value by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.width(860.dp).padding(horizontal = 48.dp, vertical = 40.dp), Arrangement.spacedBy(16.dp)) {
        Text("Signed in as ${account.username}", color = Look.Words, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text("Achievements now unlock while you play on this PC.", color = Look.Lime, fontSize = 17.sp)
        Text(
            "To show your profile here too, RetroAchievements needs your web API key, one time. Open its settings page, find \"Keys\", copy the Web API Key and paste it below with Ctrl + V.",
            color = Look.Quiet,
            fontSize = 16.sp,
            lineHeight = 23.sp,
        )
        Pill("Open the settings page") { browse("https://retroachievements.org/settings") }
        Field(value, "Web API key", Modifier.width(520.dp).focusRequester(first), secret = true) { value = it.trim() }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (busy) "Checking…" else "Save", color = Look.Green) {
                if (busy || value.isBlank()) return@Pill
                busy = true
                message = ""
                scope.launch {
                    val result = ask { RaWeb.profile(value, account.username) }
                    busy = false
                    result.onSuccess { RaAccount.set(account.copy(webKey = value)) }
                        .onFailure { message = "That didn't work: ${it.message ?: "no answer"}. Check the key and try again." }
                }
            }
            Pill("Not now") { state.back() }
            Pill("Sign out") { RaAccount.set(null) }
        }
        if (message.isNotBlank()) Text(message, color = Look.Lime, fontSize = 16.sp)
    }
}

// ---- a player's profile

@Composable
private fun RaProfile(state: AppState, place: RaPlace, webKey: String, account: RaAccount.Account) {
    val user = place.user ?: account.username
    val own = user.equals(account.username, true)
    LaunchedEffect(place) {
        if (place.profile != null) return@LaunchedEffect
        ask { RaWeb.profile(webKey, user) to RaWeb.recentlyPlayed(webKey, user) }.onSuccess { (profile, played) ->
            place.played = played
            place.profile = profile
        }.onFailure {
            // The key was changed on the website: ask for the new one
            if (it is RaWeb.ApiException && "key" in it.message.orEmpty()) RaAccount.set(account.copy(webKey = null))
            else place.problem = "Couldn't load the profile: ${it.message ?: "no connection"}"
        }
    }
    LaunchedEffect(place, place.tab) {
        when (place.tab) {
            1 -> if (place.unlocks == null) place.unlocks = ask { RaWeb.recentUnlocks(webKey, user) }.getOrDefault(emptyList())
            2 -> if (place.awards == null) place.awards = ask { RaWeb.awards(webKey, user) }.getOrDefault(RaWeb.Awards(0, 0, 0, 0, emptyList()))
            4 -> if (place.friends == null) place.friends = ask { RaWeb.friendList(webKey) }.getOrDefault(emptyList())
        }
    }
    if (own && place.tab == 3) KeepContractsFresh(place, webKey, user)
    val p = place.profile
    val rows = remember(place) { Rows(state, place) }
    rows.Select(p != null || place.problem != null)
    if (p == null) {
        Waiting(state, rows, place.problem)
        return
    }
    val last = place.played.firstOrNull { it.id == p.lastGameId } ?: place.played.firstOrNull()
    LazyColumn(Modifier.fillMaxSize(), place.list, PaddingValues(bottom = 60.dp)) {
        item {
            Header(state, last?.ingameUrl, p.picUrl) {
                Text(p.user, color = Look.Words, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                if (remember(p.user) { Contracts.isGayGuy(Contracts.cached(), p.user) }) GayGuyTag(18)
                if (p.memberSince.isNotBlank()) Text("Joined ${RaWeb.prettyDate(p.memberSince)}", color = Look.Quiet, fontSize = 15.sp)
                if (p.motto.isNotBlank()) Text(p.motto, color = Look.Words, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat("${p.hardcorePoints} Hardcore")
                    Stat("${p.softcorePoints} Softcore")
                    Stat("%.2f Retro Ratio".format(p.retroRatio))
                }
            }
        }
        if (p.richPresence.isNotBlank()) {
            item {
                Row(
                    Modifier.padding(horizontal = 48.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Look.Panel).padding(16.dp),
                    Arrangement.spacedBy(14.dp),
                    Alignment.CenterVertically,
                ) {
                    last?.let { Badge(state, it.iconUrl, 52) }
                    Column {
                        last?.let { Text(it.title, color = Look.Quiet, fontSize = 14.sp) }
                        Text(p.richPresence, color = Look.Lime, fontSize = 17.sp, lineHeight = 22.sp)
                    }
                }
            }
        }
        item {
            if (own) {
                rows.Tabs(listOf("Recently played", "Recent unlocks", "Awards", "Contracts", "Friends", "Account"), gold = 3)
            } else {
                rows.Tabs(listOf("Recently played", "Recent unlocks", "Awards")) {
                    Pill("Challenge to a contract", color = Gold.Bright, textColor = Gold.Ink) { state.openContracts(ContractView.New(user)) }
                }
            }
        }
        when (place.tab) {
            0 -> played(state, rows, place, user)
            1 -> unlocks(state, rows, place, user)
            2 -> awards(state, rows, place, user)
            3 -> contracts(state, rows, place, user)
            4 -> friends(state, rows, place)
            else -> item { Account(account) }
        }
    }
}

private fun LazyListScope.played(state: AppState, rows: Rows, place: RaPlace, user: String) {
    if (place.played.isEmpty()) item { Note("No games played yet.") }
    items(place.played, { "g" + it.id }) { g ->
        rows.Entry("g" + g.id, { state.openRa(user, g.id) }) {
            Badge(state, g.iconUrl, 72)
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text(g.title, color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(g.console, g.lastPlayed.ifBlank { null }?.let { "Last played ${RaWeb.prettyDate(it)}" }).joinToString("  ·  "), color = Look.Quiet, fontSize = 14.sp)
                if (g.possible > 0) {
                    Bar(g.achieved.toFloat() / g.possible)
                    Text("${g.achieved} of ${g.possible}  ·  ${100 * g.achieved / g.possible}%", color = Look.Words, fontSize = 14.sp)
                } else {
                    Text("No achievements for this game", color = Look.Quiet, fontSize = 14.sp)
                }
            }
        }
    }
}

private fun LazyListScope.unlocks(state: AppState, rows: Rows, place: RaPlace, user: String) {
    val unlocks = place.unlocks
    if (unlocks.isNullOrEmpty()) item { Note(if (unlocks == null) "Loading…" else "No achievements unlocked in the last 30 days.") }
    items(unlocks.orEmpty()) { u ->
        rows.Entry("u" + u.date + u.title, { state.openRa(user, u.gameId) }) {
            Badge(state, u.badgeUrl, 64)
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                Text(u.title, color = Look.Words, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(u.description, color = Look.Quiet, fontSize = 15.sp, lineHeight = 20.sp)
                Text("${u.gameTitle}  ·  ${u.points} points  ·  ${RaWeb.prettyDate(u.date)}" + if (u.hardcore) "  ·  Hardcore" else "", color = Look.Lime, fontSize = 14.sp)
            }
        }
    }
}

private fun LazyListScope.awards(state: AppState, rows: Rows, place: RaPlace, user: String) {
    val awards = place.awards
    if (awards == null) {
        item { Note("Loading…") }
        return
    }
    item {
        Row(Modifier.padding(horizontal = 48.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            Stat("${awards.total} awards")
            Stat("${awards.mastered} mastered")
            Stat("${awards.completed} completed")
            Stat("${awards.beaten} beaten")
        }
    }
    if (awards.list.isEmpty()) item { Note("No awards yet. Beat a game, or earn every achievement in one, to get the first.") }
    items(awards.list) { a ->
        rows.Entry("a" + a.date + a.title + a.kind, { if (a.gameId > 0) state.openRa(user, a.gameId) }) {
            Badge(state, a.iconUrl, 64)
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                Text(a.title, color = Look.Words, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(a.console, color = Look.Quiet, fontSize = 14.sp)
                Text("${a.kind}  ·  ${RaWeb.prettyDate(a.date)}", color = Look.Lime, fontSize = 14.sp)
            }
        }
    }
}

private fun LazyListScope.friends(state: AppState, rows: Rows, place: RaPlace) {
    val friends = place.friends
    if (friends.isNullOrEmpty()) item { Note(if (friends == null) "Loading your friends…" else "No friends yet. Follow people on retroachievements.org and they show up here.") }
    items(friends.orEmpty(), { "f" + it.user }) { f ->
        rows.Entry("f" + f.user, { state.openRa(f.user) }) {
            Badge(state, f.picUrl, 64)
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(f.user, color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    if (remember(f.user) { Contracts.isGayGuy(Contracts.cached(), f.user) }) GayGuyTag()
                }
                Text("${f.points} hardcore  ·  ${f.softcorePoints} softcore points", color = Look.Quiet, fontSize = 14.sp)
                val both = f.iFollow && f.followsMe
                Text(if (both) "Friends: you follow each other" else if (f.iFollow) "You follow them" else "Follows you", color = if (both) Look.Lime else Look.Quiet, fontSize = 14.sp)
            }
            Text("Profile ›", color = Look.Quiet, fontSize = 15.sp)
        }
    }
}

@Composable
private fun Account(account: RaAccount.Account) =
    Column(Modifier.padding(horizontal = 48.dp, vertical = 10.dp).width(860.dp), Arrangement.spacedBy(14.dp)) {
        Pill("Earn achievements on this PC: ${if (account.enabled) "On" else "Off"}") { RaAccount.set(account.copy(enabled = !account.enabled)) }
        Pill("Hardcore: ${if (account.hardcore) "On" else "Off"}") { RaAccount.set(account.copy(hardcore = !account.hardcore)) }
        Text(
            "Hardcore gives full points and counts on RetroAchievements' leaderboards. In return, the emulator doesn't let you load save states, rewind, slow down or use cheats. " +
                "Saving inside the game works as always. Only this PC can do hardcore: your phone and TV earn softcore.",
            color = Look.Quiet,
            fontSize = 15.sp,
            lineHeight = 21.sp,
        )
        Pill("Sign out of RetroAchievements") { RaAccount.set(null) }
    }

// ---- one game

@Composable
private fun RaGame(state: AppState, place: RaPlace, webKey: String, user: String, id: Int) {
    LaunchedEffect(place) {
        if (place.progress != null) return@LaunchedEffect
        ask { RaWeb.game(webKey, user, id) }.onSuccess { place.progress = it }.onFailure { place.problem = "Couldn't load this game: ${it.message ?: "no connection"}" }
    }
    LaunchedEffect(place, place.tab) {
        when (place.tab) {
            1 -> if (place.boards == null) place.boards = ask { RaWeb.leaderboards(webKey, id) }.getOrDefault(emptyList())
            2 -> if (place.comments == null) place.comments = ask { RaWeb.comments(webKey, id) }.getOrDefault(emptyList())
            3 -> if (place.files == null) place.files = ask { RaWeb.hashes(webKey, id) }.getOrDefault(emptyList())
        }
    }
    val g = place.progress
    val rows = remember(place) { Rows(state, place) }
    rows.Select(g != null || place.problem != null)
    if (g == null) {
        Waiting(state, rows, place.problem)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), place.list, PaddingValues(bottom = 60.dp)) {
        item {
            Header(state, g.ingameUrl, g.iconUrl) {
                Text(g.title, color = Look.Words, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val me = user.equals(RaAccount.current?.username, true)
                Text(g.console + if (me) "" else "  ·  $user's progress", color = Look.Quiet, fontSize = 15.sp)
                if (g.achievements.isNotEmpty()) Bar(g.earned.toFloat() / g.achievements.size)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat("${g.earned} of ${g.achievements.size} achievements")
                    Stat("${g.earnedPoints} of ${g.points} points")
                    if (g.players > 0) Stat("${g.players} players")
                }
            }
        }
        item { rows.Tabs(listOf("Achievements", "Leaderboards", "Comments", "Supported files")) }
        when (place.tab) {
            0 -> {
                if (g.achievements.isEmpty()) item { Note("This game has no achievements yet.") }
                items(g.achievements) { a ->
                    rows.Entry("a" + a.order + a.title, {}) {
                        Badge(state, if (a.earned != null) a.badgeUrl else a.lockedBadgeUrl, 64)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                            Text(a.title, color = Look.Words, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Text(a.description, color = Look.Quiet, fontSize = 15.sp, lineHeight = 20.sp)
                            Text("${a.points} points (${a.trueRatio})" + if (g.players > 0) "  ·  earned by ${a.awarded} of ${g.players} players, ${a.awardedHardcore} in hardcore" else "", color = Look.Quiet, fontSize = 14.sp)
                        }
                        a.earned?.let {
                            Column(horizontalAlignment = Alignment.End) {
                                Text("✓", color = Look.Lime, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                                Text(RaWeb.prettyDate(it), color = Look.Lime, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
            1 -> texts(rows, place.boards, "This game has no leaderboards.") { b -> Triple(b.title, b.description, (b.top?.let { "Top: $it  ·  " } ?: "") + (if (b.lowerIsBetter) "Lower" else "Higher") + " is better") }
            2 -> texts(rows, place.comments, "No comments yet.") { c -> Triple(c.user, c.text, RaWeb.prettyDate(c.date)) }
            else -> texts(rows, place.files, "No supported files listed.") { f -> Triple(f.name, "MD5: ${f.md5}", f.labels.joinToString()) }
        }
    }
}

private fun <T> LazyListScope.texts(rows: Rows, all: List<T>?, none: String, words: (T) -> Triple<String, String, String>) {
    if (all.isNullOrEmpty()) item { Note(if (all == null) "Loading…" else none) }
    items(all.orEmpty()) { one ->
        val (title, text, note) = words(one)
        rows.Entry(title + text, {}) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text(title, color = Look.Words, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                if (text.isNotBlank()) Text(text, color = Look.Quiet, fontSize = 15.sp, lineHeight = 21.sp)
                if (note.isNotBlank()) Text(note, color = Look.Lime, fontSize = 14.sp)
            }
        }
    }
}

// ---- pieces

/** The selectable parts of a page, and which of them is selected when it opens or comes back. */
class Rows(val state: AppState, val place: RaPlace) {
    private val first = FocusRequester()
    private val back = FocusRequester()

    @Composable
    fun Select(ready: Boolean) {
        LaunchedEffect(ready) {
            if (!ready) return@LaunchedEffect
            delay(60)
            if (place.opened == null || runCatching { back.requestFocus() }.isFailure) runCatching { first.requestFocus() }
            place.opened = null
        }
    }

    @Composable
    fun Tabs(names: List<String>, gold: Int = -1, more: @Composable () -> Unit = {}) {
        val scope = rememberCoroutineScope()
        Row(
            // The top of the page can't be selected, so reaching the tabs scrolls all the way up
            Modifier.padding(horizontal = 48.dp, vertical = 12.dp).onFocusChanged {
                if (it.hasFocus) scope.launch {
                    delay(200)
                    place.list.animateScrollToItem(0)
                }
            },
            Arrangement.spacedBy(8.dp),
        ) {
            names.forEachIndexed { i, name ->
                val on = i == place.tab
                Pill(name, if (on) Modifier.focusRequester(first) else Modifier, if (on) (if (i == gold) Gold.Bright else Look.Green) else Look.Raised, if (i != gold) Look.Words else if (on) Gold.Ink else Gold.Bright) { place.tab = i }
            }
            more()
            Pill("Back") { state.back() }
        }
    }

    @Composable
    fun BackPill() = Pill("Back", Modifier.focusRequester(first)) { state.back() }

    @Composable
    fun Entry(id: String, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) =
        Selectable(
            Modifier.padding(horizontal = 48.dp, vertical = 5.dp).fillMaxWidth().then(if (id == place.opened) Modifier.focusRequester(back) else Modifier),
            line = Look.Line,
            onClick = {
                place.opened = id
                onClick()
            },
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(18.dp), Alignment.CenterVertically, content)
        }
}

@Composable
private fun Waiting(state: AppState, rows: Rows, problem: String?) =
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(problem ?: "Loading…", color = Look.Quiet, fontSize = 17.sp)
        if (problem != null) rows.BackPill()
    }

/** The game's own picture, dimmed, with the picture and words over it. */
@Composable
private fun Header(state: AppState, banner: String?, picture: String, content: @Composable () -> Unit) =
    Box(Modifier.fillMaxWidth().height(230.dp)) {
        if (!banner.isNullOrBlank()) Picture(state.session, listOf(banner), Modifier.fillMaxSize().alpha(0.45f))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Look.Ground.copy(alpha = 0.3f), Look.Ground))))
        Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 20.dp), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
            Badge(state, picture, 128)
            Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) { content() }
        }
    }

@Composable
fun Badge(state: AppState, url: String, size: Int) =
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(8.dp)).background(Look.Raised)) { if (url.isNotBlank()) Picture(state.session, listOf(url), Modifier.fillMaxSize()) }

@Composable
private fun Stat(text: String) =
    Text(
        text,
        Modifier.clip(CircleShape).background(Look.Ground.copy(alpha = 0.7f)).border(1.dp, Look.Line, CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
        color = Look.Words,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
    )

@Composable
private fun Bar(fraction: Float) =
    Box(Modifier.fillMaxWidth().height(7.dp).clip(CircleShape).background(Look.Line)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(7.dp).clip(CircleShape).background(Look.Lime))
    }

@Composable
fun Note(text: String) = Text(text, Modifier.padding(horizontal = 48.dp, vertical = 14.dp), color = Look.Quiet, fontSize = 16.sp)
