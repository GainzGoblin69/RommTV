package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommSession
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/** What you've played, what's new and your favorites, from RomM: so it covers every device, not just this PC. */
class Activity(private val session: RommSession) {
    class Play(val romId: Int, val at: Long)

    class Lists(val recent: List<Play>, val added: List<Int>, val favorites: List<Int>)

    class History(val totalMillis: Long, val sessions: List<Session>)

    class Session(val at: Long, val millis: Long, val device: String?)

    private val file get() = File(Dirs.base, "home.json")

    fun saved(): Lists =
        runCatching {
            val o = JSONObject(file.readText())
            val recent = o.getJSONArray("recent")
            Lists((0 until recent.length()).map { recent.getJSONArray(it) }.map { Play(it.getInt(0), it.getLong(1)) }, ints(o.getJSONArray("added")), ints(o.getJSONArray("favorites")))
        }.getOrDefault(Lists(emptyList(), emptyList(), emptyList()))

    fun load(): Lists {
        val recent =
            roms { addQueryParameter("last_played", "true").addQueryParameter("order_by", "last_played") }.mapNotNull { r ->
                val at = r.optJSONObject("rom_user")?.optString("last_played")?.let { time(it) } ?: return@mapNotNull null
                Play(r.getInt("id"), at)
            }.sortedByDescending { it.at }
        val added = roms { addQueryParameter("order_by", "created_at") }.map { it.getInt("id") }
        val lists = Lists(recent, added, favorites()?.second.orEmpty())
        save(lists)
        return lists
    }

    fun save(lists: Lists) {
        val o =
            JSONObject().put("recent", JSONArray(lists.recent.map { JSONArray(listOf(it.romId, it.at)) }))
                .put("added", JSONArray(lists.added)).put("favorites", JSONArray(lists.favorites))
        runCatching { file.writeText(o.toString()) }
    }

    private fun roms(filter: HttpUrl.Builder.() -> Unit): List<JSONObject> {
        val url =
            url("api/roms").apply(filter).addQueryParameter("order_dir", "desc").addQueryParameter("limit", "40")
                .addQueryParameter("offset", "0").addQueryParameter("with_char_index", "false")
                .addQueryParameter("with_filter_values", "false").addQueryParameter("with_rom_id_index", "false").build()
        val items = JSONObject(call(Request.Builder().url(url))).getJSONArray("items")
        return (0 until items.length()).map { items.getJSONObject(it) }
    }

    /** Your Favorites in RomM (the website's star): its id and games. Null if you haven't any yet. */
    private fun favorites(): Pair<Int, List<Int>>? {
        val all = JSONArray(call(Request.Builder().url(url("api/collections").build())))
        // Other people's public favorites are in the list too
        val me = JSONObject(call(Request.Builder().url(url("api/users/me").build()))).optString("username")
        val mine =
            (0 until all.length()).map { all.getJSONObject(it) }
                .firstOrNull { it.optBoolean("is_favorite") && it.optString("owner_username") == me } ?: return null
        return mine.getInt("id") to ints(mine.getJSONArray("rom_ids"))
    }

    fun setFavorite(romId: Int, on: Boolean) {
        val id =
            favorites()?.first ?: if (!on) return else {
                val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("name", "Favorites").build()
                JSONObject(call(Request.Builder().url(url("api/collections").addQueryParameter("is_favorite", "true").build()).post(body))).getInt("id")
            }
        val body = JSONObject().put("rom_ids", JSONArray(listOf(romId))).toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(url("api/collections/$id/roms").build())
        call(if (on) request.post(body) else request.delete(body))
    }

    fun history(romId: Int): History {
        val array = JSONArray(call(Request.Builder().url(url("api/play-sessions").addQueryParameter("rom_id", romId.toString()).addQueryParameter("limit", "200").build())))
        val names =
            runCatching {
                val devices = JSONArray(call(Request.Builder().url(url("api/devices").build())))
                (0 until devices.length()).map { devices.getJSONObject(it) }.associate { it.getString("id") to it.optString("name") }
            }.getOrDefault(emptyMap())
        val sessions =
            (0 until array.length()).map { array.getJSONObject(it) }.mapNotNull { s ->
                Session(time(s.getString("start_time")) ?: return@mapNotNull null, s.getLong("duration_ms"), names[s.optString("device_id")]?.ifBlank { null })
            }.sortedByDescending { it.at }
        return History(sessions.sumOf { it.millis }, sessions)
    }

    private fun url(path: String) = (session.serverUrl + "/" + path).toHttpUrl().newBuilder()

    private fun call(request: Request.Builder): String {
        session.token?.let { request.header("Authorization", "Bearer $it") }
        return RommClient.http.newCall(request.build()).execute().use {
            if (!it.isSuccessful) throw RommException("RomM answered with error ${it.code}", it.code)
            it.body!!.string()
        }
    }

    private fun ints(a: JSONArray) = (0 until a.length()).map { a.getInt(it) }

    companion object {
        /** RomM's times, with or without a time zone (without means UTC). */
        fun time(text: String): Long? =
            runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }
                .recoverCatching { Instant.parse(text + "Z").toEpochMilli() }.getOrNull()
    }
}
