package rommtv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.BaseTSD.SIZE_T
import com.sun.jna.win32.StdCallLibrary
import timber.log.Timber

/** What a controller looks like. */
enum class PadKind(val label: String, val nintendo: Boolean = false) {
    XBOX("Xbox controller"),
    XBOX_360("Xbox 360 controller"),
    PLAYSTATION("PlayStation controller"),
    STEAM("Steam Controller"),
    JOYCONS("Joy-Con pair", true),
    JOYCON_LEFT("Joy-Con (L)", true),
    JOYCON_RIGHT("Joy-Con (R)", true),
    PRO("Switch Pro Controller", true),
    GAMECUBE("GameCube controller", true),
    SMALL("8BitDo controller"),
    OTHER("Controller"),
}

/**
 * One connected controller. [source] is how games find it (see pad/xinput.c): "S" and a number for the ones this app
 * reads itself, "X0" to "X3" for the places Windows gives Xbox-style ones. [key] is for remembering it next time.
 */
data class Pad(
    val key: String,
    val source: String,
    val kind: PadKind,
    val name: String = kind.label,
    val vendor: Int = 0,
    val pressed: Boolean = false,
    val on: Boolean = true,
)

/**
 * Some programs (Steam, for one) make a second, virtual controller that copies a real one. Two that press the same
 * buttons at the same moment, every time, are one controller.
 */
class Twins {
    private class Press(val at: Long, val source: String, val buttons: Int)

    private val last = mutableMapOf<String, Int>()
    private val presses = mutableListOf<Press>()
    private var judged = 0L
    private val runs = mutableMapOf<Set<String>, Int>()
    private val alone = mutableMapOf<Set<String>, Int>()

    /** What's pressed at [now], for every controller there is. */
    fun see(now: Long, buttons: Map<String, Int>) {
        last.keys.retainAll(buttons.keys)
        for (seen in listOf(runs, alone)) seen.keys.removeAll { pair -> !buttons.keys.containsAll(pair) }
        for ((source, held) in buttons) {
            val fresh = held and (last.put(source, held) ?: held).inv()
            if (fresh != 0) presses += Press(now, source, fresh)
        }
        // Judged a little later, as the copy may be the slower one
        for (p in presses.filter { it.at > judged && it.at <= now - WINDOW }) {
            for (other in buttons.keys - p.source) {
                val same = presses.any { it.source == other && it.buttons == p.buttons && kotlin.math.abs(it.at - p.at) <= WINDOW }
                runs.merge(setOf(p.source, other), if (same) 1 else 0) { was, one -> if (one == 0) 0 else was + 1 }
                alone.merge(setOf(p.source, other), if (same) 0 else 1) { was, one -> if (one == 0) 0 else was + 1 }
            }
        }
        judged = maxOf(judged, now - WINDOW)
        presses.removeAll { it.at < now - 3 * WINDOW }
    }

    /** Three presses in a row, seen from both sides. */
    fun same(a: String, b: String) = (runs[setOf(a, b)] ?: 0) >= 6

    /** Two presses in a row that only one of them had. */
    fun different(a: String, b: String) = (alone[setOf(a, b)] ?: 0) >= 2

    private companion object {
        const val WINDOW = 80L
    }
}

/** Who's player 1, 2, 3 and 4: your own order, the same in every emulator. */
object Players {
    /** Every connected controller, player 1 first, with the ones you switched off in between. */
    var pads by mutableStateOf<List<Pad>>(emptyList())
        private set

    /** A game is on or about to start: controllers change what they are for it, and the list stays as it was. */
    @Volatile
    var still = false

    val playing get() = pads.filter { it.on }

    /** The player [pad] is, or null when it's off. */
    fun number(pad: Pad): Int? = if (pad.on) playing.indexOfFirst { it.key == pad.key } + 1 else null

    private fun saved(name: String) = Settings.text(name, "").split('\n').filter { it.isNotBlank() }

    private var order = saved("players:order")
    private var off = saved("players:off").toSet()
    private var found = emptyList<Pad>()

    /** Copies of other controllers, which don't count. */
    private var copies = emptyList<Pad>()
    val twins = Twins()

    /** Makes of controllers that turned out to come with a copy, so that it's known from the start next time. */
    private var known = saved("players:copies").toSet()

