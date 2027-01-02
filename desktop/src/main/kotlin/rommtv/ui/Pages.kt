package rommtv.ui

import kotlinx.coroutines.delay
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swordfish.lemuroid.lib.romm.RommRom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.swordfish.lemuroid.app.tv.romm.Holidays
import rommtv.Console
import rommtv.Consoles
import rommtv.Dirs
import rommtv.Gamepad
import rommtv.JoyCons
import rommtv.MenuMusic
import rommtv.Players
import rommtv.LastSpot
import rommtv.RaAccount
import rommtv.Settings
import rommtv.Version
import java.awt.Desktop

private val EDGES = PaddingValues(horizontal = 40.dp, vertical = 4.dp)

fun consoleOf(rom: RommRom): Console? = Consoles.find(rom.platformSlug, rom.platformFsSlug)

@Composable
fun HomePage(state: AppState) {
    val recent = remember(state.roms, state.lists) { state.lists.recent.mapNotNull { p -> state.rom(p.romId)?.let { it to p.at } }.take(20) }
    val favorites = remember(state.roms, state.lists) { state.lists.favorites.mapNotNull { state.rom(it) } }
    val added = remember(state.roms, state.lists) { state.lists.added.mapNotNull { state.rom(it) }.take(20) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 60.dp), Arrangement.spacedBy(8.dp)) {
        if (state.roms.isEmpty()) {
            Text(
                if (state.note.startsWith("Couldn't")) state.note else "Loading your library from RomM…",
                Modifier.padding(horizontal = 40.dp, vertical = 24.dp),
                color = Look.Quiet,
                fontSize = 17.sp,
            )
        }
        if (recent.isNotEmpty()) {
            Heading("CONTINUE PLAYING", Modifier.padding(horizontal = 40.dp, vertical = 4.dp))
            LazyRow(contentPadding = EDGES, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                item { ContinueCard(state, recent.first().first, recent.first().second) }
                items(recent.drop(1)) { (rom, _) -> Tile(state, rom, Modifier.width(150.dp)) }
            }
        }
        if (favorites.isNotEmpty()) GameRow(state, "FAVORITES", favorites)
        if (state.roms.isNotEmpty()) {
            Heading("PLATFORMS", Modifier.padding(start = 40.dp, top = 10.dp, bottom = 4.dp))
            val counts = remember(state.roms) { counts(state.roms) }
            LazyRow(contentPadding = EDGES, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(counts) { (console, count) -> PlatformTile(state, console, count, Modifier.width(230.dp)) }
            }
        }
        if (added.isNotEmpty()) GameRow(state, "RECENTLY ADDED", added)
    }
}

@Composable
private fun GameRow(state: AppState, title: String, games: List<RommRom>) {
    Heading(title, Modifier.padding(start = 40.dp, top = 10.dp, bottom = 4.dp))
    LazyRow(contentPadding = EDGES, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(games) { Tile(state, it, Modifier.width(150.dp)) }
    }
}

private val COVER_HEIGHT = 200.dp
private val INFO_HEIGHT = 46.dp

/** The game you played last, large, over a picture of where you left off. */
@Composable
private fun ContinueCard(state: AppState, rom: RommRom, at: Long) {
    val spot by produceState<ImageBitmap?>(null, rom.id, state.busyWith) {
        value = withContext(Dispatchers.IO) { LastSpot.file(rom.id).takeIf { it.exists() }?.let { runCatching { Covers.bitmap(it) }.getOrNull() } }
    }
    Selectable(Modifier.width(520.dp).height(COVER_HEIGHT + INFO_HEIGHT).returnHere(state, rom), line = Look.Line, onFocus = { state.backdrop = rom }, onClick = { state.open = rom }) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(184.dp).fillMaxHeight().background(Look.Raised)) { Cover(state.session, state.client.coverUrl(rom), Modifier.fillMaxSize()) }
            Box(Modifier.fillMaxSize()) {
                spot?.let {
                    Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(0f to Look.Panel.copy(alpha = 0.82f), 0.55f to Look.Panel.copy(alpha = 0.5f), 1f to Look.Panel.copy(alpha = 0.88f)),
                        ),
                    )
                }
                Column(Modifier.fillMaxSize().padding(20.dp), Arrangement.spacedBy(8.dp)) {
                    Text(consoleOf(rom)?.name.orEmpty().uppercase(), color = Look.Lime, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
                    Text(rom.title, color = Look.Words, fontSize = 25.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    Text("Last played ${ago(at)}", color = Look.Words, fontSize = 15.sp)
                }
            }
        }
    }
}

