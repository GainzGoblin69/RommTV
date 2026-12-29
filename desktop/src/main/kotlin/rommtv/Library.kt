package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommRomFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Your games, kept on disk so the app opens straight away and refreshes behind you. */
class Library(private val client: RommClient) {
    private val file get() = File(Dirs.base, "library.json")

    fun saved(): List<RommRom> =
        runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).map { read(array.getJSONObject(it)) }
        }.getOrDefault(emptyList())

    fun refresh(onProgress: (Int, Int) -> Unit): List<RommRom> {
        val roms = mutableListOf<RommRom>()
        var offset = 0
        while (true) {
            val page = client.roms(offset, 250)
            roms += page.roms.filter { Consoles.find(it.platformSlug, it.platformFsSlug) != null }
            offset += page.received
            onProgress(offset, page.total)
            if (page.received == 0 || offset >= page.total) break
        }
        val sorted = roms.distinctBy { it.id }.sortedBy { it.title.lowercase() }
        val temp = File(file.path + ".tmp")
        temp.writeText(JSONArray(sorted.map { write(it) }).toString())
        temp.copyTo(file, overwrite = true)
        temp.delete()
        return sorted
    }

    fun forget() {
        file.delete()
    }

    private fun write(r: RommRom) =
        JSONObject().put("id", r.id).put("p", r.platformId).put("ps", r.platformSlug).put("pf", r.platformFsSlug).put("t", r.title)
            .put("n", r.fsName).put("s", r.size).putOpt("cp", r.coverPath).putOpt("cu", r.coverUrl)
            .put("f", JSONArray(r.files.map { JSONObject().put("i", it.id).put("n", it.fileName).put("s", it.size).put("t", it.isTopLevel).putOpt("c", it.category) }))

    private fun read(o: JSONObject): RommRom {
        val files = o.getJSONArray("f")
        return RommRom(
            o.getInt("id"), o.getInt("p"), o.getString("ps"), o.getString("pf"), o.getString("t"), o.getString("n"), o.getLong("s"),
            o.optString("cp").ifBlank { null }, o.optString("cu").ifBlank { null },
            (0 until files.length()).map { i ->
                val f = files.getJSONObject(i)
                RommRomFile(f.getInt("i"), f.getString("n"), f.getLong("s"), f.getBoolean("t"), null, f.optString("c").ifBlank { null })
            },
        )
    }
}
