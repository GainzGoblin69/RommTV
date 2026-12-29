package rommtv

/**
 * The consoles this app plays, each with the same emulator core RomM TV uses on Android, so their in-game saves
 * are the same file. [emulators] is what RomM files the saves under (RommSync.WEB_CORES in the Android app).
 */
class Console(
    val name: String,
    val slugs: List<String>,
    val core: String,
    val emulators: List<String>,
    val extensions: List<String>,
    val keepZipped: Boolean = false,
    /** Fetch the platform's firmware from RomM too. */
    val bios: Boolean = false,
    /** Runs in a program of its own instead of RetroArch (see OwnProgram), with saves that are folders packed into one file. */
    val addon: Boolean = false,
    /** Runs in RetroArch, with saves that are folders (see FolderGames). */
    val folder: SaveFolder? = null,
    /** The graphics choices, when there are any: how many times as sharp as the console, by choice, as this core's setting. */
    val sharpness: Pair<String, (Int) -> String>? = null,
    /** For consoles with two screens: the core's setting for how they're shown, and its values for Screens.choices. */
    val screens: Pair<String, List<String>>? = null,
    /** The core's name in RetroArch, which its settings are kept under. */
    val coreName: String = "",
) {
    /** Where the core keeps saves inside the game's save folder, and which files there are saves. */
    class SaveFolder(val path: String, val saves: Regex)

    /** Whether its saves are packed into one file for RomM. */
    val packed get() = addon || folder != null
    val isSwitch get() = "switch" in slugs
    val isWii get() = "wii" in slugs
}

object Consoles {
    private val DISCS = listOf("rvz", "iso", "ciso", "gcz", "wia")

    val all =
        listOf(
            Console("NES", listOf("nes", "famicom"), "fceumm", listOf("fceumm", "nestopia"), listOf("nes", "unf", "unif", "fds"), bios = true),
            Console("Super Nintendo", listOf("snes", "sfam"), "snes9x", listOf("snes9x"), listOf("smc", "sfc", "swc", "fig")),
            Console("Game Boy", listOf("gb"), "gambatte", listOf("gambatte", "mgba"), listOf("gb", "gbc")),
            Console("Game Boy Color", listOf("gbc"), "gambatte", listOf("gambatte", "mgba"), listOf("gbc", "gb")),
            Console("Game Boy Advance", listOf("gba"), "mgba", listOf("mgba"), listOf("gba")),
            Console("Nintendo 64", listOf("n64"), "mupen64plus_next", listOf("mupen64plus_next", "parallel_n64"), listOf("n64", "z64", "v64")),
            Console(
                "Genesis / Mega Drive",
                listOf("genesis", "megadrive", "genesis-slash-megadrive"),
                "genesis_plus_gx",
                listOf("genesis_plus_gx"),
                listOf("gen", "smd", "md", "bin", "68k"),
            ),
            Console("Master System", listOf("sms", "mastersystem"), "genesis_plus_gx", listOf("genesis_plus_gx"), listOf("sms")),
            Console("Game Gear", listOf("gamegear", "gg"), "genesis_plus_gx", listOf("genesis_plus_gx"), listOf("gg")),
            Console(
                "PlayStation",
                listOf("psx", "ps", "playstation"),
                "pcsx_rearmed",
                listOf("pcsx_rearmed", "mednafen_psx_hw"),
                listOf("iso", "pbp", "chd", "cue", "m3u"),
                bios = true,
            ),
            Console("TurboGrafx-16", listOf("tg16", "pcengine", "pce"), "mednafen_pce_fast", listOf("mednafen_pce"), listOf("pce", "bin")),
            Console("Atari 2600", listOf("atari2600"), "stella", listOf("stella2014"), listOf("a26", "bin")),
            Console("Atari 7800", listOf("atari7800"), "prosystem", listOf("prosystem"), listOf("a78", "bin")),
            Console("Atari Lynx", listOf("lynx"), "handy", listOf("handy"), listOf("lnx"), bios = true),
            Console("Neo Geo Pocket", listOf("neo-geo-pocket", "ngp"), "mednafen_ngp", listOf("mednafen_ngp"), listOf("ngp", "ngc")),
            Console("Neo Geo Pocket Color", listOf("neo-geo-pocket-color", "ngpc"), "mednafen_ngp", listOf("mednafen_ngp"), listOf("ngc", "ngp")),
            Console("WonderSwan", listOf("wonderswan", "ws"), "mednafen_wswan", listOf("mednafen_wswan"), listOf("ws", "wsc")),
            Console("WonderSwan Color", listOf("wonderswan-color", "wsc"), "mednafen_wswan", listOf("mednafen_wswan"), listOf("wsc", "ws")),
            Console(
                "Arcade",
                listOf("arcade", "fbneo", "neogeoaes", "neogeomvs", "neogeo"),
                "fbneo",
                listOf("fbneo"),
                listOf("zip"),
                keepZipped = true,
                bios = true,
            ),
            Console(
                "Nintendo DS",
                listOf("nds"),
                "melondsds",
                listOf("melonds", "desmume", "desmume2015"),
                listOf("nds"),
                screens = "melonds_screen_layout1" to listOf("top-bottom", "left-right", "largescreen-top"),
                coreName = "melonDS DS",
            ),
            Console(
                "Nintendo 3DS",
                listOf("3ds", "n3ds", "new-nintendo-3ds"),
                "citra",
                listOf("citra"),
                listOf("3ds", "3dsx", "cci"),
                folder =
                    Console.SaveFolder(
                        "Citra/sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000",
                        Regex("^(title/[0-9a-f]{8}/[0-9a-f]{8}/data|extdata/00000000/[0-9a-f]{8})/.+"),
                    ),
                sharpness = "citra_resolution_factor" to { n -> if (n == 1) "1x (Native)" else "${n}x" },
                screens = "citra_layout_option" to listOf("Default Top-Bottom Screen", "Side by Side", "Large Screen, Small Screen"),
                coreName = "Citra",
            ),
            Console(
                "PSP",
                listOf("psp"),
                "ppsspp",
                listOf("ppsspp"),
                listOf("iso", "cso", "pbp", "chd"),
                folder = Console.SaveFolder("PSP/SAVEDATA", Regex("^[^/]+/.+")),
                sharpness = "ppsspp_internal_resolution" to { n -> "${480 * n}x${272 * n}" },
                coreName = "PPSSPP",
            ),
            Console("GameCube", listOf("ngc", "gamecube", "gc"), "dolphin", listOf("dolphin"), DISCS + "gcm", addon = true),
            Console("Wii", listOf("wii"), "dolphin", listOf("dolphin"), listOf("wbfs") + DISCS, addon = true),
            Console("Switch", listOf("switch"), "", listOf("switch"), listOf("nsp", "xci", "nsz", "xcz", "nro"), addon = true),
        )

