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

    /** Opens the panel over another program, as over a game: it has to listen, and give the game back afterwards. */
    fun panel(out: File, state: rommtv.ui.AppState) {
        thread(isDaemon = true) {
            Thread.sleep(8000)
            val game = ProcessBuilder("mspaint.exe").start()
            Thread.sleep(6000)
            val behind = Front.current()
            val rom = com.swordfish.lemuroid.lib.romm.RommRom(1, 1, "gb", "gb", "Test Game", "t.gb", 1_000L, null, null, emptyList())
            javax.swing.SwingUtilities.invokeAndWait { state.openPanel(rom, true) }
            Thread.sleep(4000)
            val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            val about = "focus ${owner.focusOwner?.javaClass?.simpleName} in ${(owner.activeWindow as? java.awt.Frame)?.title}, windows ${java.awt.Window.getWindows().map { (it as? java.awt.Frame)?.title + " " + it.isVisible + " " + it.bounds }}"
            val over = Front.current() != behind && listening()
            val area = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds
            javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(area), "png", File(out.path + ".png"))
            javax.swing.SwingUtilities.invokeAndWait { state.closePanel() }
            Thread.sleep(2000)
            val back = Front.current() == behind
            out.writeText("panel=$over back=$back front changed=${Front.current() != behind} $about")
            game.destroy()
            exitProcess(0)
        }
    }
}
