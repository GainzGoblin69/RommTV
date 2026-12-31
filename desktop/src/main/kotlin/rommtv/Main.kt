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
import rommtv.ui.PanelWindow
import timber.log.Timber
import java.awt.Rectangle
import java.awt.Robot
import java.io.File
import javax.imageio.ImageIO

fun main(args: Array<String>) {
    Timber.i("RomM TV for Windows ${Version.build} started")
    Dirs.moveOldData()
    com.swordfish.lemuroid.lib.romm.RaWeb.product = "RomMTV/1.0.${Version.build} (Windows)"
    com.swordfish.lemuroid.lib.romm.Contracts.romm = { com.swordfish.lemuroid.lib.romm.RommClient(com.swordfish.lemuroid.lib.romm.RommSession()) }
    com.swordfish.lemuroid.lib.romm.Contracts.folder = { Dirs.base }
    // For the build's own test of updating: does what the Update button does, with an installer it already has
    args.indexOf("--install-update").takeIf { it >= 0 }?.let {
        Updater.install(File(args[it + 1]))
        return
    }
    Gamepad.start()
    Sounds.load()
    Shortcut.listen()
    if (args.none { it == "--picture" || it == "--front-test" || it == "--panel-test" }) JoyCons.open()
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
                    Shortcut.onPress = it::togglePanel
                    Gamepad.onPanel = it::togglePanel
                    if (it.signedIn) it.load()
                    if (picture == null) it.watchForUpdates()
                    args.indexOf("--panel-test").takeIf { i -> i >= 0 }?.let { i -> FrontTest.panel(File(args[i + 1]), it) }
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
            // Music while the menus are what you're looking at
            val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
            LaunchedEffect(focused, state.busyWith != null && Gamepad.playing, state.signedIn) {
                delay(700)
                if (focused && state.signedIn && !Gamepad.playing && picture == null) MenuMusic.resume() else MenuMusic.pause()
            }
            if (picture != null) {
                LaunchedEffect(Unit) {
                    delay(8000)
                    ImageIO.write(Robot().createScreenCapture(Rectangle(window.locationOnScreen, window.size)), "png", picture)
                    exitApplication()
                }
            }
        }
        state.panel?.let { PanelWindow(state, it) }
    }
}
