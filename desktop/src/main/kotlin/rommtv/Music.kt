package rommtv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import okhttp3.Credentials
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A folder of music on a server, shared with Copyparty: read-only, with a password. */
class MusicFolder(url: String, private val password: String) {
    val url = normalize(url)

    class Listing(val dirs: List<String>, val files: List<String>)

    private fun request(url: String): Request.Builder {
        val request = Request.Builder().url(url)
        if (password.isNotBlank()) request.header("PW", password).header("Authorization", Credentials.basic("romm", password))
        return request
    }

    /** The sub-folders and files in [dir], as links relative to it. */
    fun list(dir: String): Listing {
        val text =
            RommClient.http.newCall(request("$dir?ls").build()).execute().use { r ->
                if (r.code == 401 || r.code == 403) throw RommException("the password was refused")
                if (r.code == 404) throw RommException("that folder wasn't found on the server")
                if (!r.isSuccessful) throw RommException("the server answered with error ${r.code}")
                r.body!!.string()
            }
        val json = runCatching { JSONObject(text) }.getOrElse { throw RommException("the password was refused") }

        fun links(kind: String) = json.optJSONArray(kind)?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("href") } }.orEmpty().filter { it.isNotBlank() && !it.startsWith(".") }
        return Listing(links("dirs").map { it.substringBefore('?').trimEnd('/') + "/" }, links("files"))
    }

    /** Passes a song on to [x], with the password the browser doesn't get to know. */
    fun send(song: String, x: HttpExchange) {
        val request = request(song)
        x.requestHeaders.getFirst("Range")?.let { request.header("Range", it) }
        RommClient.http.newCall(request.build()).execute().use { r ->
            for (name in listOf("Content-Type", "Content-Range", "Accept-Ranges")) r.header(name)?.let { x.responseHeaders.set(name, it) }
            val size = r.body!!.contentLength()
            x.sendResponseHeaders(r.code, if (size > 0) size else 0)
            x.responseBody.use { r.body!!.byteStream().copyTo(it) }
        }
    }

    companion object {
        val AUDIO = setOf("mp3", "ogg", "oga", "opus", "m4a", "aac", "flac", "wav")

        fun normalize(url: String): String {
            var u = url.trim()
            if (u.isEmpty()) return ""
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            return u.trimEnd('/') + "/"
        }

        fun isSong(link: String) = link.substringBefore('?').substringAfterLast('.').lowercase() in AUDIO

        fun nameOf(link: String): String = runCatching { URLDecoder.decode(link.substringBefore('?').trimEnd('/').substringAfterLast('/').replace("+", "%2B"), "UTF-8") }.getOrDefault(link)

        /** "01 - Main Theme.mp3" is "Main Theme". */
        fun titleOf(link: String): String {
            val name = nameOf(link).substringBeforeLast('.')
            return name.replace(Regex("^\\s*(\\d{1,3}[-.]?)?\\d{1,3}\\s*[-._)]*\\s*"), "").replace('_', ' ').trim().ifBlank { name }
        }
    }
}

/**
 * Plays one song after another in an Edge without a window: it knows every kind of music file. The songs reach it
 * through this app, so the folder's address and password never leave it.
 */
class Speaker(private val name: String, private val next: () -> Pair<MusicFolder, String>?, private val onSong: (String?) -> Unit) {
    private val edge = Edge(name, "--headless=new", "--autoplay-policy=no-user-gesture-required", "--disable-gpu")
    private val work = Executors.newSingleThreadScheduledExecutor { Thread(it, "music-$name").apply { isDaemon = true } }
    private val key = UUID.randomUUID().toString()
    private var server: HttpServer? = null

    @Volatile
    private var song: Pair<MusicFolder, String>? = null

    @Volatile
    private var wanted = false
    private var paused = false
    private var volume = 1f
    private var failures = 0
    private var number = 0

