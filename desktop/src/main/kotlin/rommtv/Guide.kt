package rommtv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.swordfish.lemuroid.lib.romm.GuideFinder
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import timber.log.Timber
import java.awt.Rectangle
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * A game's walkthrough from GameFAQs: finds it by itself, shows it in a dark, easy-to-read layout, and remembers it
 * and your place in it, like GuidePanel in the Android app. The page itself is a window of Edge without a frame or
 * address bar; the buttons for it are in the panel beside it.
 */
class Guide(private val title: String, platform: String, romId: Int, private val site: String = SITE) {
    var status by mutableStateOf("")
        private set

    /** Guides to choose from, after [others]: the name and the address. */
    var choices by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set

    /** Where RetroAchievements says you are, best guess first. */
    @Volatile
    var places: List<String> = emptyList()

    private val slug = SLUGS[platform].orEmpty()
    private val edge = Edge("guide", "--window-size=900,900", "--window-position=-4000,0", "--hide-crash-restore-bubble")
    private val work = Executors.newSingleThreadExecutor { Thread(it, "guide").apply { isDaemon = true } }
    private val file = File(File(Dirs.base, "guides").apply { mkdirs() }, MessageDigest.getInstance("SHA-1").digest("romm:$romId".toByteArray()).joinToString("") { "%02x".format(it) }.take(20) + ".json")
    private var finding = false
    private var picking = false
    private var retries = 0
    private var scrollTo = 0
    private var jumped = false

    /** Games whose page turned out to have no guides: the same game on another console may. */
    private val without = mutableSetOf<String>()

    @Volatile
    private var url = ""

    /** Whether its window is on screen. */
    var isShown by mutableStateOf(false)
        private set
    private var window: HWND? = null

    private fun saved() = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    private fun save(change: JSONObject.() -> Unit) = file.writeText(saved().apply(change).toString())

    private fun quietly(what: String, block: () -> Unit) =
        work.execute {
            runCatching(block).onFailure {
                Timber.w(it, "Guide: couldn't $what")
                status = "Couldn't $what: ${it.message}"
            }
        }

    /** Opens it at [area] of the screen, in front of the game but without taking the controller from the panel. */
    fun open(area: Rectangle) {
        isShown = true
        if (edge.isOpen) return quietly("show the guide") { place(area) }
        status = "Finding the best guide for $title…"
        quietly("open the guide") {
            edge.onEvent = { method, _ -> if (method == "Page.loadEventFired") quietly("read the page") { arrived() } }
            edge.open()
            // Nothing is shown until it's the guide, so other pages never flash by
            edge.ask("Page.addScriptToEvaluateOnNewDocument", "source" to HIDE)
            place(area)
            val last = saved()
            val known = last.optString("url").takeIf { it.isNotBlank() }
            scrollTo = last.optInt("scroll")
            if (known != null) edge.go(known) else search()
        }
    }

    private fun search() {
        finding = true
        edge.go("$site/search?game=" + java.net.URLEncoder.encode(title, "UTF-8"))
    }

    private fun text(script: String) = edge.run(script) as? String ?: ""

    private fun isGuide(address: String) = Regex("/faqs/\\d+").containsMatchIn(address)

    private fun fits(address: String) = GuideFinder.slugScore(address.replace(site, SITE), title, slug) >= GuideFinder.MIN_MATCH

