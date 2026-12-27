import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.swordfish.lemuroid.lib.romm.RommRom
import com.swordfish.lemuroid.lib.romm.RommSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import rommtv.Dirs
import rommtv.ui.App
import rommtv.ui.AppState
import java.io.File
import java.nio.file.Files
import kotlin.test.Test

/** Draws each screen to a picture (build/pictures) so its layout can be looked over. */
class PicturesTest {
    @Test
    fun draw() {
        Dirs.base = Files.createTempDirectory("rommtv").toFile()
        val roms =
            listOf("Chrono Trigger" to "snes", "Metroid Fusion" to "gba", "Tetris" to "gb", "Sonic the Hedgehog 2" to "genesis")
                .flatMap { (t, p) -> (1..6).map { "$t $it" to p } }
                .mapIndexed { i, (t, p) -> RommRom(i, 1, p, p, t, "$t.zip", 1_500_000, null, null, emptyList()) }

        fun picture(name: String, set: AppState.() -> Unit) {
            val state = AppState(CoroutineScope(Dispatchers.Default), RommSession()).apply { this.roms = roms }.apply(set)
            ImageComposeScene(1280, 800, Density(1f)) { App(state) }.use { scene ->
                scene.render(0)
                Thread.sleep(300)
                val image = scene.render(1_000_000_000)
                File("build/pictures").mkdirs()
                File("build/pictures/$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            }
        }
        picture("1-signin") { signedIn = false }
        picture("2-library") { signedIn = true }
        picture("3-game") {
            signedIn = true
            open = roms[7]
        }
        picture("4-getting") {
            signedIn = true
            open = roms[7]
            busyWith = roms[7].id
            step = "Getting the game"
            progress = 0.42f
        }
        picture("5-choice") {
            signedIn = true
            open = roms[7]
            conflict = CompletableDeferred()
        }
    }
}