    private fun isCopy(p: Pad, of: Pad, taken: MutableSet<String>): Boolean {
        val makes = listOf(p, of).map { it.key.substringBefore('#') }.sorted().joinToString("|")
        val same = twins.same(p.source, of.source)
        val different = twins.different(p.source, of.source)
        if (same && makes !in known || different && makes in known) {
            known = if (same) known + makes else known - makes
            Settings.setText("players:copies", known.joinToString("\n"))
        }
        // From memory it's one copy each: a third one may be someone else's
        return (same || makes in known && !different && of.source !in taken).also { if (it) taken += of.source }
    }

    /** Steam's own virtual controller says so. */
    private fun isSteams(p: Pad) = p.source.startsWith("X") && p.vendor == 0x28DE

    /** What's connected now, in Windows' order. */
    fun update(now: List<Pad>) {
        if (still) return
        val kept = mutableListOf<Pad>()
        val others = mutableListOf<Pad>()
        val taken = mutableSetOf<String>()
        // Steam's last, so that it's the one that goes
        for (p in now.sortedBy { isSteams(it) }) if (kept.isNotEmpty() && isSteams(p) && kept.any { !isSteams(it) } || kept.any { isCopy(p, it, taken) }) others += p else kept += p
        val before = (found.map { it.source to it.key }) to copies.map { it.source }
        found = kept
        copies = others
        if (before != (found.map { it.source to it.key }) to copies.map { it.source }) {
            Timber.i("Controllers: ${found.map { "${it.source} ${it.name} ${"%04x".format(it.vendor)}" }}, copies: ${copies.map { "${it.source} ${"%04x".format(it.vendor)}" }}")
        }
        show()
    }

    @Synchronized
    private fun show() {
        // New ones go last
        val list = found.sortedBy { p -> order.indexOf(p.key).let { if (it < 0) Int.MAX_VALUE else it } }.map { it.copy(on = it.key !in off) }
        if (list != pads) pads = list
    }

    private fun keep(list: List<Pad>) {
        val keys = list.map { it.key }
        // Ones that aren't here now keep their wish for next time, after these
        order = (keys + order.filter { it !in keys }).take(40)
        Settings.setText("players:order", order.joinToString("\n"))
        found = list
        show()
        tell()
    }

    fun move(pad: Pad, by: Int) {
        val list = pads.toMutableList()
        val from = list.indexOfFirst { it.key == pad.key }
        val to = from + by
        if (from < 0 || to !in list.indices) return
        list.add(to, list.removeAt(from))
        keep(list)
    }

    fun switch(pad: Pad) {
        off = if (pad.key in off) off - pad.key else off + pad.key
        Settings.setText("players:off", off.joinToString("\n"))
        show()
        tell()
    }

    /** The order, the way pad/xinput.c reads it. */
    val asText get() = (playing.map { it.source } + (pads.filter { !it.on } + copies).map { "-" + it.source }).joinToString(",")

    /** Whether games need the files in the pad folder to follow it. One Xbox controller works without. */
    val needed get() = pads.size > 1 || copies.isNotEmpty() || pads.any { it.source.startsWith("S") || !it.on }

    /** What a game started with those files has to know. */
    fun tell(environment: MutableMap<String, String>) {
        environment["ROMM_PAD"] = "1"
        environment["ROMM_ORDER"] = asText
        environment["ROMM_PADS"] = "${playing.count { it.source.startsWith("S") }.coerceAtMost(4)}"
        tell()
    }

    /** For the Switch add-on, which finds controllers itself: what kind each player's is. */
    val asKinds
        get() =
            (pads + copies.map { it.copy(on = false) }).joinToString(",") { p ->
                (if (p.on) "" else "-") +
                    when (p.kind) {
                        PadKind.JOYCONS -> "pair"
                        PadKind.JOYCON_LEFT -> "left"
                        PadKind.JOYCON_RIGHT -> "right"
                        else -> "v%04x".format(if (p.kind.nintendo) 0x057E else p.vendor)
                    }
            }

    // ---- changes while a game runs

    private interface Shared : StdCallLibrary {
        @Suppress("FunctionName")
        fun CreateFileMappingW(file: Pointer, security: Pointer?, protect: Int, high: Int, low: Int, name: WString): Pointer?

        @Suppress("FunctionName")
        fun MapViewOfFile(mapping: Pointer, access: Int, high: Int, low: Int, size: SIZE_T): Pointer?
    }

