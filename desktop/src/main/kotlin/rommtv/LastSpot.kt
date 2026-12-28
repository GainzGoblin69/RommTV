package rommtv

import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.ptr.IntByReference
import timber.log.Timber
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Robot
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.concurrent.thread

/** A picture of where you left off in each game, for Continue Playing: taken every few seconds while you play. */
object LastSpot {
    fun file(romId: Int) = File(Dirs.spots, "$romId.jpg")

    fun watch(process: Process, romId: Int) {
        if (!Dirs.isWindows) return
        thread(isDaemon = true, name = "last-spot") {
            Thread.sleep(8000)
            while (process.isAlive) {
                runCatching { take(process.pid().toInt(), romId) }.onFailure { Timber.w(it, "No picture of the game") }
                Thread.sleep(10_000)
            }
        }
    }

    /** Only when the game's own window is in front, so nothing else on your screen is ever captured. */
    private fun take(pid: Int, romId: Int) {
        val window = User32.INSTANCE.GetForegroundWindow() ?: return
        val owner = IntByReference()
        User32.INSTANCE.GetWindowThreadProcessId(window, owner)
        if (owner.value != pid) return
        val rect = WinDef.RECT()
        if (!User32.INSTANCE.GetWindowRect(window, rect)) return
        val x = (rect.left + rect.right) / 2
        val y = (rect.top + rect.bottom) / 2
        for (device in GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices) {
            val config = device.defaultConfiguration
            val scale = config.defaultTransform.scaleX
            val b = config.bounds
            // Windows gives real pixels; Java wants them divided by the display scale
            val screen = Rectangle(b.x, b.y, (b.width * scale).toInt(), (b.height * scale).toInt())
            if (!screen.contains(x, y)) continue
            // A game that isn't full screen has other things around it: take only its own window
            val area =
                Rectangle(
                    b.x + ((rect.left - b.x) / scale).toInt(), b.y + ((rect.top - b.y) / scale).toInt(),
                    ((rect.right - rect.left) / scale).toInt(), ((rect.bottom - rect.top) / scale).toInt(),
                ).intersection(b)
            if (area.width < 100 || area.height < 100) return
            save(Robot(device).createScreenCapture(area), romId)
            return
        }
    }

    private fun save(image: BufferedImage, romId: Int) {
        // All black: a loading screen, or a display Java can't see into
        var brightest = 0
        for (i in 1..20) for (j in 1..20) {
            val rgb = image.getRGB(image.width * i / 21, image.height * j / 21)
            brightest = maxOf(brightest, rgb shr 16 and 255, rgb shr 8 and 255, rgb and 255)
        }
        if (brightest < 24) return
        val width = 960
        val small = BufferedImage(width, image.height * width / image.width, BufferedImage.TYPE_INT_RGB)
        small.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(image, 0, 0, small.width, small.height, null)
            dispose()
        }
        val temp = File(Dirs.temp, "spot-$romId.jpg")
        ImageIO.write(small, "jpg", temp)
        temp.copyTo(file(romId), overwrite = true)
        temp.delete()
    }
}
