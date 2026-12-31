package com.swordfish.lemuroid.app.tv.romm

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import com.swordfish.lemuroid.lib.romm.GuideFinder
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * The game guide, shown beside the game menu: the guide fills the left of the screen (where the paused game is)
 * and its buttons are in the menu on the right, so going back to the game is one press.
 *
 * Finds the game's top walkthrough on GameFAQs by itself (matching the game's name and console), shows it in
 * a dark, easy-to-read layout, and remembers it and your place in it. "Jump to where you are" uses what
 * RetroAchievements says about where you are: a spot you read at last time you were there, else the best
 * matching section of the guide, else the name anywhere, else its rarest word.
 */
@SuppressLint("SetJavaScriptEnabled")
class GuidePanel(
    private val activity: Activity,
    private val gameTitle: String,
    private val gameKey: String,
    private val systemId: String,
    /** Where the views live: the activity, or a second screen's context. */
    viewContext: android.content.Context = activity,
) {
    /** Called with a short line about what the guide is doing ("Section: 2. KREMWOOD FOREST"). */
    var onStatus: (String) -> Unit = {}
        set(value) {
            field = value
            value(status)
        }

    var status: String = ""
        private set(value) {
            field = value
            onStatus(value)
        }

    /** Place names from RetroAchievements' description of where you are, best first. */
    val suggestions: List<String>
        get() = GuideFinder.locationsIn(runCatching { com.swordfish.libretrodroid.RetroAchievements.richPresence() }.getOrDefault(""))

    // Mostly dark so the guide reads easily, with the paused game faintly visible behind it
    val frame = FrameLayout(viewContext).apply { setBackgroundColor(SHADE); visibility = View.GONE }
    val web: WebView =
        WebView(viewContext).apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.textZoom = 110
            isFocusable = true
            isFocusableInTouchMode = true
            // No focus outline around the guide when the controller moves into it
            if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = false
        }

    private var pendingScroll: Pair<String, Int>? = null
    private var autoPick = false

    /** The open guide is one you picked yourself, so it's kept even if its title looks different. */
    private var chosen = false

    /** If the guide's own title doesn't name this game, it's someone else's guide: find the right one. */
    private fun checkIsThisGame(
        view: WebView,
        url: String,
    ) {
        view.evaluateJavascript("document.title") { raw ->
            val pageTitle = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            if (GuideFinder.namesGame(pageTitle, gameTitle) || titleMatch(url) >= GuideFinder.MIN_MATCH) {
                if (status.startsWith("Finding") || status.startsWith("That guide")) {
                    status = if (suggestions.isEmpty()) "Guide ready" else "Guide ready · Y jumps to where you are"
                }
                reveal()
                return@evaluateJavascript
            }
            Guides.forget(activity, gameKey)
            retries++
            if (retries > 2) {
                // Stop guessing: let you pick
                autoPick = false
                status = "Couldn't find the right guide by itself. Pick $gameTitle, then a guide."
                openSearch()
                return@evaluateJavascript
            }
            status = "That guide was for another game. Finding the right one…"
            autoPick = true
            openSearch()
        }
    }

    private var retries = 0

    /** Hidden while pages load and while it finds the guide, so GameFAQs' pages never flash by. */
    private val loading =
        android.widget.TextView(viewContext).apply {
            setTextColor(Color.rgb(167, 178, 194))
            textSize = 16f
            gravity = android.view.Gravity.CENTER
            text = "Opening the guide…"
        }

    private fun conceal(message: String) {
        web.alpha = 0f
        loading.text = message
        loading.visibility = View.VISIBLE
    }

    private fun reveal() {
        // A moment for the reader layout to apply first
        web.postDelayed({
            web.alpha = 1f
            loading.visibility = View.GONE
        }, 150)
    }

    /** True after "Choose another guide": the guide you open next is kept as yours. */
    private var userPicking = false
    private var jumped = false
    private var loaded = false
    val isOpen get() = frame.visibility == View.VISIBLE

    init {
        // A gap before the menu panel so lines don't run up against it
        val gap = (32 * viewContext.resources.displayMetrics.density).toInt()
        frame.addView(
            web,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
                rightMargin = gap
                leftMargin = gap / 2
            },
        )
        frame.addView(loading, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        web.webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ) = false

                override fun onPageStarted(
                    view: WebView,
                    url: String,
                    favicon: android.graphics.Bitmap?,
                ) {
                    conceal(if (autoPick) "Finding the best guide for $gameTitle…" else "Opening the guide…")
                }

                override fun onPageFinished(
                    view: WebView,
                    url: String,
                ) {
                    view.evaluateJavascript(GuideFinder.READER_JS, null)
                    when {
                        autoPick && !GuideFinder.isGuide(url) -> autoStep(view, url)
                        GuideFinder.isGuide(url) -> {
                            if (autoPick) autoStep(view, url)
                            Guides.remember(activity, gameKey, url)
                            if (userPicking) {
                                Guides.choose(activity, gameKey)
                                chosen = true
                            }
                            if (chosen) reveal() else checkIsThisGame(view, url)
                        }
                        // Search results or a guide list you're choosing from
                        else -> reveal()
                    }
                    // After the reader layout settles, go back to where you were
                    pendingScroll?.takeIf { it.first == url }?.let { (_, y) -> view.postDelayed({ view.scrollTo(0, y) }, 600) }
                    pendingScroll = null
                }
            }
        web.setFindListener { active, count, done ->
            if (done && count > 0) status = "Match ${active + 1} of $count"
        }
    }

    fun show() {
        frame.visibility = View.VISIBLE
        if (loaded) return
        loaded = true
        val saved = Guides.saved(activity, gameKey)?.takeIf { it.chosen || titleMatch(it.url) >= GuideFinder.MIN_MATCH }
        if (saved != null) {
            // Still checked against the game when it loads, even if you picked it before
            chosen = false
            pendingScroll = saved.url to saved.scroll
            web.loadUrl(saved.url)
            status = if (suggestions.isEmpty()) "Back where you left off" else "Back where you left off · Y jumps to where you are"
        } else {
            // First time (or the saved guide was for another game): find the top walkthrough by itself
            Guides.forget(activity, gameKey)
            autoPick = true
            openSearch()
            status = "Finding the best guide for $gameTitle…"
        }
    }

    fun hide() {
        rememberPlace()
        frame.visibility = View.GONE
    }

    fun rememberPlace() {
        val url = web.url?.takeIf { GuideFinder.isGuide(it) } ?: return
        Guides.remember(activity, gameKey, url, web.scrollY)
        val key = locationKey
        if (jumped && key != null) Guides.learn(activity, gameKey, GuideFinder.guideId(url), key, url, web.scrollY)
    }

    /** Moves the controller into the guide without the page jumping (WebView would scroll to its first link). */
    fun focusGuide() {
        val y = web.scrollY
        web.requestFocus(android.view.View.FOCUS_LEFT)
        web.scrollTo(0, y)
        web.post { web.scrollTo(0, y) }
        web.postDelayed({ web.scrollTo(0, y) }, 120)
    }

    fun toTop() {
        web.scrollTo(0, 0)
        status = "Top of the guide"
    }

    /** A guide (not a search or a list of guides) is showing. */
    val onGuide get() = web.url?.let { GuideFinder.isGuide(it) } == true

    fun pageUp() = web.pageUp(false)

    fun pageDown() = web.pageDown(false)

    fun scrollBy(dy: Int) = web.scrollBy(0, dy)

    fun nextMatch() = web.findNext(true)

    private fun openSearch() {
        web.loadUrl("https://gamefaqs.gamespot.com/search?game=" + URLEncoder.encode(gameTitle, "UTF-8"))
    }

    /** This game's list of guides to pick another (or the search, if the open guide isn't this game's). */
    fun otherGuides() {
        autoPick = false
        userPicking = true
        val url = web.url.orEmpty()
        val list = Regex("^(.*/faqs)/\\d+").find(url)?.groupValues?.get(1)
        if (list != null && titleMatch(url) >= GuideFinder.MIN_MATCH) {
            status = "Pick a guide (D-pad left to reach it)"
            web.loadUrl(list)
        } else {
            status = "Pick $gameTitle, then a guide"
            openSearch()
        }
    }

    fun askFind() {
        val input = EditText(activity).apply { inputType = InputType.TYPE_CLASS_TEXT; hint = "Text to find" }
        AlertDialog.Builder(activity)
            .setTitle("Find in guide")
            .setView(input)
            .setPositiveButton("Find") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    web.setFindListener { active, count, done ->
                        if (done) status = if (count > 0) "Match ${active + 1} of $count" else "Not found: “$text”"
                    }
                    web.findAllAsync(text)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val locationKey get() = suggestions.firstOrNull()?.lowercase()?.replace(Regex("\\s+"), " ")

    fun jumpToSuggestion() {
        if (suggestions.isEmpty()) {
            status = "RetroAchievements isn't saying where you are in this game"
            return
        }
        val url = web.url
        if (url == null || !GuideFinder.isGuide(url)) {
            status = "Open a guide first, then jump to your spot"
            return
        }
        val learned = locationKey?.let { Guides.spot(activity, gameKey, GuideFinder.guideId(url), it) }
        if (learned != null) {
            status = "Your spot for “${suggestions.first()}”"
            if (learned.url == url) {
                web.scrollTo(0, learned.scroll)
            } else {
                pendingScroll = learned.url to learned.scroll
                web.loadUrl(learned.url)
            }
            jumped = true
            return
        }
        status = "Looking for “${suggestions.first()}”…"
        val candidates = org.json.JSONArray(suggestions).toString()
        web.evaluateJavascript("(${GuideFinder.LOCATE_JS})($candidates)") { raw ->
            val result = runCatching { JSONObject(org.json.JSONTokener(raw).nextValue() as String) }.getOrNull()
            val label = result?.optString("label").orEmpty()
            status =
                when (result?.optString("how")) {
                    "section" -> "Section: $label"
                    "phrase", "word" -> "Mentions “$label”"
                    else -> "This page doesn't mention “${suggestions.first()}”. Scroll to your spot and it'll be remembered."
                }
            jumped = true
        }
    }

    private fun autoStep(
        view: WebView,
        url: String,
    ) {
        when {
            url.contains("/search") ->
                view.evaluateJavascript("(${GuideFinder.PICK_GAME_JS})(${JSONObject.quote(gameTitle)}, ${JSONObject.quote(GuideFinder.platformSlug(systemId))})") { href ->
                    follow(view, href, "Couldn't find $gameTitle on GameFAQs. Pick it (D-pad left).")
                }
            Regex("/faqs/?(\\?.*)?$").containsMatchIn(url) ->
                view.evaluateJavascript("(${GuideFinder.PICK_GUIDE_JS})()") { href ->
                    follow(view, href, "Pick a guide (D-pad left)")
                    autoPick = false
                }
            GuideFinder.isGuide(url) -> {
                autoPick = false
                status = "Opened the top walkthrough · \"Choose another guide\" to switch"
            }
        }
    }

    private fun follow(
        view: WebView,
        raw: String?,
        failure: String,
    ) {
        val href = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
        if (href.isBlank()) {
            autoPick = false
            status = failure
            reveal()
        } else {
            view.loadUrl(href)
        }
    }

    /** How well a GameFAQs address's game name ("…/586135-sonic-the-hedgehog-2/…") matches this game. */
    private fun titleMatch(url: String) = GuideFinder.slugScore(url, gameTitle, GuideFinder.platformSlug(systemId))

    companion object {
        private val SHADE = Color.argb(214, 13, 17, 23)
    }
}

