package me.prodoelmit.codejourney.resolve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