    private fun serve(): String {
        val running =
            server ?: HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).also { s ->
                s.executor = Executors.newCachedThreadPool { Thread(it, "music-server").apply { isDaemon = true } }
                s.createContext("/$key/") { x ->
                    try {
                        if (x.requestURI.path.endsWith("/player")) {
                            val page = PAGE.toByteArray()
                            x.responseHeaders.set("Content-Type", "text/html")
                            x.sendResponseHeaders(200, page.size.toLong())
                            x.responseBody.use { it.write(page) }
                        } else {
                            song?.let { (folder, link) -> folder.send(link, x) } ?: x.sendResponseHeaders(404, -1)
                        }
                    } catch (e: Exception) {
                        // The browser stops reading when it has enough for now, or moves on
                        Timber.i("Music: ${e.message}")
                        runCatching { x.sendResponseHeaders(502, -1) }
                    } finally {
                        x.close()
                    }
                }
                s.start()
                server = s
            }
        return "http://127.0.0.1:${running.address.port}/$key"
    }

    private fun quietly(what: String, block: () -> Unit) =
        work.execute { runCatching(block).onFailure { Timber.w(it, "Music: couldn't $what") } }

    private fun begin() {
        if (!edge.isOpen) {
            edge.onEvent = { method, o ->
                if (method == "Runtime.bindingCalled") {
                    val (what, which) = o.optString("payload").split(' ')
                    quietly("go on") {
                        if (which.toInt() != number || !wanted) return@quietly
                        when (what) {
                            "playing" -> failures = 0
                            "ended" -> play()
                            "error" -> again()
                        }
                    }
                }
            }
            edge.open()
            edge.ask("Runtime.addBinding", "name" to "romm")
            edge.go(serve() + "/player")
            repeat(50) { if (runCatching { edge.run("typeof song") }.getOrNull() != "function") Thread.sleep(100) }
        }
    }

    private fun play() {
        val pick = runCatching { next() }.onFailure { Timber.w(it, "Music: couldn't pick a song") }.getOrNull()
        if (pick == null) return again()
        song = pick
        begin()
        number++
        edge.run("song('${serve()}/song$number', $number, $volume, ${!paused})")
        onSong(MusicFolder.titleOf(pick.second))
    }

    /** One that doesn't play is skipped. After several (no connection) it waits before trying again. */
    private fun again() {
        failures++
        val mine = ++number
        work.schedule({ if (wanted && mine == number) runCatching { play() }.onFailure { Timber.w(it, "Music: couldn't play") } }, if (failures < 4) 500L else 20_000L, TimeUnit.MILLISECONDS)
    }

    /** Starts, or goes on where it was, fading in to [volume]. */
    fun start(volume: Float) {
        wanted = true
        quietly("start") {
            this.volume = volume
            paused = false
            if (song == null || !edge.isOpen) runCatching { play() }.onFailure { again(); throw it } else edge.run("fade($volume, true)")
        }
    }

    fun pause() =
        quietly("pause") {
            paused = true
            if (edge.isOpen) edge.run("fade(0, false)")
        }

    fun skip() = quietly("skip") { if (wanted) play() }

    /** Ends it, and the browser with it. */
    fun stop() {
        wanted = false
        quietly("stop") {
            number++
            song = null
            onSong(null)
            edge.close()
        }
    }

    /** For the build's own test: how far into the song it is. */
    fun position(): Double = (edge.run("audio.currentTime") as? Number)?.toDouble() ?: 0.0

    private companion object {
        const val PAGE = """<!doctype html><title>RomM TV music</title><script>
var audio = new Audio(), which = 0, timer = 0;
function tell(what) { romm(what + ' ' + which); }
audio.onended = function () { tell('ended'); };
audio.onerror = function () { tell('error'); };
audio.onplaying = function () { tell('playing'); };
function fade(to, on) {
  clearInterval(timer);
  if (on) audio.play().catch(function () {});
  timer = setInterval(function () {
    var step = to > audio.volume ? 0.012 : -0.03;
    var v = audio.volume + step;
    if (step > 0 ? v >= to : v <= to) { audio.volume = to; clearInterval(timer); if (!on) audio.pause(); } else audio.volume = Math.max(0, v);
  }, 50);
}
function song(url, number, volume, on) {
  which = number;
  audio.volume = 0;
  audio.src = url;
  if (on) fade(volume, true);
}
</script>"""
    }
}

/** Music in the menus: shuffles every song in one folder on your server. It fades out while you play a game. */
object MenuMusic {
    val VOLUMES = listOf("Quiet" to 0.12f, "Low" to 0.22f, "Medium" to 0.35f, "Loud" to 0.5f)

    val url get() = Settings.text("music:url", "")
    val password get() = Secret.show(Settings.text("music:password", ""))
    var on by mutableStateOf(Settings.text("music:on", "yes") == "yes")
        private set
    var volume by mutableStateOf(Settings.text("music:volume", "1").toIntOrNull()?.coerceIn(0, 3) ?: 1)
        private set

    /** The song that's on. */
    var playing by mutableStateOf<String?>(null)
        private set

    private var songs = emptyList<String>()
    private val queue = ArrayDeque<String>()

    @Volatile
    private var active = false
    private val speaker = Speaker("menu-music", ::next) { playing = it }

    val isSet get() = url.isNotBlank()

    private fun folder() = MusicFolder(url, password)

    private fun cache() = File(Dirs.base, "menu-music.json")

    private fun next(): Pair<MusicFolder, String>? {
        val folder = folder()
        if (songs.isEmpty()) {
            // The list from last time, so music can start right away. The folder is looked through again meanwhile.
            val kept = runCatching { JSONObject(cache().readText()).takeIf { it.getString("folder") == folder.url }?.getJSONArray("songs") }.getOrNull()
            songs = kept?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            if (songs.isEmpty()) songs = scan(folder)
            else kotlin.concurrent.thread(isDaemon = true) { runCatching { scan(folder) }.onSuccess { if (it.isNotEmpty()) songs = it } }
        }
        // Every song once before any comes back
        if (queue.isEmpty()) queue += songs.shuffled()
        return queue.removeFirstOrNull()?.let { folder to it }
    }

