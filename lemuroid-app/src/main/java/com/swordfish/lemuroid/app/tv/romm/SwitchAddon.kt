package com.swordfish.lemuroid.app.tv.romm

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.Settings
import com.swordfish.lemuroid.app.shared.game.BaseGameActivity
import com.swordfish.lemuroid.lib.library.SystemID
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.romm.RommClient
import com.swordfish.lemuroid.lib.romm.RommExtras
import com.swordfish.lemuroid.lib.romm.RommFirmware
import com.swordfish.lemuroid.lib.romm.RommGameFiles
import com.swordfish.lemuroid.lib.romm.RommSession
import kotlinx.coroutines.delay
import timber.log.Timber
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Switch games run in a separate add-on app that isn't part of RomM TV. Whoever runs the RomM server puts the
 * add-on ("RommTV-Switch.apk") with their own prod.keys and firmware in the Switch platform's firmware on their
 * server; RomM TV installs it from there, hands it those files, the game and its save, and starts it.
 */
object SwitchAddon {
    private const val PACKAGE = "com.gainzgoblin.rommtv.sw"
    private const val LAUNCHER_SUFFIX = ".RommLaunchActivity"
    private const val READY_SUFFIX = ".RommReadyActivity"
    private const val APK_PREFIX = "rommtv-switch"
    private const val LEGACY_PREFIX = "rommtv-legacy"
    private const val PREFS = "switch_addon"
    private const val INSTALL_WAIT_MILLIS = 180_000L
    private val BRIDGE: Uri = Uri.parse("content://$PACKAGE.bridge")

    fun isSwitch(game: Game) = game.systemId == SystemID.SWITCH.dbname

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** When the add-on was last installed or updated, or null if it isn't installed. */
    private fun installedAt(context: Context): Long? =
        try {
            context.packageManager.getPackageInfo(PACKAGE, 0).lastUpdateTime
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }

    fun isInstalled(context: Context) = installedAt(context) != null

    // ---- talking to the add-on (blocking)

    private fun call(
        context: Context,
        method: String,
        arg: String? = null,
        extras: Bundle? = null,
    ): Bundle {
        val result =
            context.contentResolver.call(BRIDGE, method, arg, extras)
                ?: throw IllegalStateException("The Switch add-on didn't answer")
        if (!result.getBoolean("ok")) throw IllegalStateException(result.getString("error") ?: "The Switch add-on had a problem")
        return result
    }

    private fun send(
        context: Context,
        file: File,
        name: String,
    ) {
        val out = context.contentResolver.openOutputStream(Uri.withAppendedPath(BRIDGE, name), "w") ?: error("The Switch add-on didn't take $name")
        out.use { o -> file.inputStream().use { it.copyTo(o) } }
    }

    // ---- getting ready

    private fun firmware(
        context: Context,
        game: Game,
    ): List<RommFirmware> {
        val platform = RommGameFiles.platformId(Uri.parse(game.fileUri)) ?: return emptyList()
        return RommClient(RommSession(context)).firmware(platform)
    }

    private fun List<RommFirmware>.named(prefix: String) =
        firstOrNull { it.fileName.startsWith(prefix, true) && it.fileName.endsWith(".apk", true) }

    /** The version of the add-on that suits this device; the standard one if the server has nothing better. */
    private fun List<RommFirmware>.apk(context: Context): RommFirmware? {
        val legacy = if (needsLegacy(context)) named(LEGACY_PREFIX) else null
        prefs(context).edit().putBoolean("legacy_missing", needsLegacy(context) && legacy == null).apply()
        return legacy ?: named(APK_PREFIX)
    }

    /** Snapdragon 888 and older (Adreno 6xx) need the add-on's Legacy version: the standard one can crash on them. */
    private fun needsLegacy(context: Context): Boolean {
        val gpu =
            prefs(context).getString("gpu", null)
                ?: gpuName().also { if (it.isNotBlank()) prefs(context).edit().putString("gpu", it).apply() }
        return Regex("""Adreno.*?\b6\d\d\b""").containsMatchIn(gpu)
    }

