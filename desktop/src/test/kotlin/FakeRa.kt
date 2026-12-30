import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** A stand-in for RetroAchievements: signing in, one game with two achievements, and the web API's profile pages. */
class FakeRa {
    /** What was asked, with the fields. */
    val asked = CopyOnWriteArrayList<Map<String, String>>()
    val unlocked = CopyOnWriteArrayList<Int>()
    val pages = CopyOnWriteArrayList<String>()

    fun awards() = asked.filter { it["r"] == "awardachievement" }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url get() = "http://127.0.0.1:${server.address.port}"

    private fun fields(text: String) =
        text.split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    init {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { x ->
            val sent = fields(x.requestURI.rawQuery.orEmpty()) + fields(String(x.requestBody.readBytes()))
            val name = x.requestURI.path.substringAfterLast('/').removeSuffix(".php")
            pages += name
            val answer = runCatching { if (name == "dorequest") game(sent) else web(name, sent) }.getOrElse { JSONObject().put("Error", "$it") }
            val bytes = answer.toString().toByteArray()
            x.sendResponseHeaders(if (name != "dorequest" && sent["y"] != "web-key") 401 else 200, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    private fun achievement(id: Int, title: String, trigger: String) =
        JSONObject().put("ID", id).put("Title", title).put("Description", "Made up (for a test)").put("Points", 5).put("Author", "me").put("Created", 1_700_000_000).put("Modified", 1_700_000_000)
            .put("BadgeName", "00001").put("Flags", 3).put("MemAddr", trigger).put("Type", JSONObject.NULL).put("Rarity", 50.0).put("RarityHardcore", 20.0)
            .put("BadgeURL", "$url/Badge/1.png").put("BadgeLockedURL", "$url/Badge/1_lock.png")

    /** What games ask. */
    private fun game(q: Map<String, String>): JSONObject {
        asked += q
        val ok = JSONObject().put("Success", true)
        fun no(error: String, code: String) = JSONObject().put("Success", false).put("Error", error).put("Code", code)
        if (q["r"] != "login2" && "t" in q && q["t"] != "ra-token") return no("Invalid credentials", "invalid_credentials")
        // The Game Boy's program is there from the start, so these count frames: the second one never comes true
        val list = JSONArray().put(achievement(101, "First Steps", "0xH0104=0xH0104.60.")).put(achievement(102, "Never", "0xH0104!=0xH0104.60."))
        return when (q["r"]) {
            "login2" ->
                if (q["p"] == "right" || q["t"] == "ra-token") {
                    ok.put("User", "Tester").put("Token", "ra-token").put("Score", 10).put("SoftcoreScore", 20).put("Messages", 0).put("Permissions", 1).put("AccountType", "Registered")
                } else {
                    no("Invalid user/password combination. Please try again", "invalid_credentials")
                }
            "gameid" -> ok.put("GameID", 55)
            "patch" ->
                ok.put(
                    "PatchData",
                    JSONObject().put("ID", 55).put("Title", "Counter").put("ConsoleID", 4).put("ImageIcon", "/Images/1.png").put("ImageIconURL", "$url/Images/1.png")
                        .put("RichPresencePatch", "").put("Achievements", list).put("Leaderboards", JSONArray()),
                )
            "achievementsets" ->
                ok.put("GameId", 55).put("Title", "Counter").put("ConsoleId", 4).put("ImageIconUrl", "$url/Images/1.png").put("RichPresenceGameId", 55).put("RichPresencePatch", "").put(
                    "Sets",
                    JSONArray().put(
                        JSONObject().put("AchievementSetId", 9).put("GameId", 55).put("Title", JSONObject.NULL).put("Type", "core").put("ImageIconUrl", "$url/Images/1.png")
                            .put("Achievements", list).put("Leaderboards", JSONArray()),
                    ),
                )
            "startsession" -> {
                val mine = JSONArray(unlocked.map { JSONObject().put("ID", it).put("When", 1_700_000_000) })
                ok.put("Unlocks", mine).put("HardcoreUnlocks", JSONArray()).put("ServerNow", System.currentTimeMillis() / 1000)
            }
            "awardachievement" -> {
                unlocked += q.getValue("a").toInt()
                ok.put("Score", 10).put("SoftcoreScore", 25).put("AchievementID", q.getValue("a").toInt()).put("AchievementsRemaining", 1)
            }
            "unlocks" -> ok.put("UserUnlocks", JSONArray(unlocked + 101_000_001)).put("GameID", 55).put("HardcoreMode", false)
            else -> ok
        }
    }

    /** What the profile page asks. */
    private fun web(name: String, q: Map<String, String>): Any {
        fun results(vararg rows: JSONObject) = JSONObject().put("Results", JSONArray(rows.toList()))
        val user = q["u"] ?: "Tester"
        return when (name) {
            "API_GetUserProfile" ->
                JSONObject().put("User", user).put("UserPic", "/UserPic/x.png").put("MemberSince", "2023-04-05 10:00:00").put("Motto", "One more level")
                    .put("TotalPoints", 1200).put("TotalSoftcorePoints", 340).put("TotalTruePoints", 2500).put("RichPresenceMsg", "Running through World 3").put("LastGameID", 55)
            "API_GetUserRecentlyPlayedGames" ->
                JSONArray(
                    listOf("Turbo Fox" to 12, "Star Courier" to 40, "Maple Quest" to 3, "Block Party" to 0, "Night Harbor" to 25).mapIndexed { i, (title, n) ->
                        JSONObject().put("GameID", 55 + i).put("Title", title).put("ConsoleName", "Game Boy").put("ImageIcon", "/Images/$i.png").put("ImageIngame", "/Images/in$i.png")
                            .put("LastPlayed", "2026-12-2${8 - i} 20:00:00").put("NumAchieved", n).put("NumPossibleAchievements", 40)
                    },
                )
            "API_GetUserRecentAchievements" ->
                JSONArray().put(
                    JSONObject().put("Title", "First Steps").put("Description", "Finish World 1").put("Points", 5).put("BadgeName", "00001").put("GameTitle", "Turbo Fox").put("GameID", 55)
                        .put("Date", "2026-12-28 20:00:00").put("HardcoreMode", 1),
                )
            "API_GetUserAwards" ->
                JSONObject().put("TotalAwardsCount", 1).put("MasteryAwardsCount", 1).put(
                    "VisibleUserAwards",
                    JSONArray().put(JSONObject().put("AwardType", "Mastery/Completion").put("AwardDataExtra", 1).put("AwardData", 56).put("Title", "Star Courier").put("ConsoleName", "Game Boy").put("AwardedAt", "2026-11-02T10:00:00+00:00")),
                )
            "API_GetUsersIFollow" -> results(JSONObject().put("User", "Friendly").put("Points", 900).put("PointsSoftcore", 5).put("IsFollowingMe", true))
            "API_GetUsersFollowingMe" -> results(JSONObject().put("User", "Friendly").put("Points", 900).put("AmIFollowing", true), JSONObject().put("User", "Fan").put("Points", 3))
            "API_GetGameInfoAndUserProgress" ->
                JSONObject().put("ID", q["g"]!!.toInt()).put("Title", "Turbo Fox").put("ConsoleName", "Game Boy").put("NumDistinctPlayers", 812).put("ImageIcon", "/Images/0.png").put("ImageIngame", "/Images/in0.png").put(
                    "Achievements",
                    JSONObject().also { all ->
                        listOf("First Steps" to "Finish World 1", "Moon Shot" to "Reach the moon without losing a life", "Collector" to "Find every hidden room").forEachIndexed { i, (title, text) ->
                            all.put(
                                "${101 + i}",
                                JSONObject().put("Title", title).put("Description", text).put("Points", 5 * (i + 1)).put("TrueRatio", 7 * (i + 1)).put("BadgeName", "0000$i").put("NumAwarded", 400 - 150 * i)
                                    .put("NumAwardedHardcore", 200 - 90 * i).put("DisplayOrder", i).also { if (i == 0) it.put("DateEarned", "2026-12-28 20:00:00") },
                            )
                        }
                    },
                )
            "API_GetGameLeaderboards" -> results(JSONObject().put("Title", "World 1 speedrun").put("Description", "Fastest time").put("Format", "TIME").put("RankAsc", true).put("TopEntry", JSONObject().put("User", "Friendly").put("FormattedScore", "1:02.33")))
            "API_GetComments" -> results(JSONObject().put("User", "Fan").put("Submitted", "2026-10-01T10:00:00Z").put("CommentText", "Great set"))
            else -> results(JSONObject().put("Name", "Turbo Fox (USA).gb").put("MD5", "0123456789abcdef").put("Labels", JSONArray().put("nointro")))
        }
    }
}