    private fun arrived() {
        url = text("location.href")
        if (!url.startsWith("http")) return
        when {
            isGuide(url) -> {
                val chosen = picking || saved().optBoolean("chosen")
                if (!chosen && !fits(url) && !GuideFinder.namesGame(text("document.title"), title)) {
                    file.delete()
                    if (++retries > 2) return failed()
                    return search()
                }
                finding = false
                choices = emptyList()
                edge.run(GuideFinder.READER_JS)
                edge.run(DARK)
                val back = saved().optString("url") == url && scrollTo > 0
                Thread.sleep(400)
                if (back || scrollTo > 0) edge.run("window.scrollTo(0, $scrollTo)")
                scrollTo = 0
                edge.run(SHOW)
                save {
                    if (picking) put("chosen", true)
                    put("url", url)
                    put("scroll", place())
                }
                picking = false
                status = if (back) "Back where you left off" else "Guide ready"
            }
            finding && "/search" in url -> {
                for (w in without) edge.run("document.querySelectorAll(${JSONObject.quote("a[href*='$w']")}).forEach(function(a){a.remove()})")
                val game = text("(${GuideFinder.PICK_GAME_JS.replace(SITE, site).replace("gamefaqs\\.gamespot\\.com", host())})(${JSONObject.quote(title)}, ${JSONObject.quote(slug)})")
                when {
                    // Another console's page only if it's exactly this game
                    game.isNotBlank() && (without.isEmpty() || GuideFinder.slugScore(game.replace(site, SITE), title, slug) >= 10) -> edge.go(game)
                    without.isNotEmpty() -> none()
                    else -> failed()
                }
            }
            Regex("/faqs/?(\\?.*)?$").containsMatchIn(url) ->
                if (finding) {
                    val best = text("(${GuideFinder.PICK_GUIDE_JS})()")
                    if (best.isNotBlank()) {
                        edge.go(best)
                        return
                    }
                    Timber.i("Guide: no guides at $url")
                    val here = Regex("/[a-z0-9]+/\\d+-[a-z0-9-]+").find(url)?.value
                    if (here == null || !without.add(here) || without.size > 4) none() else search()
                } else {
                    val all = JSONArray(text(LIST))
                    choices = (0 until all.length()).map { all.getJSONArray(it) }.map { it.getString(0) to it.getString(1) }.distinctBy { it.second }
                    status = if (choices.isEmpty()) "No other guides for this game" else "Choose a guide"
                }
            else -> edge.run(SHOW)
        }
    }

    private fun host() = Regex.escape(site.substringAfter("://")).replace("\\Q", "").replace("\\E", "").replace(".", "\\.")

    private fun none() {
        finding = false
        status = "GameFAQs has no guide for $title."
        edge.run(SHOW)
    }

    /** It can't find it by itself: what was found is listed in the panel, and shown to pick with the mouse. */
    private fun failed() {
        val about = text("document.title")
        Timber.i("Guide: nothing found at $url, “$about”")
        if (Regex("(?i)just a moment|attention|verif|human|robot|security|denied").containsMatchIn(about)) {
            // Still looking: it goes on by itself after that
            status = "GameFAQs wants to check that you're a person. Do that in the window with the mouse, once, and the guide opens by itself."
            edge.run(SHOW)
            return
        }
        finding = false
        picking = true
        edge.run(SHOW)
        val found = runCatching { JSONArray(text(GAMES)) }.getOrDefault(JSONArray())
        choices = (0 until found.length()).map { found.getJSONArray(it) }.map { it.getString(0) to it.getString(1) }.distinctBy { it.second }.take(12)
        status = if (choices.isEmpty()) "Couldn't find $title by itself. Pick it in the window with the mouse, then a guide." else "Couldn't find $title by itself. Is it one of these?"
        if ("/search" !in url) edge.go("$site/search?game=" + java.net.URLEncoder.encode(title, "UTF-8"))
    }

    private fun place() = (edge.run("Math.round(window.scrollY)") as? Number)?.toInt() ?: 0

    private fun remember() {
        if (!isGuide(url)) return
        val at = place()
        val here = places.firstOrNull()
        save {
            put("url", url).put("scroll", at)
            // Where you read while you were in this part of the game is where to go next time you're there
            if (jumped && here != null) put("spots", (optJSONObject("spots") ?: JSONObject()).put(spot(here), JSONObject().put("url", url).put("scroll", at)))
        }
    }

    private fun spot(place: String) = GuideFinder.guideId(url) + "|" + place.lowercase()

    fun scroll(by: Int) = quietly("scroll") { edge.run("window.scrollBy(0, $by)") }

    /** One page up (-1) or down (1). */
    fun page(way: Int) = quietly("turn the page") { edge.run("window.scrollBy({top: $way * window.innerHeight * 0.88, behavior: 'smooth'})") }

    fun top() = quietly("go up") { edge.run("window.scrollTo(0, 0)") }

    fun others() =
        quietly("get the other guides") {
            remember()
            picking = true
            val list = Regex("^(.*/faqs)/\\d+").find(url)?.groupValues?.get(1)
            status = "Getting the other guides…"
            if (list != null) edge.go(list) else search()
        }

    /** Whether a guide is open, and not a page on the way to one. */
    val isGuide get() = isGuide(url)

    fun choose(address: String) =
        quietly("open that guide") {
            picking = true
            choices = emptyList()
            scrollTo = 0
            status = "Opening the guide…"
            // A game instead of a guide: its best one
            if (address.endsWith("/faqs")) finding = true
            edge.go(address)
        }