@Composable
fun Tile(state: AppState, rom: RommRom, modifier: Modifier = Modifier) =
    Selectable(modifier.returnHere(state, rom), line = Look.Line, onFocus = { state.backdrop = rom }, onClick = { state.open = rom }) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(0.75f).background(Look.Raised), Alignment.Center) {
                Text(rom.title, Modifier.padding(12.dp), color = Look.Quiet, fontSize = 15.sp, textAlign = TextAlign.Center)
                Cover(state.session, state.client.coverUrl(rom), Modifier.fillMaxSize())
            }
            Column(Modifier.height(INFO_HEIGHT).padding(horizontal = 10.dp), Arrangement.Center) {
                Text(rom.title, color = Look.Words, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(consoleOf(rom)?.name.orEmpty(), color = Look.Quiet, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

/** Selects this game again after you close its page. */
@Composable
private fun Modifier.returnHere(state: AppState, rom: RommRom): Modifier {
    val here = remember(rom.id) { FocusRequester() }
    LaunchedEffect(rom.id) {
        if (state.returning == rom.id) {
            state.returning = null
            runCatching { here.requestFocus() }
        }
    }
    return focusRequester(here)
}

private fun counts(roms: List<RommRom>): List<Pair<Console, Int>> {
    val by = roms.groupingBy { consoleOf(it) }.eachCount()
    return Consoles.all.mapNotNull { c -> by[c]?.let { c to it } }
}

@Composable
private fun PlatformTile(state: AppState, console: Console, count: Int, modifier: Modifier) {
    val here = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (state.leaving === console) {
            state.leaving = null
            runCatching { here.requestFocus() }
        }
    }
    Selectable(modifier.height(88.dp).focusRequester(here), line = Look.Line, onClick = { state.enter(console) }) {
        Row(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // RomM's own icons, as on its website
            val icons =
                remember(console) { console.slugs.flatMap { listOf("svg", "ico").map { type -> "${state.session.serverUrl}/assets/platforms/$it.$type" } } }
            Picture(state.session, icons, Modifier.size(52.dp), ContentScale.Fit)
            Column(Modifier.padding(start = 14.dp)) {
                Text(console.name, color = Look.Words, fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("$count game${if (count == 1) "" else "s"}", color = Look.Lime, fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun PlatformsPage(state: AppState) {
    val counts = remember(state.roms) { counts(state.roms) }
    LazyVerticalGrid(
        GridCells.Adaptive(230.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 40.dp, end = 40.dp, top = 8.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(counts) { (console, count) -> PlatformTile(state, console, count, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun Games(state: AppState, games: List<RommRom>, empty: String) {
    if (games.isEmpty()) Text(empty, Modifier.padding(horizontal = 40.dp, vertical = 16.dp), color = Look.Quiet, fontSize = 16.sp)
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 40.dp, end = 40.dp, top = 6.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(games, key = { it.id }) { Tile(state, it) }
    }
}

private enum class Show(val label: String) { ALL("All"), DOWNLOADED("Downloaded"), FAVORITES("Favorites") }

@Composable
fun LibraryPage(state: AppState, console: Console) {
    var show by remember { mutableStateOf(Show.ALL) }
    var recentFirst by remember { mutableStateOf(false) }
    val games =
        remember(state.roms, state.lists, state.installed, console, show, recentFirst) {
            val played = state.lists.recent.associate { it.romId to it.at }
            state.roms.filter { rom ->
                consoleOf(rom) === console &&
                    when (show) {
                        Show.ALL -> true
                        Show.DOWNLOADED -> rom.id in state.installed
                        Show.FAVORITES -> rom.id in state.lists.favorites
                    }
            }.let { list -> if (recentFirst) list.sortedByDescending { played[it.id] ?: 0L } else list }
        }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(console.name, color = Look.Words, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("${games.size} games", Modifier.weight(1f).padding(start = 8.dp), color = Look.Quiet, fontSize = 15.sp)
            for (s in Show.entries) {
                Pill(s.label, color = if (show == s) Look.Lime else Look.Raised, textColor = if (show == s) Look.Ground else Look.Words) { show = s }
            }
            Pill(if (recentFirst) "Sort: Recently played" else "Sort: A to Z") { recentFirst = !recentFirst }
        }
        Games(
            state,
            games,
            if (show == Show.DOWNLOADED) "No games from this platform are downloaded yet." else if (show == Show.FAVORITES) "No favorites on this platform yet." else "No games.",
        )
    }
}

@Composable
fun InstalledPage(state: AppState) {
    val games = remember(state.roms, state.installed) { state.roms.filter { it.id in state.installed } }
    Column(Modifier.fillMaxSize()) {
        if (games.isNotEmpty()) {
            Text(
                "${games.size} game${if (games.size == 1) "" else "s"} on this PC  ·  ${size(games.sumOf { it.size })}",
                Modifier.padding(horizontal = 40.dp, vertical = 8.dp),
                color = Look.Quiet,
                fontSize = 15.sp,
            )
        }
        if (state.leftovers.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 40.dp, vertical = 8.dp).heightIn(max = 260.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text("Not in RomM anymore", color = Look.Words, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("These games were removed from RomM but still take up space on this PC. Your saves are kept when you delete one.", color = Look.Quiet, fontSize = 14.sp)
                for (item in state.leftovers) {
                    androidx.compose.runtime.key(item.romId) {
                        var sure by remember { mutableStateOf(false) }
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                            Text("${item.name}  ·  ${size(item.size)}", Modifier.weight(1f), color = Look.Words, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Pill(if (sure) "Press again to delete" else "Delete", color = if (sure) Look.Danger else Look.Raised) { if (sure) state.remove(item) else sure = true }
                        }
                    }
                }
            }
        }
        Games(state, games, if (state.leftovers.isEmpty()) "Nothing downloaded yet. Games download the first time you play them." else "")
    }
}

@Composable
fun SearchPage(state: AppState) {
    val query = state.search.trim()
    val games =
        remember(state.roms, state.lists, query) {
            if (query.isEmpty()) {
                state.lists.recent.mapNotNull { state.rom(it.romId) }
            } else {
                // Names that start with it first, then words that do, then anywhere
                state.roms.mapNotNull { rom ->
                    val at = rom.title.indexOf(query, ignoreCase = true)
                    val rank = if (at < 0) return@mapNotNull null else if (at == 0) 0 else if (!rom.title[at - 1].isLetterOrDigit()) 1 else 2
                    rom to rank
                }.sortedBy { it.second }.map { it.first }.take(300)
            }
        }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 40.dp, vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Field(state.search, "Search every platform", Modifier.width(460.dp)) { state.search = it }
            Text(if (query.isEmpty()) "Recently played" else "${games.size} found", color = Look.Quiet, fontSize = 15.sp)
        }
        Games(state, games, if (query.isEmpty()) "Type a game's name." else "No games match \"$query\".")
    }
}

private class Setting(val title: String, val value: String, val about: String, val onClick: () -> Unit)

@Composable
fun SettingsPage(state: AppState) {
    var checked by remember { mutableStateOf("") }
    var joyCons by remember { mutableStateOf(if (JoyCons.installed) JoyCons.about() else null) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            if (JoyCons.installed) joyCons = withContext(Dispatchers.IO) { JoyCons.about() }
        }
    }
    val settings =
        listOfNotNull(
            Setting("Check for updates", checked.ifBlank { if (state.update != null) "Build ${state.update} is ready" else "You have build ${Version.build}" }, "Gets the newest version, installs it and opens the app again.") {
                if (state.update != null) {
                    state.installUpdate()
                } else {
                    checked = "Checking…"
                    state.scope.launch {
                        checked =
                            state.checkForUpdate().fold(
                                { if (it == null) "Up to date: build ${Version.build}" else "" },
                                { "Couldn't check: ${it.message}" },
                            )
                    }
                }
            },
            Setting(
                "RetroAchievements",
                RaAccount.current?.let { it.username + (if (!it.enabled) ", off" else if (it.hardcore) ", hardcore" else "") } ?: "Not signed in",
                "Earn achievements while you play, and see your profile.",
            ) { state.openRa() },
            Setting("Sync library", state.note.ifBlank { "${state.roms.size} games" }, "Looks for new games on your RomM server.") { state.scope.launch { state.refresh() } },
            Setting("Continue where you left off", if (Settings.continuePlaying) "On" else "Off", "Also from your phone or TV. Off: games start at their title screen.") {
                Settings.continuePlaying = !Settings.continuePlaying
            },
            Setting("Full screen", if (Settings.fullScreen) "On" else "Off", "Also the F11 key.") { Settings.fullScreen = !Settings.fullScreen },
            Setting("Menu music", if (!MenuMusic.isSet) "Not set up" else if (MenuMusic.on) MenuMusic.playing ?: "On" else "Off", "Shuffles a music folder on your server while you're in the menus.") { state.music = true },
            Setting("Menu sounds", if (Settings.menuSounds) "On" else "Off", "Clicks when you use the keyboard or a controller.") { Settings.menuSounds = !Settings.menuSounds },
            Setting("Holiday backgrounds", if (Settings.holidays) "On" else "Off", "Snow at Christmas, fireworks at New Year, ghosts at Halloween and more, softly behind the menus.") { Settings.holidays = !Settings.holidays },
            Setting("Preview a holiday", Holidays.preview?.label ?: "Off", "Shows one now, until you close the app. Press again for the next one.") { Holidays.nextPreview() },
            Setting(
                "Players",
                Players.playing.let { p -> if (p.isEmpty()) "No controllers" else p.take(4).withIndex().joinToString(", ") { (i, pad) -> "P${i + 1} ${pad.name}" } },
                when {
                    Gamepad.steam && Gamepad.steamOpen -> "Quit Steam while you play: it makes the Steam Controller type and move the mouse."
                    else -> "Choose which controller is player 1, 2, 3 and 4."
                },
            ) { state.players = true },
            joyCons?.let { (value, about) ->
                Setting("Joy-Con 2", value, about) {
                    JoyCons.automatic = !JoyCons.automatic
                    joyCons = JoyCons.about()
                }
            },
            Setting("Emulator settings", "Opens RetroArch", "Controllers, shaders and everything else. Your changes are kept.") {
                val opened = runCatching { state.retroArch.openMenu() }.getOrNull()
                if (opened == null) state.note = "Play a game first: that sets RetroArch up."
            },
            Setting("Files", "Games, saves and pictures", "Opens the folder where this app keeps everything.") { runCatching { Desktop.getDesktop().open(Dirs.base) } },
            Setting("Sign out", state.session.serverUrl.substringAfter("://"), "Your saves and downloaded games stay on this PC.") { state.signOut() },
        )
    LazyVerticalGrid(
        GridCells.Adaptive(330.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 40.dp, end = 40.dp, top = 8.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(settings) { s ->
            Selectable(Modifier.height(142.dp), line = Look.Line, onClick = s.onClick) {
                Column(Modifier.fillMaxSize().padding(20.dp)) {
                    Text(s.title, color = Look.Words, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(s.value, color = Look.Lime, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    Text(s.about, color = Look.Quiet, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2)
                }
            }
        }
    }
}

fun size(bytes: Long) =
    when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
        bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
        else -> "${(bytes / 1000).coerceAtLeast(1)} KB"
    }

fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - at) / 60_000
    return when {
        minutes < 2 -> "just now"
        minutes < 60 -> "$minutes minutes ago"
        minutes < 120 -> "an hour ago"
        minutes < 24 * 60 -> "${minutes / 60} hours ago"
        minutes < 48 * 60 -> "yesterday"
        minutes < 14 * 24 * 60 -> "${minutes / (24 * 60)} days ago"
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(at))
    }
}

fun length(millis: Long): String {
    val minutes = millis / 60_000
    return if (minutes < 1) "under a minute" else if (minutes < 60) "$minutes min" else "${minutes / 60} h" + (if (minutes % 60 > 0) " ${minutes % 60} min" else "")
}
