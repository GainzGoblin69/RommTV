package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommState
import com.swordfish.lemuroid.lib.romm.RommStates
import org.json.JSONObject
import timber.log.Timber
import java.io.File

/**
 * Where you were in a game, and the save states you make in RetroArch's menu: kept in step with RomM like RommSync
 * does in the Android app, so you can go on where you stopped on another device.
 */
class States(private val client: RommClient) {
    private fun dir(romId: Int) = File(Dirs.base, "states/$romId")

    private fun auto(romId: Int, game: File) = File(dir(romId), game.nameWithoutExtension + ".state.auto")

    /** This game's states by slot; "auto" is where you stopped. */
    private fun files(romId: Int, game: File): Map<String, File> {
        flatten(dir(romId))
        val name = game.nameWithoutExtension + ".state"
        return dir(romId).listFiles().orEmpty().filter { it.isFile && it.length() > 0 && it.name.startsWith(name) }.mapNotNull { f ->
            when (val end = f.name.removePrefix(name)) {
                "" -> "0"
                ".auto" -> AUTO
                else -> end.takeIf { e -> e.all { it.isDigit() } }
            }?.let { it to f }
        }.toMap()
    }

    /** Sends the states that changed since last time. Returns how many. Blocking. */
    fun send(rom: RommRom, console: Console, game: File, slotsOnly: Boolean = false): Int {
        if (!supports(console)) return 0
        var sent = 0
        for ((slot, file) in files(rom.id, game)) {
            if (slotsOnly && slot == AUTO) continue
            val known = record(rom.id, slot)
            val time = file.lastModified()
            if (known.optLong("time") == time) continue
            // One that can't be read won't get better, and mustn't keep the others from going
            val bytes = runCatching { RommStates.raw(file.readBytes()) }.onFailure { Timber.w(it, "Unreadable state ${file.name}") }.getOrNull() ?: continue
            val hash = md5(bytes)
            // PSP states are 80 MB: sent the way RetroArch compressed them, which both apps can read
            val body = if (travels(console)) bytes else file.readBytes()
            var id = known.optInt("id", -1)
            if (known.optString("hash") != hash) {
                val name = "${rom.title.take(60)} - PC ${label(console, slot)}.state".replace('/', '-')
                if (id <= 0 || !client.updateState(id, name, body, null)) id = client.uploadState(rom.id, console.emulators.first(), name, body, null)
                sent++
            }
            remember(rom.id, slot, JSONObject().put("id", id).put("hash", hash).put("time", time))
        }
        return sent
    }

    /**
     * Gets the place you stopped on another device, when that's later than here. [notBefore] is when a save that just
     * came from RomM was made: a place from before it isn't used. Returns the state used, or null.
     */
    fun pullNewer(rom: RommRom, console: Console, game: File, notBefore: Long?): RommState? {
        if (!supports(console) || !travels(console)) return null
        val file = auto(rom.id, game)
        val mine = record(rom.id, AUTO).optInt("id", -1)
        val (state, time) =
            client.romDetail(rom.id).states.filter { it.fileName.endsWith("autosave.state") && (it.id != mine || !file.exists()) }
                .mapNotNull { s -> Activity.time(s.updatedAt)?.let { s to it } }.maxByOrNull { it.second } ?: return null
        if (file.exists() && time <= file.lastModified() + 10_000) return null
        if (notBefore != null && time < notBefore) return null
        use(rom, console, game, state)
        return state
    }

    /** Puts [state] in place as where this game goes on. What was there goes to RomM first. */
    fun use(rom: RommRom, console: Console, game: File, state: RommState) {
        val file = auto(rom.id, game)
        runCatching { send(rom, console, game) }.onFailure { Timber.w(it, "Couldn't send the current state first") }
        file.parentFile.mkdirs()
        val incoming = File(file.path + ".incoming")
        try {
            client.downloadState(state.id, incoming)
            val bytes = RommStates.raw(incoming.readBytes())
            if (bytes.isEmpty()) throw RommException("The save state came back empty")
            if (file.exists()) file.copyTo(File(file.path + ".bak"), overwrite = true)
            file.writeBytes(bytes)
            // It's in RomM already, under the other device's name
            remember(rom.id, AUTO, record(rom.id, AUTO).put("hash", md5(bytes)).put("time", file.lastModified()))
        } finally {
            incoming.delete()
        }
    }

    /** Whether there's a place to go on from that isn't older than the in-game [save]. */
    fun isCurrent(rom: RommRom, game: File, save: File): Boolean {
        val file = auto(rom.id, game)
        return file.length() > 0 && file.lastModified() >= save.lastModified() - 5_000
    }

    private fun label(console: Console, slot: String) = if (slot != AUTO) "slot $slot" else if (travels(console)) "autosave" else "last spot"

    // ---- which state in RomM is which file here

    private val recordFile get() = File(Dirs.base, "states/sent.json")

    private fun records() = runCatching { JSONObject(recordFile.readText()) }.getOrDefault(JSONObject())

    private fun record(romId: Int, slot: String): JSONObject = records().optJSONObject("$romId:$slot") ?: JSONObject()

    private fun remember(romId: Int, slot: String, value: JSONObject) {
        recordFile.parentFile.mkdirs()
        recordFile.writeText(records().put("$romId:$slot", value).toString())
    }

    private fun md5(bytes: ByteArray) = java.security.MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val AUTO = "auto"

        /** DS and 3DS use another emulator than the phone, and what runs outside RetroArch has states of its own. */
        fun supports(console: Console) = !console.addon && console.core !in listOf(DsSystem.CORE, "citra")

        /** PSP states can fail in an older version of the emulator, so other devices only use them when you pick one. */
        private fun travels(console: Console) = console.core != "ppsspp"

        /** Hardcore achievements don't allow save states. */
        fun hardcore() = RaAccount.current?.let { it.enabled && it.hardcore } == true

        /** RetroArch used to put a game's states in a folder named after the emulator. */
        fun flatten(dir: File) {
            for (folder in dir.listFiles().orEmpty().filter { it.isDirectory }) {
                folder.listFiles().orEmpty().filter { it.isFile }.forEach { f -> File(dir, f.name).let { if (!it.exists()) f.renameTo(it) } }
                folder.delete()
            }
        }
    }
}
