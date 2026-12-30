package com.swordfish.lemuroid.app.tv.romm

import android.content.Context
import com.swordfish.lemuroid.lib.romm.RaWeb
import java.io.File

/** Where this device keeps your RetroAchievements web API key, for the profile page. */
private fun keyFile(context: Context) = File(context.applicationContext.filesDir, "ra-web-key.txt")

fun RaWeb.apiKey(context: Context): String? = runCatching { keyFile(context).readText().trim() }.getOrNull()?.ifBlank { null }

fun RaWeb.setApiKey(
    context: Context,
    key: String?,
) {
    if (key.isNullOrBlank()) keyFile(context).delete() else keyFile(context).writeText(key.trim())
}
