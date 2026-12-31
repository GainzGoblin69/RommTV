package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommLocalSave
import com.swordfish.lemuroid.lib.romm.RommPlaySession
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommSave
import com.swordfish.lemuroid.lib.romm.RommSession
import com.swordfish.lemuroid.lib.romm.RommSyncOp
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest

/** Keeps in-game saves in step with RomM by the same rules as RommSync in the Android app, in the same save slot. */
class Sync(private val session: RommSession, private val client: RommClient) {
    class Conflict(val sessionId: Int, val local: RommLocalSave, val op: RommSyncOp)

    /** [conflict] set: both this PC and RomM have changes, and the player has to choose. */
    class Before(
        val conflict: Conflict?,
        val message: String?,
        /** When the save that was just downloaded was made, in RomM's time. */
        val downloadedAt: Long? = null,
        val downloaded: Boolean = false,
    )

    fun saveDir(romId: Int) = File(Dirs.saves, romId.toString())

    /** RetroArch names the save after the game's file. An add-on's save is packed into one file (see SwitchGames). */
    fun saveFile(romId: Int, console: Console, game: File) = File(saveDir(romId), game.nameWithoutExtension + "." + extension(console))

    private fun extension(console: Console) = if (console.packed) "gcsave.zip" else "srm"

    private fun device(): String =
        session.deviceId ?: client.registerDevice(deviceName(), Version.name).also { session.saveDeviceId(it) }

    private fun local(rom: RommRom, console: Console, game: File): RommLocalSave? {
        val file = saveFile(rom.id, console, game)
        if (file.length() == 0L) return null
        return RommLocalSave(
            romId = rom.id,
            fileName = "${rom.title.take(80)}.${extension(console)}".replace('/', '-'),
            slot = SLOT,
            emulator = console.emulators.first(),
            md5 = md5(file),
            updatedAtMillis = file.lastModified(),
            size = file.length(),
        )
    }

    fun before(rom: RommRom, console: Console, game: File): Before {
        val device = device()
        val local = local(rom, console, game)
        val plan = client.negotiate(device, rom.id, listOfNotNull(local), console.emulators)
        val op = plan.operations.firstOrNull { it.slot == SLOT && it.action != "no_op" }
        var message: String? = null
        when (op?.action) {
            "conflict" -> return Before(Conflict(plan.sessionId, local!!, op), null)
            "download" -> {
                download(rom, console, game, op, plan.sessionId)
                message = "Loaded your newest save from RomM."
            }
            "upload" -> client.uploadSyncedSave(local!!, saveFile(rom.id, console, game), device, overwrite = false)
        }
        close(plan.sessionId, if (op == null) 0 else 1)
        return Before(null, message, op?.serverUpdatedAt?.let { Activity.time(it) }, op?.action == "download")
    }

    fun resolve(rom: RommRom, console: Console, game: File, conflict: Conflict, useRomm: Boolean) {
        if (useRomm) {
            download(rom, console, game, conflict.op, conflict.sessionId)
        } else {
            client.uploadSyncedSave(conflict.local, saveFile(rom.id, console, game), device(), overwrite = true)
        }
        close(conflict.sessionId, 1)
    }

    /** Puts [save] in place as this PC's save. The one it replaces goes to RomM first if RomM doesn't have it yet. */
    fun use(rom: RommRom, console: Console, game: File, save: RommSave) {
        val file = saveFile(rom.id, console, game)
        runCatching { after(rom, console, game, emptyList()) }.onFailure { Timber.w(it, "Couldn't send the current save first") }
        file.parentFile.mkdirs()
        val incoming = File(file.path + ".incoming")
        client.downloadSave(save.id, incoming)
        if (incoming.length() == 0L) {
            incoming.delete()
            error("That save came back empty")
        }
        if (file.exists()) file.copyTo(File(file.path + ".bak"), overwrite = true)
        incoming.copyTo(file, overwrite = true)
        incoming.delete()
    }

    private fun close(sessionId: Int, completed: Int) {
        runCatching { client.completeSync(sessionId, completed, 0, emptyList()) }
            .onFailure { Timber.w(it, "Couldn't close the sync session") }
    }

    private fun download(rom: RommRom, console: Console, game: File, op: RommSyncOp, sessionId: Int) {
        val saveId = op.saveId ?: error("RomM didn't say which save to download")
        val file = saveFile(rom.id, console, game)
        val incoming = File(file.path + ".incoming")
        client.downloadSaveForDevice(saveId, device(), sessionId, incoming)
        if (incoming.length() == 0L) {
            incoming.delete()
            error("The save came back empty")
        }
        // The save it replaces stays beside it
        if (file.exists()) file.copyTo(File(file.path + ".bak"), overwrite = true)
        incoming.copyTo(file, overwrite = true)
        incoming.delete()
        client.confirmDownloaded(saveId, device(), md5(file))
    }

    /** After playing. This PC just played, so its save is the one to keep; RomM keeps any it replaces in its history. */
    fun after(rom: RommRom, console: Console, game: File, plays: List<RommPlaySession>): Boolean {
        val device = device()
        val local = local(rom, console, game)
        val plan = client.negotiate(device, rom.id, listOfNotNull(local), console.emulators)
        val op = plan.operations.firstOrNull { it.slot == SLOT && it.action != "no_op" }
        val sent = local != null && (op?.action == "upload" || op?.action == "conflict")
        if (sent) client.uploadSyncedSave(local!!, saveFile(rom.id, console, game), device, overwrite = op!!.action == "conflict")
        client.completeSync(plan.sessionId, if (sent) 1 else 0, 0, plays)
        return sent
    }

    // ---- games played but not fully synced yet (RomM out of reach, or the app was closed mid-game)

    private val pendingFile get() = File(Dirs.base, "pending.json")

    @Synchronized
    private fun pendingJson(): JSONObject = runCatching { JSONObject(pendingFile.readText()) }.getOrDefault(JSONObject())

    fun pending(): Set<Int> = pendingJson().keySet().map { it.toInt() }.toSet()

    fun pendingPlays(romId: Int): List<RommPlaySession> {
        val array = pendingJson().optJSONArray(romId.toString()) ?: return emptyList()
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            RommPlaySession(romId, SLOT, o.getLong("start"), o.getLong("end"), o.getLong("end") - o.getLong("start"))
        }
    }

    @Synchronized
    fun setPending(romId: Int, plays: List<RommPlaySession>?) {
        val json = pendingJson()
        if (plays == null) {
            json.remove(romId.toString())
        } else {
            json.put(romId.toString(), JSONArray(plays.map { JSONObject().put("start", it.startMillis).put("end", it.endMillis) }))
        }
        pendingFile.writeText(json.toString())
    }

    companion object {
        /** The web player's main slot, which the Android app uses too. */
        const val SLOT = "autosave"

        fun deviceName(): String =
            "RomM TV on " + (System.getenv("COMPUTERNAME") ?: runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("this PC"))

        fun md5(file: File): String =
            MessageDigest.getInstance("MD5").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    }
}

object Version {
    val build: Int = Version::class.java.getResource("/version.txt")?.readText()?.trim()?.toIntOrNull() ?: 0
    val name = "windows-$build"
}
