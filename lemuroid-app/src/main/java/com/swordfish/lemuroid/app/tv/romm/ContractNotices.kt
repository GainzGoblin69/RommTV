package com.swordfish.lemuroid.app.tv.romm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.swordfish.lemuroid.R
import com.swordfish.lemuroid.lib.romm.RaWeb
import com.swordfish.lemuroid.lib.romm.RommSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Telling people about contracts: a new invitation, someone accepting or declining yours, the clock starting,
 * and a contract ending (with who won). Shown as a pop-up on the home screen, a gold badge by your
 * RetroAchievements name, and (on phones and handhelds) a notification from a check that runs about every hour.
 */
object ContractNotices {
    class Notice(val key: String, val contractId: Int, val title: String, val text: String)

    private fun seenFile(
        context: Context,
        kind: String,
    ) = File(context.applicationContext.filesDir, "contracts-seen-$kind.txt")

    private fun seen(
        context: Context,
        kind: String,
    ): Set<String> = runCatching { seenFile(context, kind).readLines().filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())

    private fun markSeen(
        context: Context,
        kind: String,
        keys: Collection<String>,
    ) {
        if (keys.isEmpty()) return
        runCatching { seenFile(context, kind).writeText((seen(context, kind) + keys).toList().takeLast(500).joinToString("\n")) }
    }

    /** Everything worth telling you about these contracts right now (seen or not). */
    private fun all(
        me: String,
        contracts: List<Contracts.Contract>,
        key: String?,
    ): List<Notice> {
        val out = mutableListOf<Notice>()
        for (c in contracts) {
            if (!c.involves(me)) continue
            val who = c.creator
            if (c.cancelled) {
                if (!c.cancelledBy.equals(me, ignoreCase = true)) {
                    out += Notice("cancelled:${c.collectionId}", c.collectionId, "${c.cancelledBy} cancelled your contract", if (c.started) "${c.game}. They're officially a gay guy for the next month." else "${c.game}. It hadn't started yet.")
                }
                continue
            }
            if (c.awaitingAnswerFrom(me)) {
                out +=
                    Notice(
                        "invite:${c.collectionId}",
                        c.collectionId,
                        "$who challenged you to a contract",
                        "${c.game} for ${Contracts.durationName(c.duration)}. Payout: ${c.reward}. Open it to accept or decline.",
                    )
            }
            if (c.isCreator(me)) {
                c.invited.forEach { u ->
                    val answer = c.answerOf(u) ?: return@forEach
                    out +=
                        Notice(
                            "answer:${c.collectionId}:${u.lowercase()}:${answer.accept}",
                            c.collectionId,
                            if (answer.accept) "$u accepted your contract" else "$u declined your contract",
                            c.game,
                        )
                }
            }
            if (c.started && c.participants.any { it.equals(me, ignoreCase = true) }) {
                out +=
                    Notice(
                        "started:${c.collectionId}",
                        c.collectionId,
                        "Contract on: ${c.game}",
                        "${Contracts.versus(c, me)}. The clock is running: ${Contracts.durationName(c.duration)}. Payout: ${c.reward}.",
                    )
            }
            if (c.finished && c.participants.any { it.equals(me, ignoreCase = true) }) {
                val leader =
                    key?.let { k -> runCatching { Contracts.standings(k, c) }.getOrNull()?.firstOrNull()?.takeIf { it.score > 0 } }
                out +=
                    Notice(
                        "ended:${c.collectionId}",
                        c.collectionId,
                        "Contract over: ${c.game}",
                        when {
                            c.wonEarly && c.wonBy.equals(me, ignoreCase = true) -> "You finished the game first and won! ${c.reward}."
                            c.wonEarly -> "${c.wonBy} finished the game first and won. ${c.reward}."
                            leader == null -> "Time's up. Open it to see who won. Payout: ${c.reward}."
                            leader.user.equals(me, ignoreCase = true) -> "You won! ${c.reward}."
                            else -> "${leader.user} won. ${c.reward}."
                        },
                    )
            }
        }
        return out
    }

    /**
     * New notices for one place they're shown ("popup" or "system"), marked as seen there.
     * The first time ever, old news is skipped (only invitations waiting for you are kept).
     */
    fun fresh(
        context: Context,
        kind: String,
        me: String,
        contracts: List<Contracts.Contract>,
        key: String?,
    ): List<Notice> {
        val firstTime = !seenFile(context, kind).exists()
        val done = seen(context, kind)
        val notices = all(me, contracts, key).filter { it.key !in done }
        val shown = if (firstTime) notices.filter { it.key.startsWith("invite:") } else notices
        markSeen(context, kind, notices.map { it.key } + "start")
        return shown
    }

    /** Invitations waiting for your answer. */
    fun invitesFor(
        me: String?,
        contracts: List<Contracts.Contract>,
    ) = contracts.count { it.awaitingAnswerFrom(me) }

    const val EXTRA_CONTRACT = "contract_id"

    /** Opens your RetroAchievements profile straight on one contract. */
    fun openIntent(
        context: Context,
        contractId: Int,
    ): Intent =
        Intent(context, RaProfileActivity::class.java)
            .putExtra(EXTRA_CONTRACT, contractId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    // ---- notifications

    private const val CHANNEL = "contracts"

    fun canNotify(context: Context) =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun post(
        context: Context,
        notice: Notice,
    ) {
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Contracts", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open =
            PendingIntent.getActivity(
                context,
                notice.contractId,
                openIntent(context, notice.contractId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_lemuroid_tiny)
                .setContentTitle(notice.title)
                .setContentText(notice.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
                .setColor(0xFFE5B530.toInt())
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        runCatching { NotificationManagerCompat.from(context).notify(notice.key.hashCode(), notification) }
    }

    /** Starts the hourly check (once; later calls keep the schedule). */
    fun schedule(context: Context) {
        val request =
            PeriodicWorkRequestBuilder<ContractCheckWork>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("romm-tv-contracts", ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

/** The hourly contract check behind the notifications. */
class ContractCheckWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val me = RetroAchievementsAccount.load(applicationContext)?.username ?: return@withContext Result.success()
            if (!RommSession(applicationContext).isSignedIn) return@withContext Result.success()
            var contracts = runCatching { Contracts.fetch(applicationContext) }.getOrElse { return@withContext Result.success() }
            // Someone finished a running contract's game: end it now, so everyone hears right away
            RaWeb.apiKey(applicationContext)?.let { key ->
                val ended =
                    contracts.filter { it.active && it.involves(me) }.count { c ->
                        Contracts.checkFinish(applicationContext, c, runCatching { Contracts.standings(key, c) }.getOrDefault(emptyList()))
                    }
                if (ended > 0) contracts = runCatching { Contracts.fetch(applicationContext) }.getOrDefault(contracts)
            }
            ContractNotices.fresh(applicationContext, "system", me, contracts, RaWeb.apiKey(applicationContext))
                .forEach { ContractNotices.post(applicationContext, it) }
            Result.success()
        }
}
