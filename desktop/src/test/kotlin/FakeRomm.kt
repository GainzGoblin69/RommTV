import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.Executors

/** A stand-in for a RomM 5 server with one game, following the parts of its API the app uses. */
class FakeRomm(private val game: ByteArray, private val slug: String = "gb", private val gameName: String = "Counter: Test?.gb") {
    val firmware = linkedMapOf<String, ByteArray>()

    /** Files in the game's folders on the server: "update/a.nsp" and so on. */
    val extras = linkedMapOf<String, ByteArray>()
    val downloads = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun rom(): JSONObject {
        val files = JSONArray().put(JSONObject().put("id", 70).put("file_name", gameName).put("file_size_bytes", game.size).put("is_top_level", true).put("category", JSONObject.NULL))
        extras.entries.forEachIndexed { i, (path, bytes) ->
            val folder = path.substringBefore('/', "")
            files.put(
                JSONObject().put("id", 700 + i).put("file_name", path.substringAfter('/')).put("file_size_bytes", bytes.size)
                    .put("is_top_level", folder.isEmpty()).put("category", folder.ifEmpty { JSONObject.NULL }),
            )
        }
        return JSONObject().put("id", 7).put("platform_id", 1).put("platform_slug", slug).put("platform_fs_slug", slug)
            .put("name", "Counter").put("fs_name", gameName).put("fs_size_bytes", game.size).put("files", files)
            .put("user_states", JSONArray(states.map { JSONObject().put("id", it.id).put("file_name", it.name).put("file_size_bytes", it.bytes.size).put("emulator", "gambatte").put("updated_at", it.at.toString()) }))
            .put("rom_user", JSONObject().put("last_played", "2026-12-27T21:00:00Z"))
    }

    class Save(val id: Int, val bytes: ByteArray, val emulator: String, val slot: String)

    class State(val id: Int, var name: String, var bytes: ByteArray, var at: java.time.Instant)

    val states = java.util.concurrent.CopyOnWriteArrayList<State>()

    fun addState(name: String, bytes: ByteArray, at: java.time.Instant = java.time.Instant.now()) {
        states += State(100 + states.size, name, bytes, at)
    }

    /** The one file in a multipart body, and its name. */
    private fun upload(body: ByteArray): Pair<String, ByteArray> {
        val text = String(body, Charsets.ISO_8859_1)
        val content = text.substringAfter("\r\n\r\n").substringBeforeLast("\r\n" + text.substringBefore("\r\n"))
        return text.substringAfter("filename=\"").substringBefore('"') to content.toByteArray(Charsets.ISO_8859_1)
    }

    val saves = mutableListOf<Save>()
    val plays = mutableListOf<JSONObject>()
    val collections = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    val notes = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    var down = false
    var favorites: MutableList<Int>? = null
    private val synced = mutableMapOf<String, String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url get() = "http://127.0.0.1:${server.address.port}"

    fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    fun addSave(bytes: ByteArray, emulator: String = "gambatte") {
        saves += Save(saves.size + 1, bytes, emulator, "autosave")
    }

    init {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { x ->
            runCatching { handle(x) }.onFailure {
                it.printStackTrace()
                x.answer(500, "{}".toByteArray())
            }
        }
        server.start()
    }

    private fun HttpExchange.answer(code: Int, bytes: ByteArray) {
        sendResponseHeaders(code, bytes.size.toLong().takeIf { it > 0 } ?: -1)
        responseBody.use { it.write(bytes) }
    }

    private fun HttpExchange.json(value: Any) = answer(200, value.toString().toByteArray())

