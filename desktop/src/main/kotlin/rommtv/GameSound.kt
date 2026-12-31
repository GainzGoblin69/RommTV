package rommtv

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.COM.COMUtils
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid.CLSID
import com.sun.jna.platform.win32.Guid.IID
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WTypes
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import timber.log.Timber
import kotlin.concurrent.thread

/**
 * Turns only the game's own sound off and on, as Windows' volume mixer does. Windows remembers that for a program
 * the next time it runs, so what's turned off here is always turned on again, also in the next game.
 */
object GameSound {
    @Volatile
    var muted = false

    /** Whether a game may still have its sound off from before. Kept on disk, in case this app was closed mid-game. */
    private var left: Boolean
        get() = Settings.text("mutedGame", "") == "yes"
        set(value) = Settings.setText("mutedGame", if (value) "yes" else "no")

    private class Com(p: Pointer) : Unknown(p) {
        fun call(at: Int, vararg args: Any?) = COMUtils.checkRC(_invokeNativeObject(at, arrayOf(pointer, *args), com.sun.jna.platform.win32.WinNT.HRESULT::class.java) as com.sun.jna.platform.win32.WinNT.HRESULT)

        fun get(at: Int, vararg args: Any?): Com {
            val out = PointerByReference()
            call(at, *args, out)
            return Com(out.value)
        }

        fun number(at: Int): Int = IntByReference().also { call(at, it) }.value

        fun other(id: String): Com {
            val out = PointerByReference()
            COMUtils.checkRC(QueryInterface(com.sun.jna.platform.win32.Guid.REFIID(IID(id)), out))
            return Com(out.value)
        }
    }

    private fun set(pids: Set<Long>, on: Boolean): Int {
        var changed = 0
        val made = PointerByReference()
        COMUtils.checkRC(Ole32.INSTANCE.CoCreateInstance(CLSID("{BCDE0395-E52F-467C-8E3D-C4579291692E}"), null, WTypes.CLSCTX_ALL, IID("{A95664D2-9614-4F35-A746-DE8DB63617E6}"), made))
        val devices = Com(made.value)
        val device = devices.get(4, 0, 1)
        val sessions = device.get(3, com.sun.jna.platform.win32.Guid.REFIID(IID("{77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F}")), WTypes.CLSCTX_ALL, Pointer.NULL)
        val list = sessions.get(5)
        for (i in 0 until list.number(3)) {
            val session = list.get(4, i)
            val control = session.other("{BFB7FF88-7239-4FC9-8FA2-07C950BE9C6D}")
            if (runCatching { control.number(14).toLong() }.getOrDefault(0L) in pids) {
                val volume = session.other("{87CE5498-68D6-44E5-9215-6DA47EF883D8}")
                volume.call(5, if (on) 0 else 1, Pointer.NULL)
                volume.Release()
                changed++
            }
            control.Release()
            session.Release()
        }
        listOf(list, sessions, device, devices).forEach { it.Release() }
        return changed
    }

    /** Runs beside a game until it closes. */
    fun watch(process: Process) {
        if (!Dirs.isWindows) return
        muted = false
        thread(isDaemon = true, name = "game-sound") {
            runCatching {
                Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_MULTITHREADED)
                var off = left
                while (process.isAlive) {
                    if (muted != off || muted) {
                        val pids = (process.descendants().map { it.pid() }.toList() + process.pid()).toSet()
                        if (muted && !off) left = true
                        // A game that has just started may not have a sound to turn on yet
                        if (set(pids, !muted) > 0) {
                            off = muted
                            if (!muted) left = false
                        }
                    }
                    Thread.sleep(if (muted != off) 150 else 700)
                }
            }.onFailure { Timber.w(it, "Couldn't change the game's sound") }
            runCatching { Ole32.INSTANCE.CoUninitialize() }
        }
    }

    /** Before the game closes: Windows would remember that it was off. */
    fun release() {
        muted = false
    }

    /** For the build's own test: whether Windows' sound can be reached at all. */
    fun works(): String =
        runCatching {
            Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_MULTITHREADED)
            "changed ${set(setOf(-1L), true)}"
        }.getOrElse { "no: ${it.message} (${Native.getLastError()})" }
}
