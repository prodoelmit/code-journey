package me.prodoelmit.codejourney.questions

import java.util.concurrent.ConcurrentHashMap

/**
 * Hands each pending question to one agent session. In memory and process-wide: every call is atomic, a claim
 * lapses [ttlMillis] after it was made or renewed, and a restart of the IDE forgets all claims.
 *
 * A journey shown with an owner is preferred by that owner: for [preferenceMillis] after a question about it was
 * asked, only the owner can claim it, so that the session that asked the IDE to show it answers first.
 */
class QuestionClaims(
    private val clock: () -> Long = System::currentTimeMillis,
    val ttlMillis: Long = TTL_MILLIS,
    private val preferenceMillis: Long = PREFERENCE_MILLIS,
) {
    data class Claim(val owner: String, val expiresAt: Long)

    /** A pending question that could be claimed. */
    data class Candidate(val id: String, val journeyId: String?, val askedAt: Long)

    private val claims = HashMap<String, Claim>()
    private val journeyOwners = ConcurrentHashMap<String, String>()

    /**
     * Claims for [owner] the [candidates] that nobody else holds and that are not reserved for another owner;
     * those it holds already are renewed. Returns the ids it holds now.
     */
    @Synchronized
    fun claim(candidates: List<Candidate>, owner: String): List<String> {
        val now = clock()
        return candidates.filter { candidate ->
            val held = claims[candidate.id]?.takeIf { it.expiresAt > now }
            val preferred = candidate.journeyId?.let(journeyOwners::get)
            val free = held == null && (preferred == null || preferred == owner || now - candidate.askedAt >= preferenceMillis)
            if (free || held?.owner == owner) {
                claims[candidate.id] = Claim(owner, now + ttlMillis)
                true
            } else {
                false
            }
        }.map { it.id }
    }

    /** The live claim on [id], if any. */
    @Synchronized
    fun claimOf(id: String): Claim? = claims[id]?.takeIf { it.expiresAt > clock() }

    @Synchronized
    fun release(id: String) {
        claims.remove(id)
    }

    /** Questions about [journeyId] are offered to [owner] first. */
    fun prefer(journeyId: String, owner: String) {
        journeyOwners[journeyId] = owner
    }

    companion object {
        const val TTL_MILLIS = 10L * 60 * 1000
        const val PREFERENCE_MILLIS = 20L * 1000

        /** The claims of this IDE process. */
        val shared = QuestionClaims()
    }
}