    private fun handle(x: HttpExchange) {
        val path = x.requestURI.path
        val query = x.requestURI.query.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        val body = x.requestBody.readBytes()
        if (down) return x.answer(503, "{}".toByteArray())
        if (path == "/api/auth/device/init") {
            return x.json(
                JSONObject().put("device_code", "dc").put("user_code", "ABCD-1234").put("verification_path", "/pair")
                    .put("verification_path_complete", "/pair?c=1").put("expires_in", 60).put("interval", 2),
            )
        }
        if (path == "/api/auth/device/token") return x.json(JSONObject().put("access_token", "secret").put("device_id", "pc-1"))
        if (x.requestHeaders.getFirst("Authorization") != "Bearer secret") return x.answer(401, "{}".toByteArray())
        when {
            path == "/api/users/me" -> x.json(JSONObject().put("username", "me"))
            path == "/api/devices" -> x.json(JSONArray().put(JSONObject().put("id", "pc-1").put("name", "Desk")))
            path == "/api/play-sessions" ->
                x.json(JSONArray().put(JSONObject().put("start_time", "2026-12-27T20:00:00").put("duration_ms", 600_000).put("device_id", "pc-1")))
            path == "/api/collections" && x.requestMethod == "POST" && query["is_favorite"] != "true" -> {
                val text = String(body)
                fun field(name: String) = text.substringAfter("name=\"$name\"").substringAfter("\r\n\r\n").substringBefore("\r\n--")
                collections += JSONObject().put("id", 50 + collections.size).put("name", field("name")).put("description", field("description")).put("owner_username", "me").put("rom_ids", JSONArray())
                x.json(collections.last())
            }
            path.startsWith("/api/collections/5") && path.length > "/api/collections/5".length && path != "/api/collections/5/roms" -> {
                if (x.requestMethod == "DELETE") collections.removeIf { "${it.getInt("id")}" == path.split('/')[3] }
                x.json(JSONObject())
            }
            path == "/api/roms/7/notes" && x.requestMethod == "POST" -> {
                notes.add(0, JSONObject(String(body)).put("id", notes.size + 1).put("username", "me").put("created_at", java.time.Instant.now().toString()))
                x.json(notes.first())
            }
            path == "/api/roms/7/notes" -> x.json(JSONArray(notes))
            path == "/api/collections" && x.requestMethod == "POST" -> {
                check(query["is_favorite"] == "true")
                favorites = mutableListOf()
                x.json(JSONObject().put("id", 5))
            }
            path == "/api/collections" -> {
                val all = JSONArray().put(JSONObject().put("id", 4).put("is_favorite", true).put("owner_username", "friend").put("rom_ids", JSONArray(listOf(1, 2))))
                collections.forEach { all.put(it) }
                favorites?.let { all.put(JSONObject().put("id", 5).put("is_favorite", true).put("owner_username", "me").put("rom_ids", JSONArray(it))) }
                x.json(all)
            }
            path == "/api/collections/5/roms" -> {
                val id = JSONObject(String(body)).getJSONArray("rom_ids").getInt(0)
                if (x.requestMethod == "DELETE") favorites!!.remove(id) else favorites!!.add(id)
                x.json(JSONObject())
            }
            path == "/api/roms" -> {
                x.json(JSONObject().put("items", JSONArray().put(rom())).put("total", 1))
            }
            path == "/api/roms/7" -> x.json(rom())
            Regex("/api/roms/7\\d\\d/files/content/.*").matches(path) -> {
                val at = path.split('/')[3].toInt() - 700
                downloads += extras.keys.elementAt(at)
                x.answer(200, extras.values.elementAt(at))
            }
            path.startsWith("/api/roms/70/files/content/") -> x.answer(200, game)
            path == "/api/firmware" ->
                x.json(
                    JSONArray(
                        firmware.entries.mapIndexed { i, (name, bytes) ->
                            JSONObject().put("id", i + 1).put("file_name", name).put("file_size_bytes", bytes.size).put("md5_hash", md5(bytes))
                        },
                    ),
                )
            path.startsWith("/api/firmware/") -> x.answer(200, firmware.values.elementAt(path.split('/')[3].toInt() - 1))
            path == "/api/sync/negotiate" -> {
                val ask = JSONObject(String(body))
                val device = ask.getString("device_id")
                val mine = ask.getJSONArray("saves").optJSONObject(0)?.getString("content_hash")
                val latest = saves.lastOrNull()
                val theirs = latest?.let { md5(it.bytes) }
                val action =
                    when {
                        mine == theirs -> "no_op"
                        mine == null -> "download"
                        theirs == null || synced[device] == theirs -> "upload"
                        synced[device] == mine -> "download"
                        synced[device] == null -> "upload" // no history here: the newer one, which is the one just played
                        else -> "conflict"
                    }
                val op = JSONObject().put("action", action).put("rom_id", 7).put("slot", "autosave").put("file_name", "x.srm")
                latest?.let { op.put("save_id", it.id) }
                x.json(JSONObject().put("session_id", 1).put("operations", JSONArray().put(op)))
            }
            path.startsWith("/api/sync/sessions/") -> {
                JSONObject(String(body)).optJSONArray("play_sessions")?.let { a -> repeat(a.length()) { plays += a.getJSONObject(it) } }
                x.json(JSONObject())
            }
            path == "/api/states" -> {
                val (name, bytes) = upload(body)
                addState(name, bytes)
                x.json(JSONObject().put("id", states.last().id))
            }
            path.startsWith("/api/states/") -> {
                val state = states.first { it.id == path.split('/')[3].toInt() }
                if (x.requestMethod == "PUT") {
                    val (name, bytes) = upload(body)
                    state.name = name
                    state.bytes = bytes
                    state.at = java.time.Instant.now()
                    x.json(JSONObject().put("id", state.id))
                } else {
                    x.answer(200, state.bytes)
                }
            }
            path == "/api/saves" && query["overwrite"] != "true" && saves.isNotEmpty() && synced[query.getValue("device_id")] != md5(saves.last().bytes) ->
                x.answer(409, "{\"detail\": \"Slot has a newer save since your last sync\"}".toByteArray())
            path == "/api/saves" -> {
                // The one file in the multipart body
                val text = String(body, Charsets.ISO_8859_1)
                val boundary = text.substringBefore("\r\n")
                val content = text.substringAfter("\r\n\r\n").substringBeforeLast("\r\n$boundary")
                val bytes = content.toByteArray(Charsets.ISO_8859_1)
                check(md5(bytes) == query["content_hash"]) { "The upload doesn't match its hash" }
                saves += Save(saves.size + 1, bytes, query.getValue("emulator"), query.getValue("slot"))
                synced[query.getValue("device_id")] = md5(bytes)
                x.json(JSONObject().put("id", saves.size))
            }
            path.endsWith("/content") -> x.answer(200, saves.first { "/${it.id}/" in path }.bytes)
            path.endsWith("/downloaded") -> {
                val ask = JSONObject(String(body))
                synced[ask.getString("device_id")] = ask.getString("content_hash")
                x.json(JSONObject())
            }
            else -> x.answer(404, "{}".toByteArray())
        }
    }
}
