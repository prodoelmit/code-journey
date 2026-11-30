package me.prodoelmit.codejourney.resolve

import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.JourneyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CodeRangeTest {
    private val text = (1..200).joinToString("") { "line number $it here\n" }

    private fun resolve(
        anchor: String,
        end: String? = null,
        before: Int? = null,
        after: Int? = null,
        line: Int? = null,
        source: String = text,
    ) = CodeRange.resolve(source, JourneyCode("f", anchor, line, end, before, after))

    private fun CodeRange.Result.range() = firstLine to lastLine

    private fun CodeRange.Result.statuses() = problems.map { it.status }

    @Test
    fun tenLinesFromTheAnchorByDefault() {
        val result = resolve("line number 20 here")
        assertEquals(20 to 29, result.range())
        assertEquals(emptyList<BlockStatus>(), result.statuses())
    }

    @Test
    fun endAnchorAndPadding() {
        assertEquals(20 to 25, resolve("line number 20 here", end = "number 25 here").range())
        assertEquals(18 to 28, resolve("line number 20 here", "number 25 here", before = 2, after = 3).range())
        assertEquals(1 to 3, resolve("line number 2 here", before = 50, after = 1).range())
        assertEquals(199 to 200, resolve("line number 199 here").range())
    }

    @Test
    fun endAnchorIsSearchedFromTheAnchorOn() {
        val source = "}\nstart()\n  body\n}\nmore\n}\n"
        assertEquals(2 to 4, resolve("start()", end = "}", source = source).range())
    }

    @Test
    fun missingEndAnchorFallsBackAndIsReported() {
        val result = resolve("line number 20 here", end = "nowhere to be found at all")
        assertEquals(20 to 29, result.range())
        assertEquals(listOf(BlockStatus.END_ANCHOR_NOT_FOUND), result.statuses())
    }

    @Test
    fun longExcerptsAndLinesAreTruncated() {
        val result = resolve("line number 10 here", end = "line number 150 here")
        assertEquals(10 to 69, result.range())
        assertEquals(listOf(BlockStatus.TRUNCATED), result.statuses())
        val wide = resolve("wide", source = "wide " + "x".repeat(400))
        assertEquals(1 to 1, wide.range())
        assertEquals(listOf(BlockStatus.TRUNCATED), wide.statuses())
    }

    @Test
    fun unresolvedAnchorShowsNothing() {
        val result = resolve("completely absent snippet")
        assertNull(result.firstLine)
        assertEquals(listOf(BlockStatus.UNRESOLVED), result.statuses())
    }

    @Test
    fun ambiguousAnchorIsShownAndReported() {
        val result = resolve("same", source = "same\nother\nsame\n")
        assertEquals(1 to 3, result.range())
        assertEquals(listOf(BlockStatus.AMBIGUOUS), result.statuses())
    }

    @Test
    fun hugePaddingDoesNotOverflow() {
        val result = resolve("line number 20 here", before = Int.MAX_VALUE, after = Int.MAX_VALUE)
        assertEquals(1 to 60, result.range())
    }
}
