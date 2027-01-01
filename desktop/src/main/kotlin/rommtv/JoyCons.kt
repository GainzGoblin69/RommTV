package rommtv

import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Joy-Con 2s through Switch 2 Connect Slim, if it's on this PC: tells it which controller to be for what's about to
 * be played. The other half is romm_remote.py in that project, which goes back to your own choice when we're done.
 */
object JoyCons {
    const val MENUS = "Xbox"
    const val SWITCH = "Switch 1"
    const val WII = "Wii Real"

    /** The automatic test puts its own folder here. */
    var folder: File? = System.getenv("LOCALAPPDATA")?.let { File(it, "Switch 2 Connect Slim") }

    private fun file(name: String) = folder?.let { File(it, name) }

    private fun read(name: String): JSONObject? = runCatching { JSONObject(file(name)!!.readText()) }.getOrNull()

    /** Slim (1.19 or newer) has been opened on this PC at least once. */
    val installed get() = file("romm-start.json")?.exists() == true

    private fun status(): JSONObject? = read("romm-status.json")?.takeIf { s -> ProcessHandle.of(s.optLong("pid")).map { it.isAlive }.orElse(false) }

    val running get() = status() != null

    /** How many players hold controllers that come through Slim right now. */
    val players get() = if (installed) status()?.optInt("players") ?: 0 else 0

    /** What each of those players holds, in Slim's order. From Slim 1.23; an older one only says how many there are. */
    val holding: List<PadKind>
        get() {
            val s = (if (installed) status() else null) ?: return emptyList()
            val kinds = s.optJSONArray("pads")?.let { a -> (0 until a.length()).map { KINDS[a.optString(it)] ?: PadKind.JOYCONS } }
            return kinds ?: List(s.optInt("players")) { PadKind.JOYCONS }
        }

    private val KINDS = mapOf("pair" to PadKind.JOYCONS, "left" to PadKind.JOYCON_LEFT, "right" to PadKind.JOYCON_RIGHT, "pro" to PadKind.PRO, "gamecube" to PadKind.GAMECUBE)

    /** The mode it's in now. */
    val mode get() = status()?.optString("mode").orEmpty()

    var automatic: Boolean
        get() = Settings.text("joycons", "on") == "on"
        set(value) {
            Settings.setText("joycons", if (value) "on" else "off")
            if (value) open() else release()
        }

    /** When this app opens: starts Slim if needed, and has it act as a normal controller for the menus. */
    fun open() {
        if (!Dirs.isWindows || !installed || !automatic) return
        thread(isDaemon = true, name = "joycons") {
            if (!running) start()
            write(MENUS)
        }
        if (!hooked) Runtime.getRuntime().addShutdownHook(Thread { release() })
        hooked = true
    }

    private var hooked = false

    private fun start() =
        runCatching {
            val how = read("romm-start.json")!!
            val command = how.getJSONArray("command").let { a -> (0 until a.length()).map { a.getString(it) } }
            ProcessBuilder(command).directory(File(how.getString("cwd")))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        }.onFailure { Timber.w(it, "Couldn't start Switch 2 Connect Slim") }

    private fun write(mode: String): String {
        val id = UUID.randomUUID().toString()
        runCatching {
            val request = JSONObject().put("id", id).put("mode", mode).put("pid", ProcessHandle.current().pid())
            val temp = file("romm-request.json.tmp")!!.apply { writeText(request.toString()) }
            Files.move(temp.toPath(), file("romm-request.json")!!.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { Timber.w(it, "Couldn't ask Switch 2 Connect Slim") }
        return id
    }

    /** Has the Joy-Cons be [mode] and waits until they are. Returns a problem to mention, or null. Blocking. */
    fun use(mode: String): String? {
        if (!installed || !automatic || !running) return null
        val id = write(mode)
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) {
            val status = status() ?: return null
            if (status.optString("request") == id) {
                if (status.optBoolean("ok")) {
                    // Windows takes a moment to set up the new controllers
                    if (status.optInt("players") > 0) Thread.sleep(settle)
                    return null
                }
                return if (status.optInt("players") > 0) "Joy-Cons: ${status.optString("error")}" else null
            }
            Thread.sleep(100)
        }
        return "Switch 2 Connect Slim didn't answer, so your Joy-Cons may not work in this game."
    }

    var settle = 2500L

    /** A game has ended: back to the menus, without waiting. */
    fun menus() {
        if (installed && automatic && running) write(MENUS)
    }

    fun release() {
        file("romm-request.json")?.delete()
    }

    fun about(): Pair<String, String> {
        val s = status()
        return (if (automatic) "Automatic" else "Off") to
            when {
                !automatic -> "Switch 2 Connect Slim stays in the mode you pick there."
                s == null -> "Switch 2 Connect Slim isn't open. It opens with this app."
                !s.optBoolean("ok", true) -> s.optString("error")
                else -> "Real Switch controllers in Switch games, real Wii Remotes in Wii games, a normal controller everywhere else. Now: ${s.optString("mode")}."
            }
    }
}
