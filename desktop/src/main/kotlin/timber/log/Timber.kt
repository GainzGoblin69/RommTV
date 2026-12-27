package timber.log

import rommtv.Dirs
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

/** Stands in for the Android logging library the shared code uses. Writes log.txt in the app's folder. */
object Timber {
    fun i(message: String) = write("I", message, null)

    fun w(error: Throwable?, message: String = "") = write("W", message, error)

    fun e(error: Throwable?, message: String = "") = write("E", message, error)

    @Synchronized
    private fun write(level: String, message: String, error: Throwable?) {
        val line = "${SimpleDateFormat("MM-dd HH:mm:ss").format(Date())} $level $message" +
            (error?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: "")
        println(line)
        runCatching {
            val file = File(Dirs.base, "log.txt")
            if (file.length() > 1_000_000) file.delete()
            file.appendText(line + "\n")
        }
    }
}
