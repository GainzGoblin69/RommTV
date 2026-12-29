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

    /** Which of the four places for controllers are taken. */
    @Volatile
    var slots: List<Int> = emptyList()

    @Volatile
    private var leavingSince = 0L

    /** Start + Select held for a second, for games that can't be asked to look for that themselves. */
    val wantsOut get() = leavingSince.let { it != 0L && System.currentTimeMillis() - it >= 1000 }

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
            var held = 0
            var repeatAt = 0L
            while (true) {
                // Any controller can use the menus: whichever has something pressed
                var found = false
                var key = 0
                var leaving = false
                val there = mutableListOf<Int>()
                for (i in 0..3) {
                    if (input.XInputGetState(i, state) != 0) continue
                    found = true
                    there += i
                    if (key == 0) key = key(state)
                    leaving = leaving || state.getShort(4).toInt() and 0x30 == 0x30
                }
                slots = there
                if (!leaving) leavingSince = 0 else if (leavingSince == 0L) leavingSince = System.currentTimeMillis()
                if (connected != found) connected = found
                val now = System.currentTimeMillis()
                val kind = pad?.first?.RommSteamPad() ?: 0
                if (!playing) switchPad = kind == 2
                // Also left to other programs' games while this window is in the background
                if (inFront()) lastInFront = now
                val away = playing || now - lastInFront > 5000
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

    /** Does nothing while another window (the game) is in front. */
    private fun press(code: Int) =
        SwingUtilities.invokeLater {
            val target = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: Front.focus() ?: return@invokeLater
            for (id in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                target.dispatchEvent(KeyEvent(target, id, System.currentTimeMillis(), 0, code, KeyEvent.CHAR_UNDEFINED))
            }
        }
}
