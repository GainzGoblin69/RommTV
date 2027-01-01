package rommtv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import timber.log.Timber
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/** Drives the app with an Xbox-style controller by turning its buttons into arrow keys, Enter and Escape. */
object Gamepad {
    private interface XInput : Library {
        @Suppress("FunctionName")
        fun XInputGetState(index: Int, state: Pointer): Int
    }

    /** Whether a controller is connected: the screens show its buttons only then. */
    var connected by mutableStateOf(false)

    /** Whether it's a Steam Controller, which games need some help with. */
    var steam by mutableStateOf(false)

    /** Whether it's a Switch controller, real or from Switch 2 Connect. Games need the same help with those. */
    var switchPad by mutableStateOf(false)

    /** A game is running. Two programs can't talk to a Switch controller at once, so this one lets go of them. */
    @Volatile
    var playing = false

    /** The panel is open over a game that stands still: this app may use the controllers for now. */
    @Volatile
    var borrowed = false

    @Volatile
    private var leavingSince = 0L

    /** Start + Select held for a second, for games that can't be asked to look for that themselves. */
    val wantsOut get() = leavingSince.let { it != 0L && System.currentTimeMillis() - it >= 1000 }

    /** How far the right stick is pushed up (1) or down (-1): scrolls the guide. */
    @Volatile
    var rightStick = 0f
        private set

    /** Select + Y was held for half a second. */
    @Volatile
    var onPanel: () -> Unit = {}
    private var panelSince = 0L

    private interface Shared : com.sun.jna.win32.StdCallLibrary {
        @Suppress("FunctionName")
        fun OpenFileMappingW(access: Int, inherit: Boolean, name: com.sun.jna.WString): Pointer?

        @Suppress("FunctionName")
        fun MapViewOfFile(mapping: Pointer, access: Int, high: Int, low: Int, size: com.sun.jna.platform.win32.BaseTSD.SIZE_T): Pointer?

        @Suppress("FunctionName")
        fun UnmapViewOfFile(view: Pointer): Boolean

        @Suppress("FunctionName")
        fun CloseHandle(handle: Pointer): Boolean

        @Suppress("FunctionName")
        fun GetTickCount(): Int
    }

    private val shared by lazy { Native.load("kernel32", Shared::class.java) }
    private var view: Pointer? = null
    private var viewCheck = 0L

    /** A Steam or Switch controller while the game has it: the copy of xinput.c beside the game says what's pressed. */
    private fun fromGame(state: Memory): Boolean {
        val now = System.currentTimeMillis()
        if (view == null && now >= viewCheck) {
            viewCheck = now + 1500
            val mapping = shared.OpenFileMappingW(4, false, com.sun.jna.WString("Local\\RommTvPad"))
            if (mapping != null) {
                view = shared.MapViewOfFile(mapping, 4, 0, 0, com.sun.jna.platform.win32.BaseTSD.SIZE_T(16))
                shared.CloseHandle(mapping)
            }
        }
        val from = view ?: return false
        if (shared.GetTickCount() - from.getInt(0) !in 0..1000) {
            // That game has closed
            shared.UnmapViewOfFile(from)
            view = null
            return false
        }
        state.write(4, from.getByteArray(4, 12), 0, 12)
        return true
    }

    /** Whether Steam is open as well, which makes that controller type and move the mouse. */
    var steamOpen by mutableStateOf(false)