    private val shared: Pointer? by lazy {
        if (!Dirs.isWindows) return@lazy null
        runCatching {
            val kernel = Native.load("kernel32", Shared::class.java)
            kernel.CreateFileMappingW(Pointer.createConstant(-1L), null, 4, 0, 256, WString("Local\\RommTvOrder"))?.let { kernel.MapViewOfFile(it, 2, 0, 0, SIZE_T(256)) }
        }.onFailure { Timber.w(it, "Player order can't change during games") }.getOrNull()
    }

    private fun tell() {
        val to = shared ?: return
        val text = asText.toByteArray(Charsets.US_ASCII).copyOf(251)
        to.write(4, text, 0, text.size)
        to.setByte(255, 0)
        to.setInt(0, to.getInt(0) + 1)
    }

    // ---- what they are

    fun kind(vendor: Int, product: Int): PadKind =
        when (vendor) {
            0x28DE -> PadKind.STEAM
            0x057E ->
                when (product) {
                    0x2006, 0x2067 -> PadKind.JOYCON_LEFT
                    0x2007, 0x2066 -> PadKind.JOYCON_RIGHT
                    0x2008, 0x200E, 0x2068 -> PadKind.JOYCONS
                    0x2073, 0x0337 -> PadKind.GAMECUBE
                    else -> PadKind.PRO
                }
            0x054C -> PadKind.PLAYSTATION
            0x2DC8 -> PadKind.SMALL
            0x045E -> if (product in listOf(0x028E, 0x028F, 0x0291, 0x02A0, 0x02A1, 0x0719)) PadKind.XBOX_360 else PadKind.XBOX
            0 -> PadKind.XBOX
            else -> PadKind.OTHER
        }

    private val MAKERS =
        mapOf(
            0x0E6F to "PDP", 0x24C6 to "PowerA", 0x20D6 to "PowerA", 0x046D to "Logitech", 0x1532 to "Razer", 0x0F0D to "HORI", 0x0738 to "Mad Catz", 0x3537 to "GameSir",
            0x1038 to "SteelSeries", 0x2E24 to "Hyperkin", 0x10F5 to "Turtle Beach", 0x0B05 to "ASUS", 0x17EF to "Lenovo", 0x413D to "GPD", 0x2F24 to "AYANEO",
        )

    fun name(kind: PadKind, vendor: Int) = if (kind == PadKind.OTHER) MAKERS[vendor]?.let { "$it controller" } ?: kind.label else kind.label

    /** One of Windows' own places. */
    class Real(val index: Int, val vendor: Int, val product: Int, val pressed: Boolean)

    /**
     * The Xbox-style ones. Some may be Joy-Cons that Switch 2 Connect Slim turns into Xbox controllers ([slim], what
     * each of its players holds): they're told apart by being as many of the same make as Slim has players.
     */
    fun fromWindows(real: List<Real>, slim: List<PadKind>): List<Pad> {
        val made =
            if (slim.isEmpty()) emptyList()
            else if (real.size <= slim.size) real
            else real.groupBy { it.vendor to it.product }.values.firstOrNull { it.size == slim.size && it.first().vendor in listOf(0, 0x045E) }
                ?: real.filter { it.vendor in listOf(0, 0x045E) }.takeLast(slim.size)
        val seen = mutableMapOf<String, Int>()
        return real.map { r ->
            val held = slim.getOrNull(made.indexOf(r).takeIf { it >= 0 } ?: -1)
            val kind = held ?: kind(r.vendor, r.product)
            val same = if (held != null) "slim:${held.name}" else "X:%04x:%04x".format(r.vendor, r.product)
            val n = seen.merge(same, 1, Int::plus)
            Pad("$same#$n", "X${r.index}", kind, name(kind, r.vendor), r.vendor, r.pressed)
        }
    }

    /**
     * The same for the ones this app reads itself: in Slim's PS5 mode its players are PlayStation controllers. They
     * come after any real ones.
     */
    fun fromSlim(pads: List<Pad>, slim: List<PadKind>): List<Pad> {
        val made = pads.filter { it.kind == PadKind.PLAYSTATION }.takeLast(slim.size)
        val seen = mutableMapOf<PadKind, Int>()
        return pads.map { p ->
            val held = slim.getOrNull(made.indexOf(p)) ?: return@map p
            p.copy(key = "slim:${held.name}#${seen.merge(held, 1, Int::plus)}", kind = held, name = held.label)
        }
    }

    /** Only the automatic tests use this. */
    fun pretend(vararg some: Pad) {
        still = some.isNotEmpty()
        copies = emptyList()
        pads = some.toList()
    }
}