    /** Every song in the folder and its albums. Blocking; says what's wrong if it can't be read. */
    fun scan(folder: MusicFolder): List<String> {
        val found = mutableListOf<String>()

        fun look(dir: String, depth: Int) {
            val here = folder.list(dir)
            found += here.files.filter(MusicFolder::isSong).map { dir + it }
            if (depth < 3) here.dirs.forEach { d -> runCatching { look(dir + d, depth + 1) }.onFailure { Timber.w(it, "Skipped a music folder") } }
        }
        look(folder.url, 0)
        cache().writeText(JSONObject().put("folder", folder.url).put("songs", JSONArray(found)).toString())
        return found
    }

    /** Checks the folder and keeps it. Blocking. Returns what to say. */
    fun save(url: String, password: String): String {
        val folder = MusicFolder(url, password)
        val found = scan(folder)
        Settings.setText("music:url", folder.url)
        Settings.setText("music:password", Secret.hide(password))
        songs = found
        queue.clear()
        speaker.stop()
        if (active && on && found.isNotEmpty()) speaker.start(VOLUMES[volume].second)
        return if (found.isEmpty()) "Connected, but there are no songs in that folder yet." else "Found ${found.size} songs. Saved: music starts shortly."
    }

    fun forget() {
        speaker.stop()
        songs = emptyList()
        Settings.setText("music:url", "")
        Settings.setText("music:password", "")
    }

    fun switch(value: Boolean) {
        on = value
        Settings.setText("music:on", if (value) "yes" else "no")
        if (!value) speaker.stop() else resume()
    }

    fun louder() {
        volume = (volume + 1) % VOLUMES.size
        Settings.setText("music:volume", "$volume")
        if (active && on && isSet) speaker.start(VOLUMES[volume].second)
    }

    fun skip() = speaker.skip()

    /** The menus are on screen. */
    fun resume() {
        active = true
        if (on && isSet) speaker.start(VOLUMES[volume].second)
    }

    /** A game starts, or another window is in front. */
    fun pause() {
        active = false
        if (playing != null) speaker.pause()
    }
}

/**
 * Johnny Music: a hidden extra. Once unlocked, the panel over a game can turn the game's sound off and shuffle a
 * second, much bigger folder instead. That one is never listed as a whole: a song is found by stepping into random
 * folders until one turns up.
 */
object JohnnyMusic {
    var unlocked by mutableStateOf(Settings.text("johnny:url", "").isNotBlank())
        private set
    var on by mutableStateOf(false)
        private set
    var playing by mutableStateOf<String?>(null)
        private set

    private val listings = java.util.concurrent.ConcurrentHashMap<String, MusicFolder.Listing>()
    private val speaker = Speaker("johnny-music", ::next) { playing = it }

    /** Expected beside the menu music's folder. */
    fun suggested(): String {
        val saved = Settings.text("johnny:url", "")
        if (saved.isNotBlank()) return saved
        val music = MenuMusic.url.trimEnd('/')
        val cut = music.lastIndexOf('/')
        return if (cut > music.indexOf("://") + 2) music.substring(0, cut) + "/johnny/" else ""
    }

    /** Blocking. Says what's wrong if the folder can't be read with this password. */
    fun unlock(url: String, password: String) {
        val folder = MusicFolder(url, password)
        val top = folder.list(folder.url)
        if (top.dirs.isEmpty() && top.files.isEmpty()) throw RommException("that folder is empty")
        Settings.setText("johnny:url", folder.url)
        Settings.setText("johnny:password", Secret.hide(password))
        unlocked = true
    }

    fun lock() {
        stop()
        Settings.setText("johnny:url", "")
        Settings.setText("johnny:password", "")
        unlocked = false
    }

    private fun next(): Pair<MusicFolder, String>? {
        val folder = MusicFolder(Settings.text("johnny:url", ""), Secret.show(Settings.text("johnny:password", "")))
        repeat(12) {
            var dir = folder.url
            for (depth in 0 until 12) {
                val here = listings.getOrPut(dir) { folder.list(dir).let { MusicFolder.Listing(it.dirs, it.files.filter(MusicFolder::isSong)) } }
                val total = here.dirs.size + here.files.size
                if (total == 0) break
                val pick = (0 until total).random()
                if (pick >= here.dirs.size) return folder to dir + here.files[pick - here.dirs.size]
                dir += here.dirs[pick]
            }
        }
        return null
    }

    fun switch(value: Boolean) {
        if (value == on) return
        on = value
        GameSound.muted = value
        if (value) speaker.start(0.8f) else speaker.stop()
    }

    fun skip() = speaker.skip()

    /** The game closed. */
    fun stop() {
        on = false
        GameSound.release()
        speaker.stop()
        listings.clear()
    }
}