    fun start() {
        if (!Dirs.isWindows) return
        thread(isDaemon = true, name = "gamepad") {
            val pad = SteamPad.library()?.let { file -> runCatching { SteamPad.load(file) to Native.load(file.path, XInput::class.java) }.onFailure { Timber.w(it, "No Steam Controller support") }.getOrNull() }
            val input = pad?.second ?: runCatching { Native.load("xinput1_4", XInput::class.java) }.getOrElse {
                Timber.w(it, "No controller support")
                return@thread
            }
            var steamCheck = 0L
            var lastInFront = System.currentTimeMillis()
            var letGo = false
            val state = Memory(16)
            val own = Memory(MOST * ABOUT.toLong())
            val makes = List(4) { Memory(4).apply { clear() } }
            val here = BooleanArray(4)
            var lookAgain = 0L
            var idsAgain = 0L
            var slim = emptyList<PadKind>()
            var slimIsSony = false
            var held = 0
            var repeatAt = 0L
            while (true) {
                // Any controller can use the menus: whichever has something pressed
                var found = false
                var key = 0
                var leaving = false
                val read = System.currentTimeMillis()
                val pads = mutableListOf<Pad>()
                val real = mutableListOf<Players.Real>()
                val buttons = mutableMapOf<String, Int>()

                fun take(source: String): Boolean {
                    found = true
                    buttons[source] = state.getShort(4).toInt() and 0xFFFF
                    if (key == 0) key = key(state)
                    leaving = leaving || state.getShort(4).toInt() and 0x30 == 0x30
                    look(state)
                    return isPressed(state)
                }
                if (pad != null) {
                    for (n in 0 until pad.first.RommPads(own, MOST)) {
                        val at = n * ABOUT
                        state.write(4, own.getByteArray(at + 8L, 12), 0, 12)
                        val vendor = own.getShort(at + 4L).toInt() and 0xFFFF
                        val kind = Players.kind(vendor, own.getShort(at + 6L).toInt() and 0xFFFF)
                        val id = "S%08x".format(own.getInt(at.toLong()))
                        pads += Pad(id, id, kind, vendor = vendor, pressed = take(id))
                    }
                }
                for (i in 0..3) {
                    // Looking for one that isn't there is slow for Windows, so that's done less often
                    if (!here[i] && read < lookAgain) continue
                    val ids = if (!here[i] || read >= idsAgain) makes[i] else null
                    val there =
                        if (pad != null) pad.first.RommReal(i, own, ids).also { if (it != 0) state.write(4, own.getByteArray(0, 12), 0, 12) } != 0
                        else input.XInputGetState(i, state) == 0
                    here[i] = there
                    if (!there) continue
                    real += Players.Real(i, makes[i].getShort(0).toInt() and 0xFFFF, makes[i].getShort(2).toInt() and 0xFFFF, take("X$i"))
                }
                if (read >= lookAgain) {
                    lookAgain = read + 1200
                    slim = JoyCons.holding
                    slimIsSony = slim.isNotEmpty() && JoyCons.mode.startsWith("PS")
                }
                if (read >= idsAgain) idsAgain = read + 6000
                if (!playing) Players.twins.see(read, buttons)
                if (!playing) Players.update(if (slimIsSony) Players.fromSlim(pads, slim) + Players.fromWindows(real, emptyList()) else pads + Players.fromWindows(real, slim))
                if (playing && runCatching { fromGame(state) }.getOrDefault(false)) {
                    found = true
                    if (key == 0) key = key(state)
                    leaving = leaving || state.getShort(4).toInt() and 0x30 == 0x30
                    look(state)
                }
                rightStick = stick
                stick = 0f
                if (!panelHeld) panelSince = 0 else if (panelSince == 0L) panelSince = System.currentTimeMillis() else if (panelSince > 0 && System.currentTimeMillis() - panelSince > 500) {
                    // Once for each time it's held
                    panelSince = -1
                    onPanel()
                }
                panelHeld = false
                if (!leaving) leavingSince = 0 else if (leavingSince == 0L) leavingSince = System.currentTimeMillis()
                if (connected != found) connected = found
                val now = System.currentTimeMillis()
                val kind = pad?.first?.RommSteamPad() ?: 0
                if (!playing) switchPad = kind == 2
                // Also left to other programs' games while this window is in the background
                if (inFront()) lastInFront = now
                val away = !borrowed && (playing || now - lastInFront > 5000)
                if (away != letGo) {
                    letGo = away
                    pad?.first?.RommPadPause(if (away) 1 else 0)
                }
                val isSteam = kind == 1
                if (steam != isSteam) {
                    steam = isSteam
                    steamCheck = 0
                    Timber.i("Steam Controller ${if (isSteam) "connected" else "gone"}")
                }
                if (steam && now >= steamCheck) {
                    steamCheck = now + 20_000
                    // On its own thread: it takes long enough to miss a button press
                    thread(isDaemon = true) { steamOpen = SteamPad.steamIsOpen() }
                }
                if (key != held) {
                    held = key
                    if (key != 0) press(key)
                    repeatAt = now + 400
                } else if (key in ARROWS && now >= repeatAt) {
                    press(key)
                    repeatAt = now + 110
                }
                // Looking for a controller that isn't there is slow for Windows, so do it less often
                Thread.sleep(if (!found) 1500 else 16)
            }
        }
    }

    private var stick = 0f
    private var panelHeld = false

    private fun look(state: Memory) {
        if (state.getShort(4).toInt() and 0x8020 == 0x8020) panelHeld = true
        val y = state.getShort(14).toInt()
        if (kotlin.math.abs(y) > 8000) stick = y / 32768f
    }

    private const val MOST = 8
    private const val ABOUT = 68

    private fun isPressed(state: Memory) =
        state.getShort(4).toInt() != 0 || state.getByte(6).toInt() and 0xFF > 90 || state.getByte(7).toInt() and 0xFF > 90 ||
            (8L..14L step 2).any { kotlin.math.abs(state.getShort(it).toInt()) > 16000 }

    private val ARROWS = setOf(KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT)

    private fun key(state: Memory): Int {
        val buttons = state.getShort(4).toInt()
        val x = state.getShort(8).toInt()
        val y = state.getShort(10).toInt()
        return when {
            buttons and 0x1000 != 0 -> KeyEvent.VK_ENTER
            buttons and 0x2000 != 0 -> KeyEvent.VK_ESCAPE
            buttons and 0x100 != 0 -> KeyEvent.VK_PAGE_UP
            buttons and 0x200 != 0 -> KeyEvent.VK_PAGE_DOWN
            buttons and 0x1 != 0 || y > 18000 -> KeyEvent.VK_UP
            buttons and 0x2 != 0 || y < -18000 -> KeyEvent.VK_DOWN
            buttons and 0x4 != 0 || x < -18000 -> KeyEvent.VK_LEFT
            buttons and 0x8 != 0 || x > 18000 -> KeyEvent.VK_RIGHT
            else -> 0
        }
    }

    private fun inFront() = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow != null

    private val raising = java.util.concurrent.atomic.AtomicBoolean()

    /** Does nothing while another window (the game) is in front, unless the panel is open: then it's for the panel. */
    fun press(code: Int) {
        val panel = Front.panel
        if (panel != null && panel.isShowing && !Front.isInFront(panel)) {
            // The guide, or a click on it, took the front. The panel takes it back, and then it's pressed
            if (!raising.compareAndSet(false, true)) return
            thread(isDaemon = true) {
                try {
                    Front.raise(panel)
                    // The selection comes back a moment after the window does
                    Thread.sleep(250)
                } finally {
                    raising.set(false)
                }
                send(code)
            }
            return
        }
        send(code)
    }

    private fun send(code: Int) =
        SwingUtilities.invokeLater {
            val panel = Front.panel?.takeIf { it.isShowing }
            val target = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: panel?.let { it.mostRecentFocusOwner ?: it } ?: Front.focus() ?: return@invokeLater
            for (id in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                target.dispatchEvent(KeyEvent(target, id, System.currentTimeMillis(), 0, code, KeyEvent.CHAR_UNDEFINED))
            }
        }
}
