package com.swordfish.lemuroid.app.tv.romm

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.composed
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import coil.compose.AsyncImage
import com.swordfish.lemuroid.lib.romm.RaWeb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Your RetroAchievements profile: points, retro ratio, what you're doing now, recently played games, recent
 * unlocks and awards. Pick a game for its achievements (with how many players earned each), leaderboards,
 * comments and the game files RetroAchievements supports. Opened by selecting your picture at the top of the
 * home screen.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
class RaProfileActivity : ComponentActivity() {
    @javax.inject.Inject
    lateinit var retrogradeDb: com.swordfish.lemuroid.lib.library.db.RetrogradeDatabase

    override fun onCreate(savedInstanceState: Bundle?) {
        dagger.android.AndroidInjection.inject(this)
        super.onCreate(savedInstanceState)
        PhoneUi.apply(this)
        val account = RetroAchievementsAccount.load(this)
        if (account == null) {
            finish()
            return
        }
        setContent { Root(account.username) }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        UiSounds.onKey(this, event)
        return when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A ->
                super.dispatchKeyEvent(KeyEvent(event.downTime, event.eventTime, event.action, KeyEvent.KEYCODE_DPAD_CENTER, event.repeatCount))
            KeyEvent.KEYCODE_BUTTON_B -> {
                if (event.action == KeyEvent.ACTION_UP) onBackPressedDispatcher.onBackPressed()
                true
            }
            else -> super.dispatchKeyEvent(event)
        }
    }

    @Composable
    private fun Root(user: String) {
        var key by remember { mutableStateOf(RaWeb.apiKey(this)) }
        var gameId by remember { mutableStateOf<Int?>(null) }
        // Opened from a contract notice: straight to that contract
        val wanted = remember { intent.getIntExtra(ContractNotices.EXTRA_CONTRACT, -1) }
        var contract by remember {
            mutableStateOf(if (wanted > 0) Contracts.cached(this@RaProfileActivity).firstOrNull { it.collectionId == wanted } else null)
        }
        LaunchedEffect(wanted) {
            if (wanted > 0 && contract == null) {
                contract =
                    withContext(Dispatchers.IO) { runCatching { Contracts.fetch(this@RaProfileActivity) }.getOrNull() }
                        ?.firstOrNull { it.collectionId == wanted }
            }
        }
        var creating by remember { mutableStateOf(false) }
        // Someone else's profile (a friend), and who a new contract starts with
        var viewing by remember { mutableStateOf<String?>(null) }
        var challenge by remember { mutableStateOf<String?>(null) }
        var receipt by remember { mutableStateOf(false) }
        // Coming back to the profile from a contract page lands on the Contracts tab
        var profileTab by remember { mutableStateOf(if (wanted > 0) 3 else 0) }
        BackHandler(enabled = gameId != null || contract != null || creating || viewing != null || receipt) {
            when {
                receipt -> receipt = false
                creating -> creating = false
                contract != null -> contract = null
                gameId != null -> gameId = null
                else -> viewing = null
            }
        }
        Box(Modifier.fillMaxSize().background(Ground)) {
            val k = key
            when {
                k == null -> KeySetup(user) { key = it }
                creating ->
                    CreateContractScreen(k, user, challenge) { made ->
                        creating = false
                        challenge = null
                        viewing = null
                        profileTab = 3
                        if (made != null) contract = made
                    }
                receipt -> ReceiptScreen(k, user) { receipt = false }
                contract != null -> ContractScreen(k, user, contract!!) { contract = null }
                gameId != null -> GameScreen(k, viewing ?: user, gameId!!)
                viewing != null ->
                    androidx.compose.runtime.key(viewing) {
                        ProfileScreen(
                            k,
                            viewing!!,
                            me = user,
                            initialTab = 0,
                            onTab = {},
                            onKeyRejected = { key = null },
                            onCreateContract = {
                                challenge = viewing
                                creating = true
                            },
                            onContract = { contract = it },
                            onFriend = { viewing = it },
                        ) { gameId = it }
                    }
                else ->
                    ProfileScreen(
                        k,
                        user,
                        me = user,
                        initialTab = profileTab,
                        onTab = { profileTab = it },
                        onKeyRejected = { key = null },
                        onCreateContract = { creating = true },
                        onContract = { contract = it },
                        onFriend = { viewing = it },
                        onReceipt = { receipt = true },
                    ) { gameId = it }
            }
        }
    }

    // ---- web API key

    @Composable
    private fun KeySetup(
        user: String,
        onSaved: (String) -> Unit,
    ) {
        var value by remember { mutableStateOf("") }
        var status by remember { mutableStateOf<String?>(null) }
        var checking by remember { mutableStateOf(false) }
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        LaunchedEffect(checking) {
            if (!checking) return@LaunchedEffect
            val result = withContext(Dispatchers.IO) { runCatching { RaWeb.profile(value.trim(), user) } }
            checking = false
            if (result.isSuccess) {
                RaWeb.setApiKey(this@RaProfileActivity, value)
                onSaved(value.trim())
            } else {
                status = "That key didn't work: ${result.exceptionOrNull()?.message ?: "no answer"}. Check it and try again."
            }
        }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 36.dp).widthIn(max = 760.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Your RetroAchievements profile", color = TextColor, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(
                "To show your stats, RetroAchievements needs your web API key (one time only). On retroachievements.org, " +
                    "sign in as $user, open Settings, and copy the key under \"Keys\" (Web API Key). Paste or type it here.",
                color = Quiet,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            )
            var focused by remember { mutableStateOf(false) }
            BasicTextField(
                value = value,
                onValueChange = { value = it.trim() },
                singleLine = true,
                textStyle = TextStyle(color = TextColor, fontSize = 17.sp),
                cursorBrush = SolidColor(Lime),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(first)
                        .onFocusChanged { focused = it.isFocused }
                        .border(2.dp, if (focused) Lime else Line, RoundedCornerShape(10.dp))
                        .clip(RoundedCornerShape(10.dp))
                        .background(Raised)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
            )
            status?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 14.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Chip(if (checking) "Checking…" else "Save", highlight = true) { if (value.isNotBlank() && !checking) checking = true }
                Chip("Cancel") { finish() }
            }
        }
    }

    // ---- profile

    private class ProfileData(
        val profile: RaWeb.Profile,
        val played: List<RaWeb.PlayedGame>,
    )

    @Composable
    private fun ProfileScreen(
        key: String,
        user: String,
        me: String,
        initialTab: Int,
        onTab: (Int) -> Unit,
        onKeyRejected: () -> Unit,
        onCreateContract: () -> Unit,
        onContract: (Contracts.Contract) -> Unit,
        onFriend: (String) -> Unit,
        onReceipt: () -> Unit = {},
        onGame: (Int) -> Unit,
    ) {
        val own = user.equals(me, ignoreCase = true)
        var friends by remember { mutableStateOf<List<RaWeb.Friend>?>(null) }
        var data by remember { mutableStateOf<ProfileData?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var tab by remember { mutableStateOf(initialTab) }
        var contracts by remember { mutableStateOf<List<Contracts.Contract>?>(null) }
        var contractsNote by remember { mutableStateOf<String?>(null) }
        var standings by remember { mutableStateOf<Map<Int, List<Contracts.Standing>>>(emptyMap()) }
        var showPast by remember { mutableStateOf(false) }
        val askNotifications =
            androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
        // Contracts: refreshed every minute while the tab is open, so the bars move
        LaunchedEffect(tab) {
            onTab(tab)
            if (tab != 3 || !own) return@LaunchedEffect
            // So contract requests and answers can reach you as notifications
            if (!ContractNotices.canNotify(this@RaProfileActivity)) {
                runCatching { askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
            }
            while (true) {
                withContext(Dispatchers.IO) { runCatching { Contracts.fetch(this@RaProfileActivity) } }
                    .onSuccess {
                        contracts = it
                        contractsNote = null
                    }
                    .onFailure {
                        if (contracts == null) contracts = Contracts.cached(this@RaProfileActivity)
                        contractsNote = "Couldn't reach your RomM server: ${it.message ?: "no connection"}"
                    }
                val list = contracts.orEmpty()
                standings =
                    withContext(Dispatchers.IO) {
                        list.filter { it.started && !it.past }.associate { c ->
                            val st = runCatching { Contracts.standings(key, c) }.getOrDefault(emptyList())
                            Contracts.checkFinish(this@RaProfileActivity, c, st)
                            c.collectionId to st
                        }
                    }
                kotlinx.coroutines.delay(60_000)
            }
        }
        var unlocks by remember { mutableStateOf<List<RaWeb.Unlock>?>(null) }
        var awards by remember { mutableStateOf<RaWeb.Awards?>(null) }
        val firstTab = remember { FocusRequester() }

        LaunchedEffect(Unit) {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching { ProfileData(RaWeb.profile(key, user), RaWeb.recentlyPlayed(key, user)) }
                }
            result.onSuccess { data = it }.onFailure {
                if (it is RaWeb.ApiException && it.message?.contains("key") == true) {
                    RaWeb.setApiKey(this@RaProfileActivity, null)
                    onKeyRejected()
                } else {
                    error = "Couldn't load your profile: ${it.message ?: "no connection"}"
                }
            }
        }
        LaunchedEffect(tab) {
            if (tab == 1 && unlocks == null) unlocks = withContext(Dispatchers.IO) { runCatching { RaWeb.recentUnlocks(key, user) }.getOrDefault(emptyList()) }
            if (tab == 2 && awards == null) awards = withContext(Dispatchers.IO) { runCatching { RaWeb.awards(key, user) }.getOrNull() }
            if (tab == 4 && friends == null) friends = withContext(Dispatchers.IO) { runCatching { RaWeb.friendList(key) }.getOrDefault(emptyList()) }
        }
        LaunchedEffect(data != null) { if (data != null) runCatching { firstTab.requestFocus() } }

        val d = data
        if (d == null) {
            Message(error ?: "Loading your RetroAchievements profile…")
            return
        }
        val p = d.profile
        val lastGame = d.played.firstOrNull { it.id == p.lastGameId } ?: d.played.firstOrNull()
        // The top of the page (picture, stats) can't be selected, so reaching the tabs scrolls all the way up
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val toTop: () -> Unit = {
            scope.launch {
                // After the list's own scroll to the focused tab, which would otherwise cancel this one
                kotlinx.coroutines.delay(250)
                listState.animateScrollToItem(0)
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
            item {
                Header(lastGame?.ingameUrl) {
                    AsyncImage(
                        model = p.picUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(112.dp).clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.width(20.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(p.user, color = TextColor, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        if (remember(p.user) { Contracts.isGayGuy(Contracts.cached(this@RaProfileActivity), p.user) }) GayGuyTag(fontSize = 18.sp)
                        if (p.memberSince.isNotBlank()) Text("Joined ${RaWeb.prettyDate(p.memberSince)}", color = Quiet, fontSize = 13.sp)
                        if (p.motto.isNotBlank()) Text(p.motto, color = TextColor, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("${p.hardcorePoints} Hardcore")
                            Stat("${p.softcorePoints} Softcore")
                            Stat("%.2f Retro Ratio".format(p.retroRatio))
                        }
                    }
                }
            }
            if (p.richPresence.isNotBlank()) {
                item {
                    Row(
                        Modifier
                            .padding(horizontal = 48.dp, vertical = 8.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Panel)
                            .border(1.dp, Line, RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        lastGame?.let {
                            AsyncImage(it.iconUrl, null, Modifier.size(52.dp).clip(RoundedCornerShape(6.dp)))
                            Spacer(Modifier.width(14.dp))
                        }
                        Column {
                            lastGame?.let { Text(it.title, color = Quiet, fontSize = 12.sp) }
                            Text(p.richPresence, color = Lime, fontSize = 16.sp, lineHeight = 21.sp)
                        }
                    }
                }
            }
            item {
                if (own) {
                    Tabs(listOf("Recently played", "Recent unlocks", "Awards", "Contracts", "Friends"), tab, firstTab, toTop, goldIndex = 3) { tab = it }
                } else {
                    Tabs(listOf("Recently played", "Recent unlocks", "Awards", "Challenge to a contract"), tab, firstTab, toTop, goldIndex = 3) {
                        if (it == 3) onCreateContract() else tab = it
                    }
                }
            }
            when (tab) {
                0 -> playedRows(d.played, onGame)
                1 -> unlockRows(unlocks, onGame)
                2 -> awardRows(awards, onGame)
                3 ->
                    if (own) {
                        contractRows(
                            contracts,
                            standings,
                            contractsNote,
                            user,
                            showPast,
                            { showPast = !showPast },
                            onCreateContract,
                            onReceipt,
                            onContract,
                        )
                    }
                else -> friendRows(friends, onFriend)
            }
        }
    }

    private fun LazyListScope.playedRows(
        games: List<RaWeb.PlayedGame>,
        onGame: (Int) -> Unit,
    ) {
        if (games.isEmpty()) item { Note("No games played yet.") }
        items(games, key = { "g" + it.id }) { g ->
            Entry(onClick = { onGame(g.id) }) {
                AsyncImage(g.iconUrl, null, Modifier.size(72.dp).clip(RoundedCornerShape(6.dp)))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(g.title, color = TextColor, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(g.console, color = Quiet, fontSize = 13.sp)
                    if (g.lastPlayed.isNotBlank()) Text("Last played ${RaWeb.prettyDate(g.lastPlayed)}", color = Quiet, fontSize = 13.sp)
                    if (g.possible > 0) {
                        Progress(g.achieved.toFloat() / g.possible)
                        Text(
                            "${g.achieved}/${g.possible} · ${"%.2f".format(100f * g.achieved / g.possible)}%",
                            color = TextColor,
                            fontSize = 13.sp,
                        )
                    } else {
                        Text("No achievements for this game", color = Quiet, fontSize = 13.sp)
                    }
                }
            }
        }
    }

    private fun LazyListScope.unlockRows(
        unlocks: List<RaWeb.Unlock>?,
        onGame: (Int) -> Unit,
    ) {
        when {
            unlocks == null -> item { Note("Loading…") }
            unlocks.isEmpty() -> item { Note("No achievements unlocked in the last 30 days.") }
            else ->
                items(unlocks) { u ->
                    Entry(onClick = { onGame(u.gameId) }) {
                        AsyncImage(u.badgeUrl, null, Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)))
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(u.title, color = TextColor, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(u.description, color = Quiet, fontSize = 13.sp, lineHeight = 17.sp)
                            Text(
                                "${u.gameTitle} · ${u.points} points · ${RaWeb.prettyDate(u.date)}" + if (u.hardcore) " · Hardcore" else "",
                                color = Lime,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
        }
    }

    private fun LazyListScope.awardRows(
        awards: RaWeb.Awards?,
        onGame: (Int) -> Unit,
    ) {
        if (awards == null) {
            item { Note("Loading…") }
            return
        }
        item {
            Row(Modifier.padding(horizontal = 48.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat("${awards.total} awards")
                Stat("${awards.mastered} mastered")
                Stat("${awards.completed} completed")
                Stat("${awards.beaten} beaten")
            }
        }
        if (awards.list.isEmpty()) item { Note("No awards yet. Beat or finish every achievement in a game to earn one.") }
        items(awards.list) { a ->
            Entry(onClick = { if (a.gameId > 0) onGame(a.gameId) }) {
                AsyncImage(a.iconUrl, null, Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(a.title, color = TextColor, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(a.console, color = Quiet, fontSize = 13.sp)
                    Text("${a.kind} · ${RaWeb.prettyDate(a.date)}", color = Lime, fontSize = 13.sp)
                }
            }
        }
    }

    // ---- friends (people you follow on RetroAchievements, and people who follow you)

    private fun LazyListScope.friendRows(
        friends: List<RaWeb.Friend>?,
        onFriend: (String) -> Unit,
    ) {
        when {
            friends == null -> item { Note("Loading your friends…") }
            friends.isEmpty() -> item { Note("No friends yet. Follow people on retroachievements.org and they show up here.") }
            else ->
                items(friends, key = { "f" + it.user }) { f ->
                    Entry(onClick = { onFriend(f.user) }) {
                        AsyncImage(f.picUrl, null, Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)))
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(f.user, color = TextColor, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                if (remember(f.user) { Contracts.isGayGuy(Contracts.cached(this@RaProfileActivity), f.user) }) {
                                    Spacer(Modifier.width(10.dp))
                                    GayGuyTag()
                                }
                            }
                            Text("${f.points} hardcore · ${f.softcorePoints} softcore points", color = Quiet, fontSize = 13.sp)
                            Text(
                                when {
                                    f.iFollow && f.followsMe -> "Friends: you follow each other"
                                    f.iFollow -> "You follow them"
                                    else -> "Follows you"
                                },
                                color = if (f.iFollow && f.followsMe) Lime else Quiet,
                                fontSize = 12.sp,
                            )
                        }
                        Text("Profile ›", color = Quiet, fontSize = 14.sp)
                    }
                }
        }
    }

    // ---- contracts

    private fun LazyListScope.contractRows(
        contracts: List<Contracts.Contract>?,
        standings: Map<Int, List<Contracts.Standing>>,
        note: String?,
        user: String,
        showPast: Boolean,
        onTogglePast: () -> Unit,
        onCreate: () -> Unit,
        onReceipt: () -> Unit,
        onContract: (Contracts.Contract) -> Unit,
    ) {
        val past = contracts.orEmpty().filter { it.past && it.involves(user) }
        item {
            Row(Modifier.padding(horizontal = 48.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Chip("+ Create contract", gold = true, highlight = true) { onCreate() }
                Chip("Send receipt", gold = true) { onReceipt() }
                Chip(if (showPast) "Hide past contracts" else "Past contracts (${past.size})", highlight = showPast) { onTogglePast() }
            }
        }
        item {
            Note("Challenge friends: who gets furthest in a game before time runs out wins the payout. When it's over, send the loser a receipt.")
        }
        note?.let { item { Note(it) } }
        when {
            contracts == null -> item { Note("Loading contracts…") }
            else -> {
                val current = contracts.filterNot { it.past }
                val mine = current.filter { it.involves(user) }
                val others = current.filterNot { it.involves(user) }
                if (current.isEmpty()) item { Note("No open contracts. Create one to challenge your friends.") }
                items(mine, key = { "c" + it.collectionId }) { c -> ContractEntry(c, standings[c.collectionId], user) { onContract(c) } }
                if (others.isNotEmpty()) {
                    item { Note("Other contracts on your server") }
                    items(others, key = { "o" + it.collectionId }) { c -> ContractEntry(c, standings[c.collectionId], user) { onContract(c) } }
                }
                if (showPast) {
                    item { Note("PAST CONTRACTS") }
                    if (past.isEmpty()) item { Note("No past contracts yet.") }
                    items(past.sortedByDescending { maxOf(it.end, it.cancelledAt, it.created) }, key = { "p" + it.collectionId }) { c ->
                        ContractEntry(c, standings[c.collectionId], user) { onContract(c) }
                    }
                }
            }
        }
    }

    @Composable
    private fun ContractEntry(
        c: Contracts.Contract,
        standings: List<Contracts.Standing>?,
        user: String,
        onClick: () -> Unit,
    ) {
        Entry(onClick = onClick) {
            ContractCover(c.cover, Modifier.width(66.dp).height(88.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(c.game, color = TextColor, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Contracts.versus(c, user), color = Quiet, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                when {
                    c.awaitingAnswerFrom(user) ->
                        Text("You're invited: open it to accept or decline", color = Contracts.Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    c.pending ->
                        Text("Waiting for ${c.waitingOn.joinToString(", ")} to answer", color = Quiet, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        Contracts.timeLeft(c),
                        color = if (c.active) Contracts.Gold else Quiet,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text("  ·  Payout: ${c.reward.ifBlank { "Bragging rights" }}", color = TextColor, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val leader = standings?.firstOrNull()?.takeIf { it.score > 0 }
                standings?.take(4)?.forEach { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (s.user.equals(user, ignoreCase = true)) "You" else s.user,
                            color = if (s === leader) Contracts.Gold else TextColor,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(120.dp),
                        )
                        Box(Modifier.weight(1f)) { ContractBar(s.fraction, s === leader) }
                        Text("${s.score}/${s.total}", color = Quiet, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp).width(64.dp))
                    }
                }
            }
        }
    }

    /** A game's cover with the gold contract border. */
    @Composable
    private fun ContractCover(
        url: String?,
        modifier: Modifier,
    ) {
        Box(
            modifier
                .border(3.dp, Contracts.Gold, RoundedCornerShape(8.dp))
                .padding(3.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Raised),
        ) {
            if (!url.isNullOrBlank()) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }

    private suspend fun localGame(romId: Int): com.swordfish.lemuroid.lib.library.db.entity.Game? =
        withContext(Dispatchers.IO) {
            runCatching { retrogradeDb.gameDao().listAll().firstOrNull { RommSync.romId(it) == romId } }.getOrNull()
        }

    @Composable
    private fun ContractScreen(
        key: String,
        user: String,
        contract: Contracts.Contract,
        onBack: () -> Unit,
    ) {
        var current by remember(contract.collectionId) { mutableStateOf(contract) }
        var standings by remember(contract.collectionId) { mutableStateOf<List<Contracts.Standing>?>(null) }
        var status by remember(contract.collectionId) { mutableStateOf<String?>(null) }
        var confirmCancel by remember(contract.collectionId) { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var tick by remember { mutableStateOf(0) }
        var refresh by remember { mutableStateOf(0) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val first = remember { FocusRequester() }
        LaunchedEffect(contract.collectionId, refresh) {
            while (true) {
                // Fresh answers from the server, then everyone's progress once it has started
                withContext(Dispatchers.IO) { runCatching { Contracts.fetch(this@RaProfileActivity) } }.getOrNull()
                    ?.firstOrNull { it.collectionId == contract.collectionId }
                    ?.let { current = it }
                if (current.started) {
                    standings = withContext(Dispatchers.IO) { runCatching { Contracts.standings(key, current) }.getOrNull() } ?: standings
                    // Someone hit 100%: end it now for everyone
                    val now = standings
                    if (now != null && withContext(Dispatchers.IO) { Contracts.checkFinish(this@RaProfileActivity, current, now) }) {
                        withContext(Dispatchers.IO) { runCatching { Contracts.fetch(this@RaProfileActivity) } }.getOrNull()
                            ?.firstOrNull { it.collectionId == contract.collectionId }
                            ?.let { current = it }
                        standings = withContext(Dispatchers.IO) { runCatching { Contracts.standings(key, current) }.getOrNull() } ?: standings
                    }
                }
                kotlinx.coroutines.delay(30_000)
            }
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        // The countdown moves every second
        LaunchedEffect(Unit) {
            while (true) {
                kotlinx.coroutines.delay(1_000)
                tick++
            }
        }
        val c = current
        // Someone already has progress: shown before accepting
        var headStart by remember(contract.collectionId) { mutableStateOf<Map<String, Contracts.Progress>?>(null) }
        var acceptAnyway by remember(contract.collectionId) { mutableStateOf(false) }

        fun answer(accept: Boolean) {
            if (busy) return
            busy = true
            scope.launch {
                var mine: Contracts.Progress? = null
                if (accept) {
                    // Check whether anyone already has progress: if so, show it and ask first
                    val found =
                        withContext(Dispatchers.IO) {
                            runCatching { Contracts.startingProgress(key, c.raGameId, listOf(user) + c.participants) }
                        }
                    val progress = found.getOrNull()
                    if (progress == null) {
                        status = "Couldn't check everyone's progress on RetroAchievements. Try again."
                        busy = false
                        return@launch
                    }
                    mine = progress.entries.firstOrNull { it.key.equals(user, ignoreCase = true) }?.value
                    if (!acceptAnyway && progress.values.any { !it.fresh }) {
                        headStart = progress
                        busy = false
                        return@launch
                    }
                }
                acceptAnyway = false
                headStart = null
                withContext(Dispatchers.IO) { runCatching { Contracts.answer(this@RaProfileActivity, c, user, accept, mine) } }
                    .onSuccess {
                        status = null
                        refresh++
                    }
                    .onFailure { status = "Couldn't send your answer: ${it.message ?: "no connection"}" }
                busy = false
            }
        }

        Row(
            Modifier.fillMaxSize().verticalScrollable().padding(horizontal = 48.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ContractStamp()
                ContractCover(c.cover, Modifier.width(190.dp).height(254.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                androidx.compose.runtime.key(tick) { ContractDetails(c, standings, user) }
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (c.awaitingAnswerFrom(user)) {
                        Chip(if (busy) "Sending…" else "Accept contract", gold = true, highlight = true, modifier = Modifier.focusRequester(first)) {
                            answer(true)
                        }
                        Chip("Decline") { answer(false) }
                    }
                    // The game's page: pick a save, download it if needed, play
                    Chip(
                        "Open game",
                        gold = c.started,
                        highlight = c.started,
                        modifier = if (c.awaitingAnswerFrom(user)) Modifier else Modifier.focusRequester(first),
                    ) {
                        scope.launch {
                            val game = localGame(c.romId)
                            if (game == null) {
                                status = "This game isn't in your library on this device yet. Refresh the library from Settings, then try again."
                            } else {
                                GameDetailActivity.launch(this@RaProfileActivity, game)
                            }
                        }
                    }
                    if (c.finished && !c.paid && c.participants.any { it.equals(user, ignoreCase = true) }) {
                        Chip(if (busy) "Saving…" else "Mark as paid") {
                            if (busy) return@Chip
                            busy = true
                            scope.launch {
                                withContext(Dispatchers.IO) { runCatching { Contracts.markPaid(this@RaProfileActivity, c, user) } }
                                    .onSuccess { refresh++ }
                                    .onFailure { status = "Couldn't mark it paid: ${it.message ?: "no connection"}" }
                                busy = false
                            }
                        }
                    }
                    if (c.cancelableBy(user)) {
                        Chip("Cancel contract") { confirmCancel = true }
                    }
                    Chip("Back") { onBack() }
                }
                if (c.pending && c.isCreator(user)) {
                    Text(
                        "The clock starts when everyone has answered.",
                        color = Quiet,
                        fontSize = 13.sp,
                    )
                }
                status?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 14.sp) }
            }
        }

        // Someone has a head start: show where everyone is, then accept anyway or decline
        headStart?.let { progress ->
            val go = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { go.requestFocus() } }
            androidx.compose.ui.window.Dialog(onDismissRequest = { headStart = null }) {
                Column(
                    Modifier
                        .width(600.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Ground)
                        .border(2.dp, Contracts.Gold, RoundedCornerShape(16.dp))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Heads up: someone has a head start", color = TextColor, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    StartingProgressList(progress, user)
                    Text(
                        "Achievements already earned don't count again, so only new unlocks during the contract score. " +
                            "Someone further along may still know the game better.",
                        color = Quiet,
                        fontSize = 13.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Chip("Accept anyway", gold = true, highlight = true, modifier = Modifier.focusRequester(go)) {
                            headStart = null
                            acceptAnyway = true
                            answer(true)
                        }
                        Chip("Decline") {
                            headStart = null
                            answer(false)
                        }
                        Chip("Back") { headStart = null }
                    }
                }
            }
        }

        // Calling it off early
        if (confirmCancel) {
            val keep = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { keep.requestFocus() } }
            androidx.compose.ui.window.Dialog(onDismissRequest = { confirmCancel = false }) {
                Column(
                    Modifier
                        .width(560.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Ground)
                        .border(2.dp, Color(0xFFC62828), RoundedCornerShape(16.dp))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("Cancel this contract?", color = TextColor, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (c.started) {
                            "Are you sure you want to cancel? You will be considered a gay guy for 1 month."
                        } else {
                            "Nothing's started yet, so calling it off now is free."
                        },
                        color = TextColor,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                    )
                    Text("Everyone in the contract will see that you called it off.", color = Quiet, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Chip("Keep the contract", gold = true, highlight = true, modifier = Modifier.focusRequester(keep)) { confirmCancel = false }
                        Chip(if (busy) "Cancelling…" else "Yes, cancel it", danger = true) {
                            if (busy) return@Chip
                            busy = true
                            scope.launch {
                                val removed = c.isCreator(user) && c.accepted.isEmpty()
                                withContext(Dispatchers.IO) { runCatching { Contracts.cancel(this@RaProfileActivity, c, user) } }
                                    .onSuccess {
                                        confirmCancel = false
                                        if (removed) onBack() else refresh++
                                    }
                                    .onFailure {
                                        confirmCancel = false
                                        status = "Couldn't cancel it: ${it.message ?: "no connection"}"
                                    }
                                busy = false
                            }
                        }
                    }
                }
            }
        }
    }

    /** Each person's progress in the game: "You: 12 of 70 achievements (45 of 400 points)". */
    @Composable
    private fun StartingProgressList(
        progress: Map<String, Contracts.Progress>,
        user: String,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            progress.forEach { (who, p) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (who.equals(user, ignoreCase = true)) "You" else who,
                        color = TextColor,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(160.dp),
                    )
                    Text(p.describe(), color = if (p.fresh) Lime else Contracts.Gold, fontSize = 15.sp)
                }
                if (p.total > 0) {
                    Box(Modifier.padding(start = 160.dp).width(260.dp)) { ContractBar(p.earned.toFloat() / p.total, !p.fresh) }
                }
            }
        }
    }

    // ---- receipts for finished contracts

    @Composable
    private fun ReceiptScreen(
        key: String,
        user: String,
        onBack: () -> Unit,
    ) {
        var candidates by remember { mutableStateOf<List<ContractReceipt.Line>?>(null) }
        val chosen = remember { androidx.compose.runtime.mutableStateListOf<Int>() }
        var picture by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
        var savedUri by remember { mutableStateOf<android.net.Uri?>(null) }
        var status by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var reload by remember { mutableStateOf(0) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val first = remember { FocusRequester() }

        LaunchedEffect(reload) {
            candidates = null
            candidates =
                withContext(Dispatchers.IO) {
                    val all = runCatching { Contracts.fetch(this@RaProfileActivity) }.getOrElse { Contracts.cached(this@RaProfileActivity) }
                    // Finished, not paid yet, and you were in it
                    all.filter { c -> c.finished && !c.paid && c.participants.any { it.equals(user, ignoreCase = true) } }
                        .sortedByDescending { it.end }
                        .map { c -> ContractReceipt.Line(c, runCatching { Contracts.standings(key, c) }.getOrDefault(emptyList())) }
                }
            kotlinx.coroutines.delay(100)
            runCatching { first.requestFocus() }
        }

        val shown = picture
        if (shown != null) {
            // ---- the receipt, with what you can do with it
            val lines = candidates.orEmpty().filter { it.contract.collectionId in chosen }
            val losers = lines.flatMap { it.losers }.distinctBy { it.lowercase() }
            LaunchedEffect(shown) { runCatching { first.requestFocus() } }
            Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Box(Modifier.width(440.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    androidx.compose.foundation.Image(
                        bitmap = shown.asImageBitmap(),
                        contentDescription = "Contract receipt",
                        modifier = Modifier.fillMaxWidth(),
                        contentScale = ContentScale.FillWidth,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Your receipt", color = TextColor, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${lines.size} contract${if (lines.size == 1) "" else "s"}, billed to ${losers.joinToString(", ").ifBlank { "nobody" }}.",
                        color = Quiet,
                        fontSize = 15.sp,
                    )
                    val canShare = remember { ContractReceipt.canShare(this@RaProfileActivity) }
                    val canSave = remember { ContractReceipt.canSave(this@RaProfileActivity) }
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (canShare) {
                            Chip("Send to ${losers.firstOrNull() ?: "loser"}", gold = true, highlight = true, modifier = Modifier.focusRequester(first)) {
                                scope.launch {
                                    val uri =
                                        savedUri ?: withContext(Dispatchers.IO) {
                                            runCatching { ContractReceipt.save(this@RaProfileActivity, shown, ContractReceipt.number(lines)) }.getOrNull()
                                        }
                                    if (uri == null) {
                                        status = "Couldn't save the picture to send it."
                                    } else {
                                        savedUri = uri
                                        runCatching { ContractReceipt.share(this@RaProfileActivity, uri, losers) }
                                            .onFailure { status = "Couldn't open sharing: ${it.message}" }
                                    }
                                }
                            }
                        }
                        if (canSave) {
                            Chip(if (savedUri != null) "Saved ✓" else "Save image", modifier = if (canShare) Modifier else Modifier.focusRequester(first)) {
                                if (savedUri != null) return@Chip
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        runCatching { ContractReceipt.save(this@RaProfileActivity, shown, ContractReceipt.number(lines)) }
                                    }.onSuccess {
                                        savedUri = it
                                        status = "Saved to your pictures, in the RomM TV album."
                                    }.onFailure { status = "Couldn't save it: ${it.message}" }
                                }
                            }
                        }
                        Chip(
                            if (busy) "Saving…" else "Mark as paid",
                            modifier = if (!canShare && !canSave) Modifier.focusRequester(first) else Modifier,
                        ) {
                            if (busy) return@Chip
                            busy = true
                            scope.launch {
                                val result =
                                    withContext(Dispatchers.IO) {
                                        runCatching { lines.forEach { Contracts.markPaid(this@RaProfileActivity, it.contract, user) } }
                                    }
                                busy = false
                                result.onSuccess {
                                    picture = null
                                    savedUri = null
                                    chosen.clear()
                                    status = "Marked as paid. Those contracts won't show up for receipts anymore."
                                    reload++
                                }.onFailure { status = "Couldn't mark it paid: ${it.message ?: "no connection"}" }
                            }
                        }
                        Chip("Back") {
                            picture = null
                            savedUri = null
                        }
                    }
                    if (!canSave) {
                        Note("Saving and sending the picture works on phones and handhelds. On the TV you can show it off, or mark it paid.")
                    }
                    status?.let { Text(it, color = Lime, fontSize = 14.sp) }
                }
            }
            return
        }

        // ---- choosing contracts
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 48.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text("SEND A RECEIPT", color = Contracts.Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("Which contracts are owed?", color = TextColor, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Finished contracts that haven't been paid. Pick one or more and RomM TV makes an official receipt to send the loser.",
                    color = Quiet,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
                status?.let { Text(it, color = Lime, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Chip(
                        if (busy) "Making it…" else "Make receipt (${chosen.size})",
                        gold = true,
                        highlight = chosen.isNotEmpty(),
                        modifier = Modifier.focusRequester(first),
                    ) {
                        val lines = candidates.orEmpty().filter { it.contract.collectionId in chosen }
                        if (lines.isEmpty()) {
                            status = "Pick at least one contract."
                            return@Chip
                        }
                        busy = true
                        scope.launch {
                            picture = withContext(Dispatchers.Default) { runCatching { ContractReceipt.render(lines, user, com.swordfish.lemuroid.lib.romm.RommSession(this@RaProfileActivity).serverUrl) }.getOrNull() }
                            busy = false
                            if (picture == null) status = "Couldn't make the receipt."
                        }
                    }
                    Chip("Back") { onBack() }
                }
                Spacer(Modifier.height(8.dp))
            }
            val list = candidates
            when {
                list == null -> item { Note("Loading finished contracts…") }
                list.isEmpty() -> item { Note("Nothing is owed: no finished contracts waiting to be paid.") }
                else -> {
                    val recent = list.filterNot { it.contract.past }
                    val past = list.filter { it.contract.past }
                    fun LazyListScope.section(
                        title: String,
                        rows: List<ContractReceipt.Line>,
                    ) {
                        if (rows.isEmpty()) return
                        item { Note(title) }
                        items(rows, key = { "r" + it.contract.collectionId }) { line ->
                            val c = line.contract
                            val on = c.collectionId in chosen
                            Entry(onClick = { if (on) chosen.remove(c.collectionId) else chosen.add(c.collectionId) }) {
                                ContractCover(c.cover, Modifier.width(54.dp).height(72.dp))
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(c.game, color = TextColor, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("Ended ${Contracts.dateTime(c.end)}  ·  ${Contracts.versus(c, user)}", color = Quiet, fontSize = 13.sp)
                                    val winner = line.winner
                                    Text(
                                        when {
                                            winner == null -> "No winner (nobody scored)"
                                            winner.equals(user, ignoreCase = true) -> "You won  ·  ${line.losers.joinToString(", ")} owes: ${c.reward}"
                                            else -> "$winner won  ·  owed: ${c.reward}"
                                        },
                                        color = Contracts.Gold,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Text(if (on) "✓ On receipt" else "Add", color = if (on) Contracts.Gold else Quiet, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    section("RECENT", recent)
                    section("PAST CONTRACTS", past)
                }
            }
        }
    }

    private fun Modifier.verticalScrollable(): Modifier = composed { verticalScroll(rememberScrollState()) }

    // ---- creating a contract

    private class Pick(val game: com.swordfish.lemuroid.lib.library.db.entity.Game, val romId: Int)

    @Composable
    private fun CreateContractScreen(
        key: String,
        user: String,
        preselect: String?,
        onDone: (Contracts.Contract?) -> Unit,
    ) {
        var step by remember { mutableStateOf(0) }
        val people = remember { androidx.compose.runtime.mutableStateListOf<String>().apply { preselect?.let { add(it) } } }
        var friends by remember { mutableStateOf<List<String>?>(null) }
        var typedName by remember { mutableStateOf("") }
        var query by remember { mutableStateOf("") }
        var library by remember { mutableStateOf<List<Pick>?>(null) }
        var picked by remember { mutableStateOf<Pick?>(null) }
        var raGame by remember { mutableStateOf<Pair<Int, String>?>(null) }
        var duration by remember { mutableStateOf(Contracts.WEEK) }
        var customOn by remember { mutableStateOf(false) }
        var customCount by remember { mutableStateOf("") }
        var customUnit by remember { mutableStateOf(Contracts.DAY) }
        var needsSignIn by remember { mutableStateOf(false) }
        var startProgress by remember { mutableStateOf<Map<String, Contracts.Progress>>(emptyMap()) }
        var headStartWarning by remember { mutableStateOf(false) }
        var reward by remember { mutableStateOf("") }
        var status by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val first = remember { FocusRequester() }

        fun createNow() {
            val pick = picked ?: return
            val ra = raGame ?: return
            if (busy) return
            busy = true
            status = null
            scope.launch {
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            Contracts.create(
                                this@RaProfileActivity,
                                creator = user,
                                players = people.toList(),
                                romId = pick.romId,
                                raGameId = ra.first,
                                game = pick.game.title,
                                platform = ra.second,
                                cover = pick.game.coverFrontUrl,
                                durationMillis = duration,
                                reward = reward.trim().ifBlank { "Loser buys the next round" },
                                starting = startProgress,
                            )
                        }
                    }
                busy = false
                result.onSuccess { onDone(it) }.onFailure { e ->
                    status = e.message ?: "Couldn't create it."
                    needsSignIn = (e as? Contracts.CreateException)?.needsSignIn == true
                }
            }
        }
        // After signing in to RomM again, the contract is created straight away
        val signIn =
            androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == android.app.Activity.RESULT_OK) {
                    needsSignIn = false
                    createNow()
                }
            }

        LaunchedEffect(Unit) {
            friends = withContext(Dispatchers.IO) { runCatching { RaWeb.friendList(key).map { it.user } }.getOrDefault(emptyList()) }
                .filterNot { it.equals(user, ignoreCase = true) }
        }
        LaunchedEffect(step) {
            status = null
            if (step == 1 && library == null) {
                library =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            retrogradeDb.gameDao().listAll().mapNotNull { g -> RommSync.romId(g)?.let { Pick(g, it) } }
                        }.getOrDefault(emptyList())
                    }
            }
            kotlinx.coroutines.delay(100)
            runCatching { first.requestFocus() }
        }

        val titles = listOf("Who's in?", "Choose a game", "How long?", "What's the payout?")
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 48.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text("NEW CONTRACT  ·  STEP ${step + 1} OF 4", color = Contracts.Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text(titles[step], color = TextColor, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                val summary =
                    listOfNotNull(
                        people.takeIf { it.isNotEmpty() }?.let { "You vs ${it.joinToString(", ")}" },
                        picked?.game?.title,
                        if (step > 2) Contracts.durationName(duration) else null,
                    ).joinToString("  ·  ")
                if (summary.isNotBlank()) Text(summary, color = Quiet, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                status?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.height(8.dp))
            }
            when (step) {
                // ---- people
                0 -> {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Field(typedName, { typedName = it }, "RetroAchievements username", Modifier.width(360.dp).focusRequester(first))
                            Chip("Add") {
                                val name = typedName.trim()
                                if (name.isNotBlank() && people.none { it.equals(name, true) } && !name.equals(user, true)) people.add(name)
                                typedName = ""
                            }
                            Chip("Next", gold = true, highlight = people.isNotEmpty()) {
                                if (people.isEmpty()) status = "Pick at least one person." else step = 1
                            }
                        }
                    }
                    item { Note("Pick one or more friends from RetroAchievements (people you follow or who follow you), or add a username.") }
                    val typedOnly = people.filter { p -> friends.orEmpty().none { it.equals(p, true) } }
                    val all = typedOnly + friends.orEmpty()
                    if (friends == null) item { Note("Loading your friends…") }
                    items(all, key = { "p$it" }) { name ->
                        val on = people.any { it.equals(name, true) }
                        Entry(onClick = { if (on) people.removeAll { it.equals(name, true) } else people.add(name) }) {
                            AsyncImage("${RaWeb.MEDIA}/UserPic/$name.png", null, Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)))
                            Spacer(Modifier.width(14.dp))
                            Text(name, color = TextColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(if (on) "✓ In" else "Add", color = if (on) Contracts.Gold else Quiet, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                // ---- game
                1 -> {
                    if (headStartWarning && picked != null) {
                        item {
                            val go = remember { FocusRequester() }
                            LaunchedEffect(Unit) { runCatching { go.requestFocus() } }
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Contracts.GoldInk)
                                    .border(2.dp, Contracts.Gold, RoundedCornerShape(14.dp))
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text("Heads up: someone has a head start in ${picked?.game?.title}", color = TextColor, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                StartingProgressList(startProgress, user)
                                Text(
                                    "Achievements already earned don't count again, so only new unlocks during the contract score. " +
                                        "Everyone you invite sees this too before they accept.",
                                    color = Quiet,
                                    fontSize = 13.sp,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Chip("Continue with this game", gold = true, highlight = true, modifier = Modifier.focusRequester(go)) {
                                        headStartWarning = false
                                        step = 2
                                    }
                                    Chip("Choose a different game") {
                                        headStartWarning = false
                                        picked = null
                                        raGame = null
                                        startProgress = emptyMap()
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Field(query, { query = it }, "Search your library", Modifier.width(420.dp).focusRequester(first))
                            Chip("Back") { step = 0 }
                        }
                    }
                    val lib = library
                    if (lib == null) {
                        item { Note("Loading your library…") }
                    } else {
                        val q = query.trim().lowercase()
                        val matches =
                            (if (q.isBlank()) lib.filter { it.game.lastPlayedAt != null }.sortedByDescending { it.game.lastPlayedAt } else lib.filter { it.game.title.lowercase().contains(q) })
                                .take(40)
                        if (q.isBlank()) item { Note("Recently played. Search to find any game in your library.") }
                        if (matches.isEmpty()) item { Note("No games match.") }
                        items(matches, key = { "g" + it.game.id }) { pick ->
                            Entry(onClick = {
                                if (busy) return@Entry
                                busy = true
                                status = "Checking RetroAchievements for ${pick.game.title}…"
                                scope.launch {
                                    val detail =
                                        withContext(Dispatchers.IO) {
                                            runCatching { com.swordfish.lemuroid.lib.romm.RommClient(com.swordfish.lemuroid.lib.romm.RommSession(this@RaProfileActivity)).romDetail(pick.romId) }.getOrNull()
                                        }
                                    val ra = detail?.raId?.takeIf { it > 0 }
                                    val found =
                                        if (ra == null) {
                                            null
                                        } else {
                                            status = "Checking everyone's progress in ${pick.game.title}…"
                                            withContext(Dispatchers.IO) { runCatching { Contracts.startingProgress(key, ra, listOf(user) + people) } }
                                        }
                                    if (ra == null) {
                                        status = "${pick.game.title} has no RetroAchievements set, so progress can't be tracked. Pick another game."
                                    } else if (found == null || found.isFailure) {
                                        status = "Couldn't check everyone's progress in ${pick.game.title} on RetroAchievements. Try again."
                                    } else {
                                        status = null
                                        picked = pick
                                        raGame = ra to (detail?.platformName ?: "")
                                        startProgress = found.getOrThrow()
                                        // Someone has a head start: show it and let them decide
                                        if (startProgress.values.any { !it.fresh }) headStartWarning = true else step = 2
                                    }
                                    busy = false
                                }
                            }) {
                                AsyncImage(pick.game.coverFrontUrl, null, Modifier.width(48.dp).height(64.dp).clip(RoundedCornerShape(4.dp)), contentScale = ContentScale.Crop)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(pick.game.title, color = TextColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(pick.game.systemId.uppercase(), color = Quiet, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
                // ---- time frame
                2 -> {
                    item {
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            DURATIONS.forEachIndexed { i, d ->
                                val on = !customOn && d == duration
                                Chip(Contracts.durationName(d), gold = on, highlight = on, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier) {
                                    customOn = false
                                    duration = d
                                }
                            }
                            Chip("Custom…", gold = customOn, highlight = customOn) { customOn = true }
                        }
                    }
                    if (customOn) {
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(top = 6.dp),
                            ) {
                                Field(
                                    customCount,
                                    { typed ->
                                        customCount = typed.filter { it.isDigit() }.take(4)
                                        customCount.toLongOrNull()?.takeIf { it > 0 }?.let { duration = it * customUnit }
                                    },
                                    "How many",
                                    Modifier.width(160.dp),
                                    numbers = true,
                                )
                                UNITS.forEach { (unit, label) ->
                                    Chip(label, gold = unit == customUnit, highlight = unit == customUnit) {
                                        customUnit = unit
                                        customCount.toLongOrNull()?.takeIf { it > 0 }?.let { duration = it * unit }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Note(
                            "${Contracts.durationName(duration)}. The clock starts when everyone you invited has answered, " +
                                "and the contract ends ${Contracts.durationName(duration)} later.",
                        )
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Chip("Back") { step = 1 }
                            Chip("Next", gold = true, highlight = true) {
                                if (customOn && (customCount.toLongOrNull() ?: 0L) <= 0L) {
                                    status = "Type how many ${UNITS.first { it.first == customUnit }.second.lowercase()}."
                                } else {
                                    step = 3
                                }
                            }
                        }
                    }
                }
                // ---- payout
                else -> {
                    item { Field(reward, { reward = it }, "The payout, e.g. loser buys the next round", Modifier.fillMaxWidth().focusRequester(first)) }
                    item {
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            REWARDS.forEach { r -> Chip(r, highlight = reward == r) { reward = r } }
                        }
                    }
                    item {
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(top = 8.dp),
                        ) {
                            Chip("Back") { step = 2 }
                            if (needsSignIn) {
                                Chip("Sign in to RomM again", gold = true, highlight = true) { signIn.launch(android.content.Intent(this@RaProfileActivity, RommSignInActivity::class.java)) }
                            }
                            Chip(if (busy) "Creating…" else "Create contract", gold = !needsSignIn, highlight = !needsSignIn) { createNow() }
                            Chip("Cancel") { onDone(null) }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Field(
        value: String,
        onChange: (String) -> Unit,
        hint: String,
        modifier: Modifier,
        numbers: Boolean = false,
    ) {
        var focused by remember { mutableStateOf(false) }
        Box(
            modifier
                .onFocusChanged { focused = it.hasFocus }
                .border(2.dp, if (focused) Contracts.Gold else Line, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(Raised)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (value.isEmpty()) Text(hint, color = Quiet, fontSize = 16.sp)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = TextColor, fontSize = 16.sp),
                cursorBrush = SolidColor(Contracts.Gold),
                keyboardOptions =
                    androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = if (numbers) androidx.compose.ui.text.input.KeyboardType.Number else androidx.compose.ui.text.input.KeyboardType.Text,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    // ---- one game

    @Composable
    private fun GameScreen(
        key: String,
        user: String,
        gameId: Int,
    ) {
        var game by remember(gameId) { mutableStateOf<RaWeb.GameProgress?>(null) }
        var error by remember(gameId) { mutableStateOf<String?>(null) }
        var tab by remember(gameId) { mutableStateOf(0) }
        var boards by remember(gameId) { mutableStateOf<List<RaWeb.Leaderboard>?>(null) }
        var comments by remember(gameId) { mutableStateOf<List<RaWeb.Comment>?>(null) }
        var files by remember(gameId) { mutableStateOf<List<RaWeb.FileHash>?>(null) }
        val firstTab = remember { FocusRequester() }

        LaunchedEffect(gameId) {
            withContext(Dispatchers.IO) { runCatching { RaWeb.game(key, user, gameId) } }
                .onSuccess { game = it }
                .onFailure { error = "Couldn't load this game: ${it.message ?: "no connection"}" }
        }
        LaunchedEffect(gameId, tab) {
            when (tab) {
                1 -> if (boards == null) boards = withContext(Dispatchers.IO) { runCatching { RaWeb.leaderboards(key, gameId) }.getOrDefault(emptyList()) }
                2 -> if (comments == null) comments = withContext(Dispatchers.IO) { runCatching { RaWeb.comments(key, gameId) }.getOrDefault(emptyList()) }
                3 -> if (files == null) files = withContext(Dispatchers.IO) { runCatching { RaWeb.hashes(key, gameId) }.getOrDefault(emptyList()) }
            }
        }
        LaunchedEffect(game != null) { if (game != null) runCatching { firstTab.requestFocus() } }

        val g = game
        if (g == null) {
            Message(error ?: "Loading…")
            return
        }
        // The top of the page (picture, stats) can't be selected, so reaching the tabs scrolls all the way up
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val toTop: () -> Unit = {
            scope.launch {
                // After the list's own scroll to the focused tab, which would otherwise cancel this one
                kotlinx.coroutines.delay(250)
                listState.animateScrollToItem(0)
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
            item {
                Header(g.ingameUrl) {
                    AsyncImage(g.iconUrl, null, Modifier.size(112.dp).clip(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.width(20.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(g.title, color = TextColor, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(g.console, color = Quiet, fontSize = 14.sp)
                        if (g.achievements.isNotEmpty()) Progress(g.earned.toFloat() / g.achievements.size)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("${g.earned}/${g.achievements.size} Achievements")
                            Stat("${g.earnedPoints}/${g.points} Points")
                            if (g.players > 0) Stat("${g.players} players")
                        }
                    }
                }
            }
            item { Tabs(listOf("Achievements", "Leaderboards", "Comments", "Supported files"), tab, firstTab, toTop) { tab = it } }
            when (tab) {
                0 -> {
                    if (g.achievements.isEmpty()) item { Note("This game has no achievements yet.") }
                    items(g.achievements) { a ->
                        Entry(onClick = {}) {
                            AsyncImage(
                                if (a.earned != null) a.badgeUrl else a.lockedBadgeUrl,
                                null,
                                Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)),
                                colorFilter = if (a.earned != null) null else ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }),
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(a.title, color = TextColor, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Text(a.description, color = Quiet, fontSize = 13.sp, lineHeight = 17.sp)
                                Text("${a.points} points (${a.trueRatio})", color = TextColor, fontSize = 13.sp)
                                if (g.players > 0) {
                                    Text("${a.awarded} (${a.awardedHardcore}) of ${g.players} players", color = Quiet, fontSize = 12.sp)
                                }
                            }
                            if (a.earned != null) {
                                Column(horizontalAlignment = Alignment.End) {
                                    Text("✓", color = Lime, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                                    Text(RaWeb.prettyDate(a.earned.orEmpty()), color = Lime, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
                1 ->
                    when {
                        boards == null -> item { Note("Loading…") }
                        boards!!.isEmpty() -> item { Note("This game has no leaderboards.") }
                        else ->
                            items(boards!!) { b ->
                                Entry(onClick = {}) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(b.title, color = TextColor, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                        Text(b.description, color = Quiet, fontSize = 13.sp)
                                        Text(
                                            "Format: ${b.format} · ${if (b.lowerIsBetter) "Lower" else "Higher"} is better",
                                            color = Quiet,
                                            fontSize = 12.sp,
                                        )
                                        b.top?.let { Text("Top: $it", color = Lime, fontSize = 13.sp) }
                                    }
                                }
                            }
                    }
                2 ->
                    when {
                        comments == null -> item { Note("Loading…") }
                        comments!!.isEmpty() -> item { Note("No comments yet.") }
                        else ->
                            items(comments!!) { c ->
                                Entry(onClick = {}) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(c.user, color = TextColor, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                        Text(RaWeb.prettyDate(c.date), color = Quiet, fontSize = 12.sp)
                                        Text(c.text, color = TextColor, fontSize = 14.sp, lineHeight = 19.sp)
                                    }
                                }
                            }
                    }
                else ->
                    when {
                        files == null -> item { Note("Loading…") }
                        files!!.isEmpty() -> item { Note("No supported files listed.") }
                        else ->
                            items(files!!) { f ->
                                Entry(onClick = {}) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(f.name, color = TextColor, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                        Text("MD5: ${f.md5}", color = Quiet, fontSize = 13.sp)
                                        if (f.labels.isNotEmpty()) Text("Labels: ${f.labels.joinToString()}", color = Quiet, fontSize = 13.sp)
                                    }
                                }
                            }
                    }
            }
        }
    }

    // ---- pieces

    /** A banner of the game's in-game picture, dimmed, with the header content over it. */
    @Composable
    private fun Header(
        banner: String?,
        content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
    ) {
        Box(Modifier.fillMaxWidth().height(200.dp).focusable()) {
            if (!banner.isNullOrBlank()) {
                AsyncImage(banner, null, Modifier.fillMaxSize().alpha(0.45f), contentScale = ContentScale.Crop)
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Ground.copy(alpha = 0.3f), 1f to Ground)))
            Row(
                Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }

    @Composable
    private fun Tabs(
        names: List<String>,
        selected: Int,
        first: FocusRequester,
        onFocused: () -> Unit,
        goldIndex: Int = -1,
        onSelect: (Int) -> Unit,
    ) {
        Row(
            Modifier.padding(horizontal = 48.dp, vertical = 10.dp).onFocusChanged { if (it.hasFocus) onFocused() },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            names.forEachIndexed { i, name ->
                Chip(name, highlight = i == selected, gold = i == goldIndex, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier) { onSelect(i) }
            }
        }
    }

    @Composable
    private fun Entry(
        onClick: () -> Unit,
        content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        Row(
            Modifier
                .padding(horizontal = 48.dp, vertical = 4.dp)
                .fillMaxWidth()
                .focusSound()
                .onFocusChanged { focused = it.isFocused }
                .border(2.dp, if (focused) Lime else Line, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .background(Panel)
                .tapClickable(onClick)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }

    @Composable
    private fun Chip(
        text: String,
        highlight: Boolean = false,
        modifier: Modifier = Modifier,
        gold: Boolean = false,
        danger: Boolean = false,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val background =
            when {
                danger -> Color(0xFFC62828)
                gold && highlight -> Contracts.Gold
                gold -> Contracts.GoldDeep
                highlight -> Green
                else -> Raised
            }
        Box(
            modifier
                .focusSound()
                .onFocusChanged { focused = it.isFocused }
                .border(2.dp, if (focused) (if (gold) Color.White else Lime) else Color.Transparent, RoundedCornerShape(12.dp))
                .padding(3.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(background)
                .tapClickable(onClick)
                .padding(horizontal = 16.dp, vertical = 9.dp),
        ) {
            Text(
                text,
                color = if (gold && highlight) Contracts.GoldInk else TextColor,
                fontSize = 15.sp,
                fontWeight = if (gold) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
        }
    }

    @Composable
    private fun Stat(text: String) {
        Text(
            text,
            color = TextColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            modifier =
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Ground.copy(alpha = 0.7f))
                    .border(1.dp, Line, RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }

    @Composable
    private fun Progress(fraction: Float) {
        Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Raised)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(6.dp).clip(CircleShape).background(Lime))
        }
    }

    @Composable
    private fun Note(text: String) {
        Text(text, color = Quiet, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 48.dp, vertical = 12.dp))
    }

    @Composable
    private fun Message(text: String) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(text, color = Quiet, fontSize = 16.sp)
        }
    }

    private companion object {
        val DURATIONS =
            listOf(
                Contracts.HOUR,
                6 * Contracts.HOUR,
                Contracts.DAY,
                3 * Contracts.DAY,
                Contracts.WEEK,
                2 * Contracts.WEEK,
                Contracts.MONTH,
                3 * Contracts.MONTH,
                6 * Contracts.MONTH,
                Contracts.YEAR,
            )
        val UNITS = listOf(Contracts.HOUR to "Hours", Contracts.DAY to "Days", Contracts.WEEK to "Weeks", Contracts.MONTH to "Months", Contracts.YEAR to "Years")
        val REWARDS =
            listOf(
                "Loser buys the next round",
                "Loser buys a 6-pack",
                "Loser buys a case of beer",
                "Loser buys a pitcher",
                "Loser buys a round of shots",
                "Loser buys a bottle of whiskey",
            )
        val Ground = RommSignInActivity.Ground
        val Panel = RommSignInActivity.Panel
        val Line = RommSignInActivity.Line
        val TextColor = RommSignInActivity.TextColor
        val Quiet = RommSignInActivity.Quiet
        val Lime = RommSignInActivity.Lime
        val Green = RommSignInActivity.Green
        val Raised = Color(0xFF1E2633)
    }
}
