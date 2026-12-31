package com.swordfish.lemuroid.lib.romm

import java.io.File

/**
 * What there is to tell people about contracts: a new invitation, someone accepting or declining yours, the clock
 * starting, and a contract ending (with who won).
 */
object ContractNews {
    class Notice(val key: String, val contractId: Int, val title: String, val text: String)

    private fun seenFile(kind: String) = File(Contracts.folder(), "contracts-seen-$kind.txt")

    private fun seen(kind: String): Set<String> = runCatching { seenFile(kind).readLines().filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())

    private fun markSeen(
        kind: String,
        keys: Collection<String>,
    ) {
        if (keys.isEmpty()) return
        runCatching { seenFile(kind).writeText((seen(kind) + keys).toList().takeLast(500).joinToString("\n")) }
    }

    /** Everything worth telling you about these contracts right now (seen or not). */
    private fun all(
        me: String,
        contracts: List<Contracts.Contract>,
        key: String?,
        early: String,
    ): List<Notice> {
        val out = mutableListOf<Notice>()
        for (c in contracts) {
            if (!c.involves(me)) continue
            val who = c.creator
            if (c.cancelled) {
                if (!c.cancelledBy.equals(me, ignoreCase = true)) {
                    out += Notice("cancelled:${c.collectionId}", c.collectionId, "${c.cancelledBy} cancelled your contract", if (c.started) "${c.game}. $early" else "${c.game}. It hadn't started yet.")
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
        kind: String,
        me: String,
        contracts: List<Contracts.Contract>,
        key: String?,
        early: String = "They're officially a gay guy for the next month.",
    ): List<Notice> {
        val firstTime = !seenFile(kind).exists()
        val done = seen(kind)
        val notices = all(me, contracts, key, early).filter { it.key !in done }
        val shown = if (firstTime) notices.filter { it.key.startsWith("invite:") } else notices
        markSeen(kind, notices.map { it.key } + "start")
        return shown
    }
}