    /** Something to mention when a game crashes, or null. */
    fun crashAdvice(context: Context): String? =
        if (prefs(context).getBoolean("legacy_missing", false)) {
            "This device needs the add-on's Legacy version: put RommTV-Legacy-Switch.apk in the Switch platform's firmware in RomM, scan, and choose Play again."
        } else {
            null
        }

    /** The graphics chip's name, for example "Adreno (TM) 650". Asking needs a drawing surface, so make a tiny one. */
    private fun gpuName(): String =
        runCatching {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(display, version, 0, version, 1)
            val configs = arrayOfNulls<EGLConfig>(1)
            val wanted =
                intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
                )
            EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, IntArray(1), 0)
            val context =
                EGL14.eglCreateContext(
                    display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
                )
            val surface =
                EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            // Not eglTerminate: the display is shared with the app's own drawing
            try {
                EGL14.eglMakeCurrent(display, surface, surface, context)
                GLES20.glGetString(GLES20.GL_RENDERER).orEmpty()
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, context)
            }
        }.onFailure { Timber.w(it, "Couldn't read the graphics chip's name") }.getOrDefault("")

    private fun RommFirmware.fingerprint() = "${md5.orEmpty()}-$size"

    /**
     * Installs the add-on from the server if it's missing, or when the server has a different one than last time.
     * Android asks the player to confirm. Returns a problem to show, or null when it's ready.
     */
    suspend fun ensureInstalled(
        activity: Activity,
        game: Game,
    ): String? {
        val files = runCatching { firmware(activity, game) }
        val before = installedAt(activity)
        val apk = files.getOrNull()?.apk(activity)
        if (before != null) {
            // Installed and nothing newer (or the server can't be reached): use what's there
            val last = prefs(activity).getString("apk", null)
            if (apk == null || last == apk.fingerprint()) return null
        }
        files.exceptionOrNull()?.let { return "Couldn't check your RomM server for the Switch add-on: ${it.message}" }
        if (apk == null) {
            return "Switch games need the RomM TV Switch add-on. Upload RommTV-Switch.apk to the Switch platform's firmware in RomM, then try again."
        }
        if (!activity.packageManager.canRequestPackageInstalls()) {
            runCatching {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            }
            return "Allow RomM TV to install apps, then come back and choose Play again."
        }
        val temp = File(activity.cacheDir, "switch-addon.apk")
        try {
            val client = RommClient(RommSession(activity))
            client.download(client.firmwareUrl(apk), temp)
            AppUpdater.commit(activity, temp, PACKAGE)
        } finally {
            temp.delete()
        }
        val deadline = System.currentTimeMillis() + INSTALL_WAIT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            val now = installedAt(activity)
            if (now != null && now != before) {
                prefs(activity).edit().putString("apk", apk.fingerprint()).apply()
                return null
            }
            delay(700)
        }
        return if (before != null) null else "The Switch add-on wasn't installed. Choose Play to try again."
    }

    /** Hands the add-on the owner's keys (and firmware, if there is one) from the server. Blocking. */
    fun ensureKeys(
        context: Context,
        game: Game,
    ): String? {
        val status = call(context, "status")
        if (status.getBoolean("keys") && status.getBoolean("firmware")) return null
        val files =
            runCatching { firmware(context, game) }.getOrElse {
                return if (status.getBoolean("keys")) null else "Couldn't get the Switch keys from your RomM server: ${it.message}"
            }
        val work = File(context.cacheDir, "switch-setup")
        work.deleteRecursively()
        work.mkdirs()
        try {
            val client = RommClient(RommSession(context))

            fun fetch(
                f: RommFirmware,
                name: String,
            ) = File(work, name).also { client.download(client.firmwareUrl(f), it) }

            val zips = files.filter { it.fileName.endsWith(".zip", true) }
            val keyZip = zips.firstOrNull { "key" in it.fileName.lowercase() }
            if (!status.getBoolean("keys")) {
                files.firstOrNull { it.fileName.endsWith("prod.keys", true) }?.let { fetch(it, "prod.keys") }
                files.firstOrNull { it.fileName.endsWith("title.keys", true) }?.let { fetch(it, "title.keys") }
                if (!File(work, "prod.keys").exists() && keyZip != null) unzipKeys(fetch(keyZip, "keys.zip"), work)
                if (File(work, "prod.keys").length() == 0L) {
                    return "Your prod.keys file isn't in RomM's firmware for the Switch platform. Upload it there (not as a game), then try again."
                }
                send(context, File(work, "prod.keys"), "prod.keys")
                File(work, "title.keys").takeIf { it.length() > 0 }?.let { send(context, it, "title.keys") }
                call(context, "installKeys")
            }
            if (!status.getBoolean("firmware")) {
                // Many games run without it, so a problem here doesn't stop the game
                val zip =
                    zips.filter { it != keyZip }.let { rest -> rest.firstOrNull { "firmware" in it.fileName.lowercase() } ?: rest.maxByOrNull { it.size } }
                val loose = files.filter { it.fileName.endsWith(".nca", true) }
                if (zip != null || loose.isNotEmpty()) {
                    runCatching {
                        val packed =
                            if (zip != null) fetch(zip, "firmware.zip") else zipLoose(loose, File(work, "firmware.zip")) { fetch(it, "part.nca") }
                        send(context, packed, "firmware.zip")
                        call(context, "installFirmware")
                    }.onFailure { Timber.w(it, "Couldn't install the Switch firmware") }
                }
            }
            return null
        } finally {
            work.deleteRecursively()
        }
    }

    /** Firmware kept as separate .nca files on the server, made into the one zip the add-on takes. */
    private fun zipLoose(
        files: List<RommFirmware>,
        into: File,
        fetch: (RommFirmware) -> File,
    ): File {
        ZipOutputStream(into.outputStream().buffered()).use { zip ->
            zip.setLevel(0)
            files.forEach { f ->
                val part = fetch(f)
                zip.putNextEntry(ZipEntry(f.fileName.substringAfterLast('/')))
                part.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                part.delete()
            }
        }
        return into
    }

    private fun unzipKeys(
        zip: File,
        into: File,
    ) {
        ZipInputStream(zip.inputStream().buffered()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val name = entry.name.substringAfterLast('/').lowercase()
                if (name == "prod.keys" || name == "title.keys") File(into, name).outputStream().use { input.copyTo(it) }
            }
        }
    }

    // ---- Low / Medium / High / Max, chosen for each game

    private const val DEFAULT_PRESET = "medium"

    fun preset(
        context: Context,
        game: Game,
    ): String = prefs(context).getString("preset:" + game.fileUri, null) ?: DEFAULT_PRESET

    fun setPreset(
        context: Context,
        game: Game,
        id: String,
    ) = prefs(context).edit().putString("preset:" + game.fileUri, id).apply()

    /** The presets and what each means on this screen. Blocking. */
    fun presets(context: Context): List<Pair<String, String>> {
        val b = call(context, "presets")
        return b.getStringArray("ids").orEmpty().zip(b.getStringArray("titles").orEmpty())
    }

    /** Sets the emulator up for this game. Blocking. */
    fun applyPreset(
        context: Context,
        game: Game,
    ) {
        call(context, "applyPreset", preset(context, game))
    }

    // ---- frame generation, chosen for each game (blocking, apart from reading the choice)

    class Frames(val options: List<Pair<String, String>>, val supported: Boolean, val installed: Boolean)

    fun frames(context: Context): Frames {
        val b = call(context, "frames")
        return Frames(
            b.getStringArray("ids").orEmpty().zip(b.getStringArray("titles").orEmpty()),
            b.getBoolean("supported"),
            b.getBoolean("installed"),
        )
    }

    fun frameChoice(
        context: Context,
        game: Game,
    ): String = prefs(context).getString("frames:" + game.fileUri, null) ?: "off"

    /** Remembers the choice; turning it on also fetches the owner's Lossless.dll from the server if it's needed. */
    fun setFrames(
        context: Context,
        game: Game,
        id: String,
    ) {
        if (id != "off") installLossless(context, game)
        prefs(context).edit().putString("frames:" + game.fileUri, id).apply()
    }

    private fun installLossless(
        context: Context,
        game: Game,
    ) {
        if (frames(context).installed) return
        val file =
            firmware(context, game).firstOrNull { it.fileName.endsWith("lossless.dll", true) }
                ?: throw IllegalStateException("Lossless.dll isn't in the Switch platform's firmware in RomM. Add it there, scan, and try again")
        val temp = File(context.cacheDir, "lossless.dll")
        try {
            val client = RommClient(RommSession(context))
            client.download(client.firmwareUrl(file), temp)
            send(context, temp, "lossless.dll")
            call(context, "installLossless")
        } finally {
            temp.delete()
        }
    }

    fun applyFrames(
        context: Context,
        game: Game,
    ) {
        val choice = frameChoice(context, game)
        // The add-on may have been reinstalled since; without the file the game just runs without extra frames
        if (choice != "off") runCatching { installLossless(context, game) }.onFailure { Timber.w(it, "No frame generation") }
        call(context, "applyFrames", choice)
    }

    // ---- the emulator's log, for the owner to send when a game won't work

    const val LOG = "switch-log.txt"

    internal fun logFile(context: Context) = File(context.cacheDir, LOG)

    /** Something to share the log with, readable only by the app that's picked. Blocking. */
    fun shareLog(
        context: Context,
        game: Game,
    ): Intent {
        call(context, "log")
        val file = logFile(context)
        val about =
            "${game.title}\nRomM TV ${com.swordfish.lemuroid.BuildConfig.VERSION_NAME}, ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}\n" +
                "Update used: ${usesUpdate(context, game)} ${version(context, game)}\n" +
                RommSync.romId(game)?.let { id ->
                    val files = RommGameFiles(context)
                    listOf(RommExtras.UPDATE, RommExtras.DLC).flatMap { kind -> files.extras(id, kind).map { "$kind: ${it.name} (${it.length()} bytes)\n" } }.joinToString("")
                }.orEmpty() + "\n"
        val input = context.contentResolver.openInputStream(Uri.withAppendedPath(BRIDGE, "log.txt")) ?: error("The add-on gave no log")
        file.outputStream().use { out ->
            out.write(about.toByteArray())
            input.use { it.copyTo(out) }
        }
        val uri = Uri.Builder().scheme("content").authority(context.packageName + ".games").appendPath("log").appendPath(LOG).build()
        val send =
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = android.content.ClipData.newRawUri(LOG, uri) }
        return Intent.createChooser(send, "Send the log")
    }

    // ---- updates and DLC, from the game's own folder in RomM

    fun usesUpdate(
        context: Context,
        game: Game,
    ) = prefs(context).getBoolean("update:" + game.fileUri, true)

    fun setUsesUpdate(
        context: Context,
        game: Game,
        on: Boolean,
    ) = prefs(context).edit().putBoolean("update:" + game.fileUri, on).apply()

    /** The version the update brings, once the add-on has read it; blank before that. */
    fun version(
        context: Context,
        game: Game,
    ): String = prefs(context).getString("version:" + game.fileUri, null).orEmpty()

    /** The update and DLC files to play with, readable by the add-on (and nothing else). */
    private fun shareExtras(
        context: Context,
        game: Game,
    ): ArrayList<String> {
        val romId = RommSync.romId(game) ?: return arrayListOf()
        val files = RommGameFiles(context)
        val kinds = listOfNotNull(RommExtras.UPDATE.takeIf { usesUpdate(context, game) }, RommExtras.DLC)
        return kinds.flatMapTo(arrayListOf()) { kind ->
            files.extras(romId, kind).map { file ->
                val uri =
                    Uri.Builder().scheme("content").authority(context.packageName + ".games")
                        .appendPath(romId.toString()).appendPath("extras").appendPath(kind).appendPath(file.name).build()
                context.grantUriPermission(PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                uri.toString()
            }
        }
    }

    /** Has the add-on read them. Returns something to mention, or null. Blocking. */
    fun checkExtras(
        context: Context,
        game: Game,
    ): String? {
        val romId = RommSync.romId(game) ?: return null
        val files = RommGameFiles(context)
        val shared = shareExtras(context, game)
        if (files.extras(romId, RommExtras.UPDATE).isEmpty()) prefs(context).edit().remove("version:" + game.fileUri).apply()
        if (shared.isEmpty()) return null
        val said =
            call(
                context,
                "extras",
                shareGame(context, game).toString(),
                Bundle().apply {
                    putStringArrayList("files", shared)
                    putString("programId", programId(context, game))
                },
            )
        val update = said.getString("update").orEmpty().removePrefix("v")
        if (update.isNotBlank()) prefs(context).edit().putString("version:" + game.fileUri, update).apply()
        val unread =
            listOfNotNull(
                "update".takeIf { update.isBlank() && usesUpdate(context, game) && files.extras(romId, RommExtras.UPDATE).isNotEmpty() },
                "DLC".takeIf { said.getInt("dlc") == 0 && files.extras(romId, RommExtras.DLC).isNotEmpty() },
            )
        if (unread.isEmpty()) return null
        return "This game's ${unread.joinToString(" and ")} couldn't be used, so you played without. It may need newer keys than the " +
            "prod.keys in RomM, or belong to another version of the game."
    }

    // ---- graphics drivers (blocking)

    class Drivers(
        val gpu: String,
        val options: List<Pair<String, String>>,
        val choice: String,
        val lastCrash: String?,
    )

    fun drivers(context: Context): Drivers {
        val b = call(context, "drivers")
        return Drivers(
            b.getString("gpu").orEmpty(),
            b.getStringArray("ids").orEmpty().zip(b.getStringArray("titles").orEmpty()),
            b.getString("choice").orEmpty(),
            b.getString("lastExit"),
        )
    }

    /** Puts the chosen driver (the recommended one, unless you picked another) in place before a game. */
    fun prepareDriver(context: Context) {
        call(context, "prepareDriver")
    }

    fun useDriver(
        context: Context,
        id: String,
    ): String = call(context, "useDriver", id).getString("title").orEmpty()

    fun clearShaders(context: Context) {
        call(context, "clearShaders")
    }

    // ---- saves (see FolderSaves)

    /** The game's id, read by the add-on from the game file and remembered. */
    private fun programId(
        context: Context,
        game: Game,
    ): String {
        prefs(context).getString("id:" + game.fileUri, null)?.let { return it }
        val uri = shareGame(context, game)
        val id = call(context, "programId", uri.toString()).getString("programId") ?: error("The game has no id")
        prefs(context).edit().putString("id:" + game.fileUri, id).apply()
        return id
    }

    /** Fetches this game's save into [bundle]. False when there's no save yet; throws if the add-on can't say. */
    fun packSave(
        context: Context,
        game: Game,
        bundle: File,
    ): Boolean {
        val packed = call(context, "packSave", programId(context, game))
        if (packed.getInt("files") == 0) {
            bundle.delete()
            return false
        }
        bundle.parentFile?.mkdirs()
        val temp = File(bundle.parentFile, bundle.name + ".tmp")
        val input = context.contentResolver.openInputStream(Uri.withAppendedPath(BRIDGE, "save-out.zip")) ?: error("The add-on gave no save")
        input.use { i -> temp.outputStream().use { i.copyTo(it) } }
        // Only replace the bundle when the save actually changed, so its date means "last saved"
        if (!bundle.exists() || !temp.readBytes().contentEquals(bundle.readBytes())) {
            temp.copyTo(bundle, overwrite = true)
            bundle.setLastModified(packed.getLong("modified"))
        }
        temp.delete()
        return true
    }

    fun unpackSave(
        context: Context,
        game: Game,
        bundle: File,
    ) {
        send(context, bundle, "save-in.zip")
        call(context, "unpackSave", programId(context, game))
    }

    // ---- starting a game

    private fun gameFile(
        context: Context,
        game: Game,
    ): File? = RommSync.romId(game)?.let { RommGameFiles(context).primaryFile(it) }

    /** Lets the add-on (and nothing else) read this one game file. */
    private fun shareGame(
        context: Context,
        game: Game,
    ): Uri {
        val romId = RommSync.romId(game) ?: error("This game isn't from RomM")
        val file = gameFile(context, game) ?: error("The game isn't downloaded yet")
        val uri =
            Uri.Builder().scheme("content").authority(context.packageName + ".games")
                .appendPath(romId.toString()).appendPath(file.name).build()
        context.grantUriPermission(PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return uri
    }

    private fun screen(
        context: Context,
        suffix: String,
    ): String? =
        context.packageManager.getPackageInfo(PACKAGE, PackageManager.GET_ACTIVITIES).activities
            ?.firstOrNull { it.name.endsWith(suffix) }?.name

    /**
     * The invisible screen that gets the add-on running before it's asked anything (see GameDetailActivity.wakeAddon),
     * or null when the installed add-on is too old to have it.
     */
    fun readyIntent(context: Context): Intent? = screen(context, READY_SUFFIX)?.let { Intent().setClassName(PACKAGE, it) }

    // ---- for Settings

    /** What Settings says about the add-on, or null when it isn't installed. */
    fun installedSummary(context: Context): String? =
        installedAt(context)?.let {
            "Installed " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it))
        }

    /** Asks Android to uninstall the add-on; Android shows its own confirmation. */
    @Suppress("DEPRECATION")
    fun uninstallIntent() = Intent(Intent.ACTION_DELETE, Uri.parse("package:$PACKAGE"))

    /** Starts the game; the result comes back to [activity] like any other game's. */
    fun launch(
        activity: Activity,
        game: Game,
    ) {
        val launcher = screen(activity, LAUNCHER_SUFFIX) ?: error("The Switch add-on is out of date")
        val intent =
            Intent(Intent.ACTION_VIEW)
                .setClassName(PACKAGE, launcher)
                .setDataAndType(shareGame(activity, game), "application/octet-stream")
                .putStringArrayListExtra("extras", shareExtras(activity, game))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.runOnUiThread {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, BaseGameActivity.REQUEST_PLAY_GAME)
        }
    }
}

