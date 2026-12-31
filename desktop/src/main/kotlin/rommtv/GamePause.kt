package rommtv

import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT.HANDLE
import com.sun.jna.win32.StdCallLibrary
import timber.log.Timber

/**
 * Holds a game still while the panel is open, for the emulators that don't pause by themselves when another window
 * is in front (RetroArch does).
 */
object GamePause {
    private interface Nt : StdCallLibrary {
        @Suppress("FunctionName")
        fun NtSuspendProcess(process: HANDLE): Int

        @Suppress("FunctionName")
        fun NtResumeProcess(process: HANDLE): Int
    }

    private val nt by lazy { Native.load("ntdll", Nt::class.java) }

    /** The game, while one runs that needs this. */
    @Volatile
    var process: Process? = null
    private var still: Process? = null

    val isHeld get() = still != null

    init {
        // Never left standing still by this app closing
        Runtime.getRuntime().addShutdownHook(Thread { go() })
    }

    private fun tell(p: Process, call: (HANDLE) -> Int) {
        val handle = Kernel32.INSTANCE.OpenProcess(0x0800, false, p.pid().toInt()) ?: return
        try {
            val result = call(handle)
            if (result != 0) Timber.i("Pausing the game: $result")
        } finally {
            Kernel32.INSTANCE.CloseHandle(handle)
        }
    }

    @Synchronized
    fun hold() {
        val p = process?.takeIf { it.isAlive } ?: return
        if (!Dirs.isWindows || still != null) return
        runCatching { tell(p) { nt.NtSuspendProcess(it) } }.onFailure { Timber.w(it, "Couldn't pause the game") }.onSuccess { still = p }
        // The game isn't talking to the controllers now, so the panel can
        Gamepad.borrowed = true
    }

    @Synchronized
    fun go() {
        val p = still ?: return
        still = null
        Gamepad.borrowed = false
        runCatching { tell(p) { nt.NtResumeProcess(it) } }.onFailure { Timber.w(it, "Couldn't go on with the game") }
    }
}
