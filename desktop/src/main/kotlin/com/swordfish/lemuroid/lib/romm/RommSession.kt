package com.swordfish.lemuroid.lib.romm

import com.sun.jna.platform.win32.Crypt32Util
import org.json.JSONObject
import rommtv.Dirs
import java.io.File
import java.util.Base64
import java.util.UUID

/** The Windows app's version of the Android class of the same name: which RomM server, and this PC's sign-in. */
class RommSession {
    private val file get() = File(Dirs.base, "session.json")

    private fun read(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    @Synchronized
    private fun edit(change: JSONObject.() -> Unit) {
        val json = read().apply(change)
        val temp = File(file.parentFile, "session.tmp")
        temp.writeText(json.toString())
        temp.copyTo(file, overwrite = true)
        temp.delete()
    }

    var serverUrl: String
        get() = read().optString("server")
        set(value) = edit { put("server", normalizeServer(value)) }

    /** Kept encrypted for this Windows user, so copying the file elsewhere doesn't sign anyone in. */
    val token: String?
        get() = read().optString("token").ifBlank { null }?.let { runCatching { unprotect(it) }.getOrNull() }

    val deviceId: String?
        get() = read().optString("device").ifBlank { null }

    val isSignedIn: Boolean get() = !token.isNullOrBlank()

    val clientIdentifier: String
        get() {
            read().optString("client").ifBlank { null }?.let { return it }
            val id = UUID.randomUUID().toString()
            edit { put("client", id) }
            return id
        }

    fun signIn(server: String, token: String, deviceId: String?) =
        edit {
            put("server", normalizeServer(server))
            put("token", protect(token))
            if (deviceId != null) put("device", deviceId) else remove("device")
        }

    fun saveDeviceId(id: String) = edit { put("device", id) }

    fun signOut() =
        edit {
            remove("token")
            remove("device")
        }

    private fun protect(text: String) =
        if (Dirs.isWindows) {
            Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(text.toByteArray()))
        } else {
            Base64.getEncoder().encodeToString(text.toByteArray())
        }

    private fun unprotect(text: String): String {
        val bytes = Base64.getDecoder().decode(text)
        return String(if (Dirs.isWindows) Crypt32Util.cryptUnprotectData(bytes) else bytes)
    }

    companion object {
        const val PLATFORM = "windows"

        fun normalizeServer(value: String): String {
            var s = value.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
            return s
        }
    }
}