/** Serves one downloaded game file to the Switch add-on, read-only, and only when it's been given permission. */
class SwitchGameProvider : ContentProvider() {
    private fun file(uri: Uri): File {
        val parts = uri.pathSegments
        if (parts == listOf("log", SwitchAddon.LOG)) return SwitchAddon.logFile(context!!).takeIf { it.exists() } ?: throw FileNotFoundException()
        val romId = parts.firstOrNull()?.toIntOrNull() ?: throw FileNotFoundException()
        if (parts.size == 4 && parts[1] == "extras" && (parts[2] == RommExtras.UPDATE || parts[2] == RommExtras.DLC)) {
            return RommGameFiles(context!!).extras(romId, parts[2]).firstOrNull { it.name == parts[3] } ?: throw FileNotFoundException()
        }
        val file = RommGameFiles(context!!).primaryFile(romId) ?: throw FileNotFoundException()
        if (parts.size != 2 || parts[1] != file.name) throw FileNotFoundException()
        return file
    }

    override fun onCreate() = true

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val file = file(uri)
        val columns = projection?.map { it }?.toTypedArray() ?: arrayOf("_display_name", "_size")
        return MatrixCursor(columns).apply {
            addRow(
                columns.map {
                    when (it) {
                        "_display_name", "document_id" -> file.name
                        "_size" -> file.length()
                        "mime_type" -> "application/octet-stream"
                        "last_modified" -> file.lastModified()
                        else -> null
                    }
                }.toTypedArray(),
            )
        }
    }

    override fun getType(uri: Uri) = if (uri.lastPathSegment == SwitchAddon.LOG) "text/plain" else "application/octet-stream"

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0
}
