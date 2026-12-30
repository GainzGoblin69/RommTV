package rommtv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.jna.platform.win32.Crypt32Util
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommException
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.Base64

/**
 * The RetroAchievements account this PC earns achievements with. Your password is never kept: only the sign-in key
 * RetroAchievements gives for it, and the web API key for the profile page, both encrypted for your Windows user.
 */
object RaAccount {
    data class Account(val username: String, val token: String, val enabled: Boolean = true, val hardcore: Boolean = false, val webKey: String? = null)

    var current by mutableStateOf(read())
        private set

    private val file get() = File(Dirs.base, "retroachievements.json")

    fun load() {
        current = read()
    }

    fun set(account: Account?) {
        if (account == null) {
            file.delete()
        } else {
            val secrets = JSONObject().put("token", account.token).put("webKey", account.webKey ?: "").toString().toByteArray()
            file.writeText(
                JSONObject().put("username", account.username).put("enabled", account.enabled).put("hardcore", account.hardcore)
                    .put("secrets", Base64.getEncoder().encodeToString(if (Dirs.isWindows) Crypt32Util.cryptProtectData(secrets) else secrets)).toString(),
            )
        }
        current = account
    }

    private fun read(): Account? =
        runCatching {
            val o = JSONObject(File(Dirs.base, "retroachievements.json").readText())
            val bytes = Base64.getDecoder().decode(o.getString("secrets"))
            val secrets = JSONObject(String(if (Dirs.isWindows) Crypt32Util.cryptUnprotectData(bytes) else bytes))
            Account(o.getString("username"), secrets.getString("token"), o.optBoolean("enabled", true), o.optBoolean("hardcore"), secrets.optString("webKey").ifBlank { null })
        }.getOrNull()

    /** Blocking. Keeps RetroAchievements' sign-in key, not the password. */
    fun signIn(username: String, password: String) {
        val answer = ask("r" to "login2", "u" to username.trim(), "p" to password)
        if (!answer.optBoolean("Success")) throw RommException(answer.optString("Error").ifBlank { "Sign in didn't work." })
        set(Account(answer.optString("User").ifBlank { username.trim() }, answer.getString("Token")))
    }

    /** What you've unlocked in a game, straight from RetroAchievements: RomM can lag behind. Blocking; null if it can't be reached. */
    fun unlocked(gameId: Int): Set<Int>? {
        val account = current ?: return null
        return runCatching {
            val answer = ask("r" to "unlocks", "u" to account.username, "t" to account.token, "g" to "$gameId", "h" to "0")
            if (!answer.optBoolean("Success")) return null
            val ids = answer.optJSONArray("UserUnlocks") ?: return emptySet()
            // Ids from 101000000 up are RetroAchievements' own notices, not achievements
            (0 until ids.length()).map { ids.getInt(it) }.filter { it < 101_000_000 }.toSet()
        }.getOrNull()
    }

    private fun ask(vararg fields: Pair<String, String>): JSONObject {
        val form = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        return RommClient.http.newCall(Request.Builder().url(RaWeb.site + "/dorequest.php").header("User-Agent", RaWeb.product).post(form).build()).execute().use { r ->
            runCatching { JSONObject(r.body!!.string()) }.getOrElse { throw RommException("RetroAchievements didn't answer properly (error ${r.code}). Try again in a bit.") }
        }
    }

    // ---- for the emulators

    /** RetroArch's own settings for this account. Nothing when you're not signed in here: you may be in RetroArch itself. */
    fun retroArch(): String {
        val account = current ?: return ""
        return """
            cheevos_enable = "${account.enabled}"
            cheevos_username = "${account.username}"
            cheevos_token = "${account.token}"
            cheevos_password = ""
            cheevos_hardcore_mode_enable = "${account.hardcore}"
            cheevos_badges_enable = "true"
            cheevos_unlock_sound_enable = "true"
            """.trimIndent() + "\n"
    }

    /** RetroArch writes all its settings back when it closes. Your sign-in shouldn't stay in there, readable to anyone. */
    fun forget(config: File) {
        val username = current?.username ?: return
        if (!config.exists()) return
        val lines = config.readLines()
        if (lines.none { it.replace(" ", "") == "cheevos_username=\"$username\"" }) return
        config.writeText(lines.filterNot { it.substringBefore('=').trim() in listOf("cheevos_username", "cheevos_token", "cheevos_password", "cheevos_enable") }.joinToString("\n") + "\n")
    }

    /** Dolphin's, as section, name and value. */
    fun dolphin(): List<Triple<String, String, String>> {
        val account = current
        val on = account?.enabled == true
        fun flag(value: Boolean) = if (value) "True" else "False"
        return listOf("Enabled" to flag(on), "Username" to account?.username.orEmpty(), "ApiToken" to account?.token.orEmpty(), "HardcoreEnabled" to flag(account?.hardcore == true))
            .map { (name, value) -> Triple("Achievements", name, value) }
    }

    // ---- what happened in the last game

    class Session(val unlocks: Map<Int, String>, val problem: String?)

    /** Reads the achievements earned, and why it didn't work if it didn't, from RetroArch's log. */
    fun session(log: File): Session {
        val lines = runCatching { log.readLines() }.getOrDefault(emptyList()).filter { "RCHEEVOS" in it.uppercase() }
        val unlocks =
            lines.mapNotNull { AWARDED.find(it) }.map { it.groupValues[1].toInt() to it.groupValues[2].trim() }.filter { it.first < 101_000_000 }
                // The same unlock can be mentioned twice, once with its description
                .groupBy({ it.first }, { it.second }).mapValues { (_, names) -> names.minByOrNull { it.length }!!.replace(Regex(" \\([^()]*\\)$"), "") }
        val problem = if (lines.any { LOGIN.containsMatchIn(it) }) "RetroAchievements didn't accept your sign-in. Sign in again under Settings" else null
        return Session(unlocks, problem)
    }

    private val AWARDED = Regex("""Awarding (?:\w+ )?achievement (\d+): (.+)""")
    private val LOGIN = Regex("""(?i)(login failed|invalid (user|token|credential)|expired token|login_failed)""")
}
