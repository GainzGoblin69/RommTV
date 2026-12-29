package rommtv

import java.awt.KeyboardFocusManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** For the build's own test (see Main): does the window listen again after another program's was in front? */
object FrontTest {
    private fun listening() = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner != null

    fun run(out: File) {
        thread(isDaemon = true) {
            Thread.sleep(8000)
            val before = listening()
            val game = ProcessBuilder("mspaint.exe").start()
            Thread.sleep(6000)
            val during = listening()
            game.destroy()
            game.waitFor(5, TimeUnit.SECONDS)
            Thread.sleep(1500)
            val left = listening()
            Front.take()
            out.writeText("before=$before during=$during left-alone=$left after=${listening()}")
            exitProcess(0)
        }
    }
}
