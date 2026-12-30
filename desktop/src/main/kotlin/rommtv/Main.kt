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
    Dirs.moveOldData()
    com.swordfish.lemuroid.lib.romm.RaWeb.product = "RomMTV/1.0.${Version.build} (Windows)"
    // For the build's own test of updating: does what the Update button does, with an installer it already has
    args.indexOf("--install-update").takeIf { it >= 0 }?.let {
        Updater.install(File(args[it + 1]))
        return
    }
    Gamepad.start()
    Sounds.load()
    if (args.none { it == "--picture" || it == "--front-test" }) JoyCons.open()
    // The build checks the packaged app really opens: it takes a picture of itself and closes
    // Also for the build: another program's window opens in front and closes, as a game's does
    val front = args.indexOf("--front-test").takeIf { it >= 0 }?.let { File(args[it + 1]) }
    if (front != null) FrontTest.run(front)
    val picture = args.indexOf("--picture").takeIf { it >= 0 }?.let { File(args[it + 1]) }
    application {
        val scope = rememberCoroutineScope()
        val state =
            remember {
                AppState(scope, quit = ::exitApplication).also {
                    if (it.signedIn) it.load()
                    if (picture == null) it.watchForUpdates()
                }
            }
        val icon = remember { BitmapPainter(ImageIO.read(Version::class.java.getResource("/icon.png")).toComposeImageBitmap()) }
        val windowState = rememberWindowState(WindowPlacement.Floating, width = 1360.dp, height = 850.dp)
        Window(
            onCloseRequest = ::exitApplication,
            title = "RomM TV",
            icon = icon,
            state = windowState,
        ) {
            LaunchedEffect(Unit) { Front.window = window }
            LaunchedEffect(Settings.fullScreen) {
                windowState.placement = if (Settings.fullScreen) WindowPlacement.Fullscreen else WindowPlacement.Floating
            }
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
