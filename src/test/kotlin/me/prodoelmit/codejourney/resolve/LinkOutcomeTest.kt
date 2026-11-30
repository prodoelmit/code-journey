package me.prodoelmit.codejourney.resolve

import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.journeyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkOutcomeTest {
    private val text = "alpha()\nbeta()\nalpha()\n"
    private val link = JourneyLink("src/Foo.kt", "gamma()", 9999)

    private fun outcome(anchor: String, hint: Int? = null) =
        LinkOutcome.of(AnchorResolver.search(text, anchor, hint), anchor, hint, 4)

    @Test
    fun unresolvedLineIsTheHintClampedToTheFile() {
        assertEquals(4, outcome("gamma()", 9999).line)
        assertEquals(1, outcome("gamma()", -3).line)
        assertEquals(1, outcome("gamma()").line)
        assertEquals(LinkStatus.UNRESOLVED, outcome("gamma()", 2).status)
    }

    @Test
    fun missingFileHasNoLineAndSaysSoOnClick() {
        assertNull(LinkOutcome.FILE_NOT_FOUND.line)
        assertEquals("File not found: src/Foo.kt", LinkOutcome.FILE_NOT_FOUND.clickNotice(link))
    }

    @Test
    fun onlyCertainLinksAreSilentOnClick() {
        assertNull(outcome("beta()").clickNotice(link))
        assertNotNull(outcome("alpha()").clickNotice(link))
        val unresolved = outcome("gamma()", 9999).clickNotice(link)!!
        assertTrue(unresolved, unresolved.startsWith("Unresolved link: opened at line 4 (the line hint)"))
    }

    @Test
    fun doubtSurvivesRelocationButNotALostAnchor() {
        val ambiguous = outcome("alpha()")
        val found = LinkOutcome(LinkStatus.OK, 3, null)
        assertEquals(ambiguous.copy(line = 3), ambiguous.relocated(found))
        assertEquals(found, outcome("gamma()").relocated(found))
        assertEquals(LinkStatus.UNRESOLVED, found.relocated(outcome("gamma()")).status)
    }

    @Test
    fun resultListsTheLineOfEveryLinkAndDeadCitations() {
        val steps = listOf(
            JourneyStep("[a](link:0) [b](link:1) `[c](link:5)`", links = listOf(link.copy(anchor = "beta()"), link)),
            JourneyStep("[d](link:1)"),
        )
        val missing = LinkOutcome.FILE_NOT_FOUND
        val result = journeyResult(steps, listOf(listOf(outcome("beta()"), missing), emptyList()))

        assertEquals(2, result.total_links)
        assertEquals(1, result.resolved)
        assertEquals(listOf("ok" to 2, "file_not_found" to null), result.links.map { it.status to it.line })
        assertEquals(listOf(2), result.problems.map { it.link })
        assertNull(result.problems.single().line)
        assertEquals(listOf(1 to "link:0", 2 to "link:1"), result.bad_references.map { it.step to it.reference })
    }
}
