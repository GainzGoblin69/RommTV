package rommtv

import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import okhttp3.Request
import java.io.File

/** Updates the app from its own GitHub release: gets the new installer, closes, installs it and opens again. */
object Updater {
    private const val RELEASE = "https://github.com/GainzGoblin69/RommTV/releases/download/windows"

    /** The newest build's number, when it's newer than this one. */
    fun check(): Int? =
        get("$RELEASE/version.txt").use { it.body!!.string() }.trim().toIntOrNull()?.takeIf { Version.build in 1 until it }

    fun download(onProgress: (Long, Long) -> Unit): File {
        val file = File(Dirs.temp, "RommTV-Windows.msi")
        get("$RELEASE/RommTV-Windows.msi").use { r ->
            val total = r.body!!.contentLength()
            var done = 0L
            r.body!!.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
            if (total > 0 && done != total) throw RommException("The update's download stopped early. Try again.")
        }
        // Every .msi starts with these bytes; anything else is an error page
        val start = file.inputStream().use { it.readNBytes(4) }
        if (!start.contentEquals(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()))) {
            file.delete()
            throw RommException("The update didn't download properly. Try again.")
        }
        return file
    }

    /** The caller closes the app straight after this: Windows can't replace a program that's running. */
    fun install(msi: File) {
        val exe = System.getProperty("jpackage.app-path") ?: throw RommException("This copy of the app wasn't installed, so it can't update itself")
        val script = File(Dirs.temp, "update.cmd")
        script.writeText(
            listOf(
                "@echo off",
                "chcp 65001 >nul",
                "title Updating RomM TV",
                "echo Updating RomM TV. It opens again when it's done.",
                // Wait until the app has closed (ping is the pause that works in every window)
                ":wait",
                "ping -n 2 127.0.0.1 >nul",
                "tasklist /fi \"PID eq ${ProcessHandle.current().pid()}\" | find \"${ProcessHandle.current().pid()}\" >nul && goto wait",
                "msiexec /i \"${msi.path}\" /passive /norestart",
                "start \"\" \"$exe\"",
                "exit",
            ).joinToString("\r\n"),
        )
        ProcessBuilder("cmd", "/c", "start", "RomM TV", "/min", "cmd", "/c", script.path).start()
    }

    private fun get(url: String) =
        RommClient.http.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build()).execute().also {
            if (!it.isSuccessful) {
                it.close()
                throw RommException("The update page answered with error ${it.code}", it.code)
            }
        }
}
