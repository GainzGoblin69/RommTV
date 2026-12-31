package rommtv

import com.sun.jna.platform.win32.Crypt32Util
import java.util.Base64

/** Text kept encrypted for your Windows user, so copying the file elsewhere doesn't give it away. */
object Secret {
    fun hide(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray().let { if (Dirs.isWindows) Crypt32Util.cryptProtectData(it) else it })

    fun show(text: String): String =
        if (text.isBlank()) "" else runCatching { Base64.getDecoder().decode(text).let { String(if (Dirs.isWindows) Crypt32Util.cryptUnprotectData(it) else it) } }.getOrDefault("")
}
