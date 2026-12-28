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

    fun start() {
        if (!Dirs.isWindows) return
        thread(isDaemon = true, name = "gamepad") {
            val input = runCatching { Native.load("xinput1_4", XInput::class.java) }.getOrElse {
                Timber.w(it, "No controller support")
                return@thread
            }
            val state = Memory(16)
            var held = 0
            var repeatAt = 0L
            while (true) {
                val index = (0..3).firstOrNull { input.XInputGetState(it, state) == 0 }
                if (connected != (index != null)) connected = index != null
                val key = if (index == null) 0 else key(state)
                val now = System.currentTimeMillis()
                if (key != held) {
                    held = key
                    if (key != 0) press(key)
                    repeatAt = now + 400
                } else if (key in ARROWS && now >= repeatAt) {
                    press(key)
                    repeatAt = now + 110
                }
                // Looking for a controller that isn't there is slow for Windows, so do it less often
                Thread.sleep(if (index == null) 1500 else 16)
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

    /** Does nothing while another window (the game) is in front. */
    private fun press(code: Int) =
        SwingUtilities.invokeLater {
            val target = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return@invokeLater
            for (id in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                target.dispatchEvent(KeyEvent(target, id, System.currentTimeMillis(), 0, code, KeyEvent.CHAR_UNDEFINED))
            }
        }
}