/** The guide picked for each game, where you were in it, and spots you read at for places in the game. */
object Guides {
        data class Saved(val url: String, val scroll: Int, val chosen: Boolean = false)

        private fun file(
            context: Context,
            key: String,
        ): File {
            val name = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
            return File(File(context.applicationContext.filesDir, "guides").apply { mkdirs() }, "$name.json")
        }

        fun saved(
            context: Context,
            key: String,
        ): Saved? =
            runCatching {
                val o = JSONObject(file(context, key).readText())
                Saved(o.getString("url"), o.optInt("scroll"), o.optBoolean("chosen"))
            }.getOrNull()

        /** Forgets the guide (and its spots) for a game, e.g. when it turns out to be for another game. */
        fun forget(
            context: Context,
            key: String,
        ) {
            file(context, key).delete()
        }

        /** Marks the guide as one you picked yourself, so it's kept even if its name doesn't look like the game's. */
        fun choose(
            context: Context,
            key: String,
        ) {
            val o = read(context, key)
            o.put("chosen", true)
            runCatching { file(context, key).writeText(o.toString()) }
        }

        private fun read(
            context: Context,
            key: String,
        ) = runCatching { JSONObject(file(context, key).readText()) }.getOrDefault(JSONObject())

        fun remember(
            context: Context,
            key: String,
            url: String,
            scroll: Int? = null,
        ) {
            val o = read(context, key)
            val sameGuide = Regex("/faqs/(\\d+)").find(o.optString("url"))?.value == Regex("/faqs/(\\d+)").find(url)?.value
            val y = scroll ?: if (o.optString("url") == url) o.optInt("scroll") else 0
            if (!sameGuide) o.remove("chosen")
            o.put("url", url).put("scroll", y)
            runCatching { file(context, key).writeText(o.toString()) }
        }

        /** A spot you read at for one place in the game ("kremwood forest"), per guide. */
        fun spot(
            context: Context,
            key: String,
            guide: String,
            place: String,
        ): Saved? =
            read(context, key).optJSONObject("spots")?.optJSONObject("$guide|$place")?.let {
                Saved(it.getString("url"), it.optInt("scroll"))
            }

        fun learn(
            context: Context,
            key: String,
            guide: String,
            place: String,
            url: String,
            scroll: Int,
        ) {
            val o = read(context, key)
            val spots = o.optJSONObject("spots") ?: JSONObject()
            spots.put("$guide|$place", JSONObject().put("url", url).put("scroll", scroll))
            o.put("spots", spots)
            runCatching { file(context, key).writeText(o.toString()) }
        }
    }

