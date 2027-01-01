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

        @Suppress("FunctionName")
        fun mouse_event(flags: Int, x: Int, y: Int, data: Int, extra: Long)
    }

    private val keys by lazy { Native.load("user32", Keys::class.java, W32APIOptions.DEFAULT_OPTIONS) }

    private fun handle(w: Window) = HWND(Native.getWindowPointer(w))

    fun isInFront(w: Window) = !Dirs.isWindows || runCatching { isFront(w) }.getOrDefault(true)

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
        Timber.i("The window didn't come back in front")
    }

    /** A screen as Java counts it, and in real pixels. */
    class Screen(val bounds: java.awt.Rectangle, val scale: Double) {
        val real get() = java.awt.Rectangle(bounds.x, bounds.y, (bounds.width * scale).toInt(), (bounds.height * scale).toInt())
    }

    /** The window that's in front now, to go back to. */
    fun current(): HWND? = if (Dirs.isWindows) User32.INSTANCE.GetForegroundWindow() else null

    /** The screen that window is on. */
    fun screen(of: HWND?): Screen {
        val all = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { d -> d.defaultConfiguration.let { Screen(it.bounds, it.defaultTransform.scaleX) } }
        val rect = com.sun.jna.platform.win32.WinDef.RECT()
        if (of == null || !User32.INSTANCE.GetWindowRect(of, rect)) return all.first()
        return all.firstOrNull { it.real.contains((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2) } ?: all.first()
    }

    /** The panel over a game, while it's open. */
    @Volatile
    var panel: Window? = null

    /** The guide's window has edges, which the panel is to cover. */
    fun panelOnTop() {
        val w = panel ?: return
        runCatching { User32.INSTANCE.SetWindowPos(handle(w), HWND(com.sun.jna.Pointer.createConstant(-1L)), 0, 0, 0, 0, WinUser.SWP_NOMOVE or WinUser.SWP_NOSIZE or WinUser.SWP_NOACTIVATE) }
    }

    /** Blocking: brings another of this app's windows in front, for the controller and keyboard. */
    fun raise(w: Window) {
        if (!Dirs.isWindows) return
        repeat(16) { turn ->
            runCatching {
                // Without joining in with the game's window (see bring): one that's busy would hold this up
                if (w.isShowing && !isFront(w)) if (turn % 3 == 0) User32.INSTANCE.SetForegroundWindow(handle(w)) else click(w)
                SwingUtilities.invokeLater { if (runCatching { isFront(w) }.getOrDefault(false)) (w.mostRecentFocusOwner ?: w).requestFocus() }
            }.onFailure { Timber.w(it, "Couldn't bring the panel in front") }
            Thread.sleep(150)
            if (runCatching { isFront(w) }.getOrDefault(false) && KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner != null) {
                Timber.i("The panel is in front after ${turn + 1}")
                return
            }
        }
        Timber.i("The panel isn't in front: showing ${w.isShowing}, front ${runCatching { isFront(w) }}, focus ${KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner}")
    }

    /**
     * What always works, for a window that's above all others: Windows gives the front to what's clicked. In a corner
     * where there's nothing to press, and the pointer goes back to where it was.
     */
    private fun click(w: Window) {
        val rect = com.sun.jna.platform.win32.WinDef.RECT()
        if (!User32.INSTANCE.GetWindowRect(handle(w), rect)) return
        val was = com.sun.jna.platform.win32.WinDef.POINT().also { User32.INSTANCE.GetCursorPos(it) }
        User32.INSTANCE.SetCursorPos((rect.right - 5).toLong(), (rect.top + 5).toLong())
        keys.mouse_event(2, 0, 0, 0, 0)
        keys.mouse_event(4, 0, 0, 0, 0)
        Thread.sleep(40)
        User32.INSTANCE.SetCursorPos(was.x.toLong(), was.y.toLong())
    }

    /** Back to the game. This app is in front now, so Windows lets it hand over. */
    fun giveBack(to: HWND?) {
        if (to != null && Dirs.isWindows) runCatching { User32.INSTANCE.SetForegroundWindow(to) }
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