    /** Back to the guide from the list of others. */
    fun keep() =
        quietly("go back") {
            picking = false
            choices = emptyList()
            val last = saved()
            scrollTo = last.optInt("scroll")
            last.optString("url").takeIf { it.isNotBlank() }?.let { edge.go(it) }
        }

    fun find(words: String) =
        quietly("look for that") {
            val found = edge.run("window.find(${JSONObject.quote(words)}, false, false, true, false, false, false)") == true
            status = if (found) "Found “$words”. Again for the next one." else "Not in this guide: “$words”"
        }

    /** To the part about where you are in the game. */
    fun jump() =
        quietly("find your spot") {
            val here = places
            if (here.isEmpty()) {
                status = "RetroAchievements isn't saying where you are in this game"
                return@quietly
            }
            jumped = true
            val known = saved().optJSONObject("spots")?.optJSONObject(spot(here.first()))
            if (known != null) {
                status = "Your spot for “${here.first()}”"
                if (known.getString("url") == url) {
                    edge.run("window.scrollTo(0, ${known.getInt("scroll")})")
                } else {
                    scrollTo = known.getInt("scroll")
                    edge.go(known.getString("url"))
                }
                return@quietly
            }
            val found = JSONTokener(text("(${GuideFinder.LOCATE_JS})(${JSONArray(here)})")).nextValue() as JSONObject
            status =
                when (found.optString("how")) {
                    "section" -> "Section: ${found.optString("label")}"
                    "phrase", "word" -> "Mentions “${found.optString("label")}”"
                    else -> "This page doesn't mention “${here.first()}”. Scroll to your spot and it'll be remembered."
                }
        }

    /** Out of sight, but ready to come back at once. */
    fun hide() {
        if (!isShown) return
        isShown = false
        work.execute {
            runCatching { remember() }.onFailure { Timber.w(it, "Guide: couldn't remember the place") }
            window?.let { User32.INSTANCE.ShowWindow(it, WinUser.SW_HIDE) }
        }
    }

    fun close() {
        isShown = false
        choices = emptyList()
        work.execute {
            if (edge.isOpen) runCatching { remember() }.onFailure { Timber.w(it, "Guide: couldn't remember the place") }
            window = null
            edge.close()
        }
    }

    private fun rect(w: HWND) = com.sun.jna.platform.win32.WinDef.RECT().also { User32.INSTANCE.GetWindowRect(w, it) }.let { Rectangle(it.left, it.top, it.right - it.left, it.bottom - it.top) }

    /** Edge has several windows, most of them empty ones for its own use. The page is in the biggest. */
    private fun find(): HWND? {
        val pids = edge.pids()
        val mine = mutableListOf<HWND>()
        User32.INSTANCE.EnumWindows({ w: HWND, _ ->
            val owner = IntByReference()
            User32.INSTANCE.GetWindowThreadProcessId(w, owner)
            val kind = CharArray(64).also { User32.INSTANCE.GetClassName(w, it, 64) }.concatToString().substringBefore('\u0000')
            if (owner.value.toLong() in pids && kind.startsWith("Chrome_WidgetWin") && User32.INSTANCE.IsWindowVisible(w)) mine += w
            true
        }, null)
        return mine.maxByOrNull { w -> rect(w).let { it.width * it.height } }?.takeIf { rect(it).width > 200 }
    }

    /** What part of the screen it's on, once it is, for the build's own test. */
    var shown: Rectangle? = null
        private set

    private fun move(window: HWND, to: Rectangle) {
        // Edge sometimes puts itself back once
        repeat(8) {
            User32.INSTANCE.SetWindowPos(window, HWND(com.sun.jna.Pointer.createConstant(-1L)), to.x, to.y, to.width, to.height, WinUser.SWP_NOACTIVATE or WinUser.SWP_FRAMECHANGED or WinUser.SWP_SHOWWINDOW or 0x400) // also bigger than the screen
            Thread.sleep(60)
            if (rect(window) == to && User32.INSTANCE.IsWindowVisible(window)) return
        }
        Timber.i("Guide: its window is at ${rect(window)}, not $to")
    }

