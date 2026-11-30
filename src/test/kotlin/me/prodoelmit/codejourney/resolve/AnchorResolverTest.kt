package me.prodoelmit.codejourney.resolve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class AnchorResolverTest {
    private val source = """
        |class Greeter {
        |    fun greet(name: String) {
        |        println("Hello, ${'$'}name")
        |    }
        |
        |    fun farewell(name: String) {
        |        println("Bye, ${'$'}name")
        |    }
        |}
        |
    """.trimMargin()

    private val repeated = "start()\nstop()\nstart()\nstop()\nstart()\n"

    private fun find(anchor: String, hint: Int? = null, text: String = source): AnchorMatch {
        val match = AnchorResolver.resolve(text, anchor, hint)
        assertNotNull("no match for '$anchor'", match)
        return match!!
    }

    private fun AnchorMatch.matched(text: String = source) = text.substring(startOffset, endOffset)

    @Test
    fun exactMatch() {
        val match = find("fun farewell(name: String)")
        assertEquals(MatchKind.EXACT, match.kind)
        assertEquals(6, match.line)
        assertEquals("fun farewell(name: String)", match.matched())
        assertFalse(match.ambiguous)
    }

    @Test
    fun surroundingBlankLinesAndIndentationOfAnchorAreIgnored() {
        val match = find("\n\n    fun greet(name: String) {   \n")
        assertEquals(MatchKind.EXACT, match.kind)
        assertEquals(2, match.line)
    }

    @Test
    fun hintPicksNearestOccurrence() {
        assertEquals(1, find("start()", 1, repeated).line)
        assertEquals(3, find("start()", 3, repeated).line)
        val nearLast = find("start()", 6, repeated)
        assertEquals(5, nearLast.line)
        assertFalse(nearLast.ambiguous)
        assertEquals(3, nearLast.candidates)
    }

    @Test
    fun severalMatchesWithoutHintAreAmbiguous() {
        val match = find("start()", null, repeated)
        assertTrue(match.ambiguous)
        assertEquals(1, match.line)
    }

    @Test
    fun equidistantHintIsAmbiguousAndPicksEarliest() {
        val match = find("start()", 2, repeated)
        assertTrue(match.ambiguous)
        assertEquals(1, match.line)
    }

    @Test
    fun repeatsOnOneLineAreNotAmbiguous() {
        val match = find("x", null, "x = x + x\n")
        assertFalse(match.ambiguous)
        assertEquals(0, match.startOffset)
    }

    @Test
    fun whitespaceDifferencesAreNormalised() {
        val match = find("fun   greet( name : String ){")
        assertEquals(MatchKind.NORMALIZED, match.kind)
        assertEquals(2, match.line)
        assertEquals("fun greet(name: String) {", match.matched())
    }

    @Test
    fun whitespaceBetweenWordsIsSignificant() {
        assertNull(AnchorResolver.resolve("val ab = 1\n", "va lab", null))
    }

    @Test
    fun multiLineAnchorExact() {
        val match = find("fun farewell(name: String) {\n        println(")
        assertEquals(MatchKind.EXACT, match.kind)
        assertEquals(6, match.line)
    }

    @Test
    fun multiLineAnchorWithDifferentIndentation() {
        val match = find("fun farewell(name: String) {\nprintln(\"Bye, \$name\")\n}")
        assertEquals(MatchKind.NORMALIZED, match.kind)
        assertEquals(6, match.line)
        assertTrue(match.matched().endsWith("}"))
        assertEquals(3, match.matched().lines().size)
    }

    @Test
    fun fuzzyMatchOfSlightlyWrongSnippet() {
        val match = find("fun farewel(nme: String)")
        assertEquals(MatchKind.FUZZY, match.kind)
        assertEquals(6, match.line)
        assertEquals("fun farewell(name: String)", match.matched())
        assertFalse(match.ambiguous)
    }

    @Test
    fun fuzzyMultiLineAnchorStartsAtItsFirstLine() {
        val match = find("fun farewell(nam: String) {\n    println(\"By, \$name\")", 8)
        assertEquals(MatchKind.FUZZY, match.kind)
        assertEquals(6, match.line)
    }

    @Test
    fun fuzzyHintChoosesBetweenSimilarPlaces() {
        val text = "handleRequest(first)\nother()\nhandleRequest(firsd)\n"
        assertEquals(1, find("handleRequest(firsx)", 1, text).line)
        assertEquals(3, find("handleRequest(firsx)", 3, text).line)
    }

    @Test
    fun unrelatedAnchorIsNotFound() {
        assertNull(AnchorResolver.resolve(source, "return database.query(sql)", 3))
    }

    @Test
    fun shortAnchorIsNeverFuzzy() {
        assertNull(AnchorResolver.resolve(source, "gret(", 2))
    }

    @Test
    fun emptyAnchorAndEmptyTextAreNotFound() {
        assertNull(AnchorResolver.resolve(source, "  \n ", 1))
        assertNull(AnchorResolver.resolve("", "fun greet(name: String)", 1))
    }

    @Test
    fun crlfTextYieldsOffsetsInLfText() {
        val crlf = source.replace("\n", "\r\n")
        val match = find("fun farewell(name: String) {\r\n        println(", null, crlf)
        assertEquals(MatchKind.EXACT, match.kind)
        assertEquals(6, match.line)
        assertEquals(source.indexOf("fun farewell"), match.startOffset)
    }

    @Test
    fun wrongOrOutOfRangeHintStillResolves() {
        for (hint in listOf(-5, 0, 1, 9999, Int.MAX_VALUE, Int.MIN_VALUE)) {
            val match = find("fun farewell(name: String)", hint)
            assertEquals(6, match.line)
            assertFalse(match.ambiguous)
        }
    }

    @Test
    fun overlongAnchorIsTruncated() {
        val line = "a".repeat(AnchorResolver.MAX_ANCHOR_LENGTH)
        val match = find(line + "zzz", null, "first\n$line\n")
        assertEquals(2, match.line)
    }

    @Test
    fun anchorInsideALongerIdentifierLosesToAWholeOne() {
        val match = find("get()", 1, "widget()\n\n\n\nget()\n")
        assertEquals(MatchKind.EXACT, match.kind)
        assertEquals(5, match.line)
        assertEquals(1, match.candidates)
    }

    @Test
    fun wholeNormalisedMatchBeatsExactMatchInsideAnIdentifier() {
        val match = find("get( x )", 1, "widget( x )\nget(x)\n")
        assertEquals(MatchKind.NORMALIZED, match.kind)
        assertEquals(2, match.line)
    }

    @Test
    fun matchOnlyInsideALongerIdentifierIsNotReportedAsExact() {
        val match = find("get()", 1, "widget()\n")
        assertEquals(1, match.line)
        assertEquals(MatchKind.PARTIAL, match.kind)
    }

    @Test
    fun anchorCutByTheLengthLimitStaysExact() {
        val line = "a".repeat(AnchorResolver.MAX_ANCHOR_LENGTH + 10)
        assertEquals(MatchKind.EXACT, find(line, null, "first\n$line\n").kind)
    }

    @Test
    fun hintFarFromEveryRepeatIsAmbiguous() {
        val match = find("}", 9999, "}\nx\ny\n}\n")
        assertEquals(4, match.line)
        assertTrue(match.ambiguous)
        assertEquals(2, match.candidates)
    }

    @Test
    fun hintDecidesBetweenRepeatsOnlyWithinTheAllowedDrift() {
        val text = "go()\n" + "x\n".repeat(99) + "go()\n"
        assertFalse(find("go()", 121, text).ambiguous)
        assertTrue(find("go()", 122, text).ambiguous)
    }

    @Test
    fun fuzzyFindsAOneLineAnchorThatTheFileWraps() {
        val text = "fun total() {\n    val result = service.computeTotals(\n" +
            "        orders,\n        discounts,\n    )\n}\n"
        val match = find("val result = service.computeTotals(orders, discoutns)", 2, text)
        assertEquals(MatchKind.FUZZY, match.kind)
        assertEquals(2, match.line)
        assertFalse(match.ambiguous)
    }

    @Test
    fun fuzzySkipsAnExtraLineBetweenTheAnchorLines() {
        val text = "setup()\nconnection.open(hostName, portNumber)\n" +
            "// authenticate with the freshly issued token\nconnection.authenticate(userToken)\n"
        val match = find("connection.open(hostName, portNumber)\nconnection.authenticate(userToken)", 2, text)
        assertEquals(MatchKind.FUZZY, match.kind)
        assertEquals(2, match.line)
        assertTrue(match.matched(text).endsWith("(userToken)"))
    }

    @Test
    fun fuzzyDoesNotSkipLinesInsideAnAnchorLine() {
        val text = "connection.open(hostName,\n// something long and unrelated in here\nportNumber)\n"
        assertNull(AnchorResolver.resolve(text, "connection.open(hostName, portNumber)", 1))
    }

    @Test
    fun cancellationAbortsTheFuzzySearch() {
        val text = "connection.open(hostName, portNumber)\n".repeat(5_000)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            AnchorResolver.search(text, "connection.open(hostNme, portNumber)", null) {
                if (++checks > 100) throw CancellationException()
            }
        }
        assertEquals(101, checks)
    }

    @Test
    fun fuzzySearchReportsThatItGaveUp() {
        val text = "connection.open(hostName, portNumber)\n".repeat(100_000)
        val anchor = "connection.open(hostNme, portNumber) // " + "retry ".repeat(60)
        assertFalse(AnchorResolver.search(source, anchor).gaveUp)
        assertTrue(AnchorResolver.search(text, anchor.take(40)).gaveUp)
    }

    @Test
    fun fuzzySearchCoversTheLinesNearTheHintBeforeGivingUp() {
        val text = "connection.open(hostName, portNumber)\n".repeat(100_000)
        val search = AnchorResolver.search(text, "connection.open(hostNme, portNumber)", 90_000)
        assertTrue(search.gaveUp)
        assertEquals(90_000, search.match?.line)
    }

    @Test(timeout = 20_000)
    fun fuzzySearchOfALargeFileIsFast() {
        val target = (1..10).map { "    handler$it.process(request, response, context$it)" }
        // The same characters in another order: a character count cannot tell these lines from the target.
        val filler = buildString {
            var i = 0
            while (length < 1_500_000) append(target[i++ % target.size].reversed().trimEnd()).append('\n')
        }
        val text = filler + target.joinToString("\n") + "\n"
        val anchor = target.joinToString("\n").replace("process", "proces")
        val started = System.nanoTime()
        val match = find(anchor, null, text)
        val millis = (System.nanoTime() - started) / 1_000_000
        assertEquals(filler.count { it == '\n' } + 1, match.line)
        assertTrue("took $millis ms", millis < 1_500)
    }
}
