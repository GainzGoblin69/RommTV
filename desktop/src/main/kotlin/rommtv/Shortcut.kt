package rommtv

import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser
import timber.log.Timber
import kotlin.concurrent.thread

/** Ctrl + Alt + G, also while a game is in front. On a controller it's Select + Y held (see Gamepad). */
object Shortcut {
    @Volatile
    var onPress: () -> Unit = {}

    fun listen() {
        if (!Dirs.isWindows) return
        thread(isDaemon = true, name = "shortcut") {
            runCatching {
                if (!User32.INSTANCE.RegisterHotKey(null, 1, WinUser.MOD_CONTROL or WinUser.MOD_ALT, 'G'.code)) Timber.w("Another program uses Ctrl + Alt + G")
                val message = WinUser.MSG()
                while (User32.INSTANCE.GetMessage(message, null, 0, 0) > 0) if (message.message == WinUser.WM_HOTKEY) onPress()
            }.onFailure { Timber.w(it, "No shortcut") }
        }
    }
}