    /** Where Edge's window goes, in real pixels. It stays above the game, and isn't in the taskbar. */
    private fun place(area: Rectangle) {
        if (!Dirs.isWindows) return
        val user = User32.INSTANCE
        repeat(60) {
            val found = window ?: find()
            if (found != null) {
                val fresh = window == null
                window = found
                if (fresh) {
                    user.ShowWindow(found, WinUser.SW_HIDE)
                    user.SetWindowLong(found, WinUser.GWL_STYLE, user.GetWindowLong(found, WinUser.GWL_STYLE) and (WinUser.WS_CAPTION or WinUser.WS_THICKFRAME).inv())
                    // A tool's window: not in the taskbar or Alt + Tab
                    user.SetWindowLong(found, WinUser.GWL_EXSTYLE, user.GetWindowLong(found, WinUser.GWL_EXSTYLE) and 0x40000.inv() or 0x80)
                }
                move(found, area)
                // Edge draws a title bar and edges of its own: those go off the screen and behind the panel
                // It takes a moment to draw them again after the change above, so they're measured until they stay the same
                var last = ""
                var same = 0
                for (turn in 1..20) {
                    Thread.sleep(120)
                    val measured = text("JSON.stringify([outerWidth-innerWidth, outerHeight-innerHeight, devicePixelRatio])")
                    same = if (measured == last) same + 1 else 0
                    if (same >= 5) break
                    if (measured == last) continue
                    last = measured
                    val sizes = JSONArray(measured)
                    val scale = sizes.getDouble(2)
                    val side = (sizes.getDouble(0) / 2 * scale).toInt().coerceIn(0, 40)
                    val top = ((sizes.getDouble(1) * scale).toInt() - side).coerceIn(0, 200)
                    move(found, Rectangle(area.x - side, area.y - top, area.width + 2 * side, area.height + top + side))
                }
                Timber.i("Guide: edges $last")
                Front.panelOnTop()
                shown = area
                // Edge puts itself in front as it opens; the controller is for the panel
                Front.panel?.let { Front.raise(it) }
                return
            }
            Thread.sleep(100)
        }
        Timber.i("Guide: its window didn't show up")
    }

    companion object {
        const val SITE = "https://gamefaqs.gamespot.com"

        private const val HIDE = "(function(){var s=document.createElement('style');s.id='romm-hide';s.textContent='html{background:#0d1117!important}body{opacity:0!important}';(document.head||document.documentElement).appendChild(s);})()"
        private const val SHOW = "(function(){var s=document.getElementById('romm-hide');if(s)s.remove();})()"
        private const val DARK = "(function(){var s=document.createElement('style');s.textContent='html,body{background:#0d1117!important}::-webkit-scrollbar{width:10px}::-webkit-scrollbar-thumb{background:#2a3444;border-radius:5px}::-webkit-scrollbar-track{background:#0d1117}';document.head.appendChild(s);})()"
        private const val LIST = "JSON.stringify(Array.prototype.slice.call(document.querySelectorAll('a[href]')).filter(function(a){return /\\/faqs\\/\\d+\$/.test(a.pathname)&&a.pathname.indexOf(location.pathname.replace(/\\/+\$/,'')+'/')===0&&(a.textContent||'').trim()}).map(function(a){return [a.textContent.trim().replace(/\\s+/g,' ').slice(0,90),a.href]}).slice(0,40))"

        /** The games on a page of search results, each to its list of guides. */
        private const val GAMES = "JSON.stringify(Array.prototype.slice.call(document.querySelectorAll('a[href]')).map(function(a){var m=a.pathname.match(/^\\/([a-z0-9]+)\\/\\d+-[a-z0-9-]+\\/?$/);return m&&a.textContent.trim()?[a.textContent.trim().replace(/\\s+/g,' ').slice(0,70)+' ('+m[1].toUpperCase()+')',a.origin+a.pathname.replace(/\\/$/,'')+'/faqs']:null}).filter(Boolean))"

        /** GameFAQs' names for RomM's platforms. */
        private val SLUGS =
            mapOf(
                "nes" to "nes", "famicom" to "nes", "snes" to "snes", "sfam" to "snes", "gb" to "gameboy", "gbc" to "gbc", "gba" to "gba", "n64" to "n64", "nds" to "ds", "3ds" to "3ds",
                "new-nintendo-3ds" to "3ds", "ngc" to "gamecube", "wii" to "wii", "switch" to "switch", "genesis" to "genesis", "genesis-slash-megadrive" to "genesis", "sms" to "sms", "gamegear" to "gamegear",
                "psx" to "ps", "ps" to "ps", "psp" to "psp", "tg16" to "tg16", "turbografx16--1" to "tg16", "atari2600" to "2600", "atari7800" to "7800", "lynx" to "lynx", "neo-geo-pocket" to "ngpocket",
                "neo-geo-pocket-color" to "ngpc", "wonderswan" to "wonderswan", "wonderswan-color" to "wsc", "arcade" to "arcade",
            )
    }
}