    private val bySlug = all.flatMap { c -> c.slugs.map { it to c } }.toMap()

    fun find(slug: String, fsSlug: String): Console? = bySlug[slug.lowercase()] ?: bySlug[fsSlug.lowercase()]
}

/** How the two screens of a DS or 3DS game are shown, chosen for each game. */
object Screens {
    val choices =
        listOf(
            Triple("stacked", "Stacked", "one above the other, like the console"),
            Triple("side", "Side by side", "both bigger on a wide screen"),
            Triple("big", "Big top screen", "the bottom one small beside it; best when touch is rarely used"),
        )

    fun of(romId: Int): String = Settings.text("screens:$romId", choices.first().first).takeIf { id -> choices.any { it.first == id } } ?: choices.first().first

    fun set(romId: Int, id: String) = Settings.setText("screens:$romId", id)

    fun name(id: String) = choices.first { it.first == id }.second
}

/** The graphics choices for the consoles in RetroArch that have them. */
object Sharpness {
    class Preset(val id: String, val scale: Int, val about: String) {
        val name = id.replaceFirstChar(Char::uppercase)
    }

    fun presets(console: Console, screen: Int = screenLines()): List<Preset> {
        // The lines of one picture at 1x: the 3DS's two screens together, or the PSP's one
        val lines = if (console.screens != null) 480 else 272
        val fit = ((screen + lines - 1) / lines).coerceIn(3, 8)
        return listOf(
            Preset("low", 1, "like the console; for laptops"),
            Preset("medium", 2, "twice as sharp as the console"),
            Preset("high", fit, "$fit times as sharp, made for this screen; needs a graphics card"),
            Preset("max", (fit * 3 / 2).coerceAtMost(10), "sharper than the screen, for smoother edges; strong graphics cards only"),
        )
    }

    private fun screenLines() =
        runCatching { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode.height }.getOrDefault(1080)
}
