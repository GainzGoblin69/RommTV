package rommtv

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.delay
import rommtv.ui.App
import rommtv.ui.AppState
import timber.log.Timber
import java.awt.Rectangle
import java.awt.Robot
import java.io.File
import javax.imageio.ImageIO

fun main(args: Array<String>) {
    Timber.i("RomM TV for Windows ${Version.build} started")
    Gamepad.start()
    // The build checks the packaged app really opens: it takes a picture of itself and closes
    val picture = args.indexOf("--picture").takeIf { it >= 0 }?.let { File(args[it + 1]) }
    application {
        val scope = rememberCoroutineScope()
        val state = remember { AppState(scope).also { if (it.signedIn) it.load() } }
        val icon = remember { BitmapPainter(ImageIO.read(Version::class.java.getResource("/icon.png")).toComposeImageBitmap()) }
        Window(
            onCloseRequest = ::exitApplication,
            title = "RomM TV",
            icon = icon,
            state = rememberWindowState(WindowPlacement.Floating, width = 1280.dp, height = 800.dp),
        ) {
            App(state)
            if (picture != null) {
                LaunchedEffect(Unit) {
                    delay(8000)
                    ImageIO.write(Robot().createScreenCapture(Rectangle(window.locationOnScreen, window.size)), "png", picture)
                    exitApplication()
                }
            }
        }
    }
}
