package rommtv

import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.DWORD
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import timber.log.Timber
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.Window
import javax.swing.SwingUtilities

/**
 * Gets this window back in front, and listening, after a game. Windows leaves it behind (or in front but deaf) when
 * another program's window closes, and a controller can't click on it.
 */
object Front {
    @Volatile
    var window: Window? = null

    private interface Keys : StdCallLibrary {
        @Suppress("FunctionName")
        fun keybd_event(key: Byte, scan: Byte, flags: Int, extra: Long)
    }

    private val keys by lazy { Native.load("user32", Keys::class.java, W32APIOptions.DEFAULT_OPTIONS) }

    private fun handle(w: Window) = HWND(Native.getWindowPointer(w))

    private fun isFront(w: Window) = User32.INSTANCE.GetForegroundWindow()?.pointer == handle(w).pointer

    /** Blocking, for up to a few seconds: tries until it's done. Not on the window's own thread. */
    fun take() {
        val w = window ?: return
        if (!Dirs.isWindows) return
        repeat(12) { turn ->
            runCatching {
                if (!isFront(w)) bring(w, force = turn >= 2)
                SwingUtilities.invokeAndWait { if (focus() == null) w.toFront() }
            }.onFailure { Timber.w(it, "Couldn't bring the window back") }
            Thread.sleep(250)
            val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
            if (runCatching { isFront(w) }.getOrDefault(false) && owner != null) return
        }
        Timber.w("The window didn't come back in front")
    }

    private fun bring(w: Window, force: Boolean) {
        val user = User32.INSTANCE
        val mine = handle(w)
        if (user.IsWindowVisible(mine) && w is java.awt.Frame && w.extendedState and java.awt.Frame.ICONIFIED != 0) user.ShowWindow(mine, WinUser.SW_RESTORE)
        // Windows only lets the program in front hand over, or one that has just had a key press
        if (force) {
            keys.keybd_event(0x12, 0, 0, 0)
            keys.keybd_event(0x12, 0, 2, 0)
        }
        val front = user.GetForegroundWindow()
        val here = DWORD(com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentThreadId().toLong())
        val there = front?.let { DWORD(user.GetWindowThreadProcessId(it, null).toLong()) }
        val joined = there != null && there != here && user.AttachThreadInput(here, there, true)
        user.SetForegroundWindow(mine)
        if (joined) user.AttachThreadInput(here, there, false)
    }

    /** What in this window should get key presses, if it's in front. On the window's own thread. */
    fun focus(): Component? {
        val w = window ?: return null
        if (!Dirs.isWindows || !isFront(w)) return null
        KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner?.let { return it }
        val target = w.mostRecentFocusOwner ?: w
        w.requestFocus()
        target.requestFocus()
        return target
    }
}
