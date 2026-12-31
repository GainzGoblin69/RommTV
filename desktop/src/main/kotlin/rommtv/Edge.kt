package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One window (or none, for sound) of Edge, which every Windows 10 and 11 PC has, steered by this app: it shows the
 * game guide and plays music. It keeps its things in a folder of its own, apart from your own Edge: no sign-ins,
 * history or extensions.
 */
class Edge(private val name: String, private vararg val options: String) {
    private var process: Process? = null
    private var socket: WebSocket? = null
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<JSONObject>>()
    private val count = AtomicInteger()

    /** Told about everything the page reports. Not on the thread that waits for answers. */
    @Volatile
    var onEvent: (method: String, what: JSONObject) -> Unit = { _, _ -> }
    private val events = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "edge-$name").apply { isDaemon = true } }

    val isOpen get() = process?.isAlive == true && socket != null

    fun pids(): Set<Long> = process?.let { p -> (p.descendants().map { it.pid() }.toList() + p.pid()).toSet() }.orEmpty()

    /** Blocking. */
    @Synchronized
    fun open() {
        if (isOpen) return
        close()
        val exe = program() ?: throw RommException("Microsoft Edge isn't on this PC")
        val folder = File(Dirs.base, "browser/$name").apply { mkdirs() }
        val port = File(folder, "DevToolsActivePort").apply { delete() }
        val started =
            ProcessBuilder(
                listOf(
                    exe.path, "--remote-debugging-port=0", "--user-data-dir=${folder.path}", "--no-first-run", "--no-default-browser-check",
                    "--disable-sync", "--disable-background-mode", "--disable-features=msEdgeSidebarV2,msUndersideButton,Translate", "--disable-extensions",
                ) + options + "--app=data:text/html,<title>RomM TV</title><body style=background:%230d1117>",
            ).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        process = started
        running += this
        val page = CompletableFuture<Unit>()
        try {
            val end = System.currentTimeMillis() + 20_000
            var address: String? = null
            while (address == null) {
                if (System.currentTimeMillis() > end || !started.isAlive) throw RommException("Microsoft Edge didn't start")
                Thread.sleep(80)
                val number = runCatching { port.readLines().first().trim().toInt() }.getOrNull() ?: continue
                address =
                    runCatching {
                        RommClient.http.newCall(Request.Builder().url("http://127.0.0.1:$number/json/list").build()).execute().use { r ->
                            val pages = JSONArray(r.body!!.string())
                            (0 until pages.length()).map { pages.getJSONObject(it) }.firstOrNull { it.optString("type") == "page" }?.getString("webSocketDebuggerUrl")
                        }
                    }.getOrNull()
            }
            socket =
                RommClient.http.newBuilder().readTimeout(0, TimeUnit.SECONDS).build().newWebSocket(
                    Request.Builder().url(address).build(),
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            page.complete(Unit)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val o = JSONObject(text)
                            if (o.has("id")) waiting.remove(o.getInt("id"))?.complete(o)
                            else events.execute { runCatching { onEvent(o.optString("method"), o.optJSONObject("params") ?: JSONObject()) }.onFailure { Timber.w(it, "Edge: ${o.optString("method")}") } }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = gone(webSocket, t)

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = gone(webSocket, RommException("The window was closed"))

                        private fun gone(which: WebSocket, why: Throwable) {
                            page.completeExceptionally(why)
                            if (socket !== which && socket != null) return
                            socket = null
                            waiting.values.forEach { it.completeExceptionally(why) }
                            waiting.clear()
                        }
                    },
                )
            page.get(10, TimeUnit.SECONDS)
            ask("Page.enable")
            ask("Runtime.enable")
        } catch (e: Exception) {
            close()
            throw if (e is RommException) e else RommException("Microsoft Edge didn't answer (${e.message})")
        }
    }

    /** Blocking: sends one of Edge's own commands and gives its answer. Not from [onEvent]'s callers' window thread. */
    fun ask(method: String, vararg params: Pair<String, Any>): JSONObject {
        val to = socket ?: throw RommException("The window was closed")
        val id = count.incrementAndGet()
        val answer = CompletableFuture<JSONObject>().also { waiting[id] = it }
        to.send(JSONObject().put("id", id).put("method", method).put("params", JSONObject(params.toMap())).toString())
        val o = answer.get(20, TimeUnit.SECONDS)
        o.optJSONObject("error")?.let { throw RommException(it.optString("message")) }
        return o.optJSONObject("result") ?: JSONObject()
    }

    /** Runs [script] in the page. Gives what it evaluates to: text, a number, true or false, or null. */
    fun run(script: String): Any? {
        val o = ask("Runtime.evaluate", "expression" to script, "returnByValue" to true, "awaitPromise" to true, "userGesture" to true)
        o.optJSONObject("exceptionDetails")?.let { throw RommException(it.optJSONObject("exception")?.optString("description") ?: it.optString("text")) }
        return o.optJSONObject("result")?.opt("value").takeIf { it != JSONObject.NULL }
    }

    fun go(url: String) = ask("Page.navigate", "url" to url)

    @Synchronized
    fun close() {
        val was = process
        runCatching { socket?.send("""{"id":0,"method":"Browser.close"}""") }
        runCatching { socket?.close(1000, null) }
        socket = null
        process = null
        running -= this
        if (was != null && was.isAlive && !was.waitFor(if (Dirs.isWindows) 1500 else 200, TimeUnit.MILLISECONDS)) {
            was.descendants().forEach { it.destroyForcibly() }
            was.destroyForcibly()
        }
    }

    companion object {
        private val running = java.util.concurrent.CopyOnWriteArraySet<Edge>()

        init {
            // Never left behind when this app closes
            Runtime.getRuntime().addShutdownHook(Thread { running.forEach { runCatching { it.close() } } })
        }

        fun program(): File? =
            listOf("ProgramFiles(x86)", "ProgramFiles", "LOCALAPPDATA").mapNotNull { System.getenv(it) }
                .flatMap { listOf(File(it, "Microsoft/Edge/Application/msedge.exe"), File(it, "Google/Chrome/Application/chrome.exe")) }
                .sortedBy { it.name != "msedge.exe" }.firstOrNull { it.exists() }
    }
}
