package me.prodoelmit.codejourney.questions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class QuestionClaimsTest {
    private val now = AtomicLong(1_000_000)
    private val claims = QuestionClaims({ now.get() }, ttlMillis = 600_000, preferenceMillis = 20_000)

    private fun candidates(count: Int, journey: String = "j-1", askedAt: Long = 0) =
        (1..count).map { QuestionClaims.Candidate("q-$it", journey, askedAt) }

    @Test
    fun aQuestionGoesToExactlyOneOfManyConcurrentClaimants() {
        val all = candidates(200)
        val pool = Executors.newFixedThreadPool(16)
        val start = CountDownLatch(1)
        val results = (1..16).map { who ->
            pool.submit<List<String>> {
                start.await()
                claims.claim(all, "s$who")
            }
        }
        start.countDown()
        val granted = results.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()

        assertEquals(200, granted.sumOf { it.size })
        assertEquals(all.map { it.id }.toSet(), granted.flatten().toSet())
    }

    @Test
    fun anotherOwnerGetsNothingWhileTheClaimLastsAndTheHolderGetsItRenewed() {
        assertEquals(listOf("q-1", "q-2"), claims.claim(candidates(2), "a"))
        assertEquals(emptyList<String>(), claims.claim(candidates(2), "b"))
        assertEquals("a", claims.claimOf("q-1")?.owner)

        now.addAndGet(500_000)
        assertEquals(listOf("q-1", "q-2"), claims.claim(candidates(2), "a"))
        now.addAndGet(500_000)
        // Renewed 500 s ago for 600 s: still a's.
        assertEquals(emptyList<String>(), claims.claim(candidates(2), "b"))
    }

    @Test
    fun aClaimExpiresIfTheQuestionIsNeverAnswered() {
        claims.claim(candidates(1), "a")
        now.addAndGet(599_999)
        assertEquals("a", claims.claimOf("q-1")?.owner)
        assertEquals(emptyList<String>(), claims.claim(candidates(1), "b"))

        now.addAndGet(1)
        assertNull(claims.claimOf("q-1"))
        assertEquals(listOf("q-1"), claims.claim(candidates(1), "b"))
        assertEquals("b", claims.claimOf("q-1")?.owner)
    }

    @Test
    fun releaseFreesTheQuestion() {
        claims.claim(candidates(1), "a")
        claims.release("q-1")
        assertNull(claims.claimOf("q-1"))
        assertEquals(listOf("q-1"), claims.claim(candidates(1), "b"))
    }

    @Test
    fun theOwnerOfAJourneyClaimsFirstThenAnyone() {
        claims.prefer("j-1", "owner")
        val asked = candidates(1, "j-1", askedAt = now.get())
        assertEquals(emptyList<String>(), claims.claim(asked, "other"))
        assertEquals(listOf("q-1"), claims.claim(asked, "owner"))
        claims.release("q-1")

        assertEquals(emptyList<String>(), claims.claim(asked, "other"))
        now.addAndGet(20_000)
        assertEquals(listOf("q-1"), claims.claim(asked, "other"))
        // Another journey is nobody's.
        assertTrue(claims.claim(candidates(1, "j-2", askedAt = now.get()).map { it.copy(id = "q-9") }, "other").isNotEmpty())
    }
}
