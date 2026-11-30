package me.prodoelmit.codejourney.diff

import me.prodoelmit.codejourney.ui.DiffPalette
import me.prodoelmit.codejourney.ui.StyledCode
import me.prodoelmit.codejourney.ui.StyledLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffHunksTest {
    private val palette = DiffPalette("#00ff00", "#ff0000")

    private fun build(before: String, after: String, vararg changes: LineChange) =
        DiffHunks.build(StyledCode.plain(before), StyledCode.plain(after), changes.toList(), palette)

    private fun List<StyledLine>.text() = map { line -> line.runs.joinToString("") { it.text } }

    private fun numbered(count: Int) = (1..count).joinToString("") { "$it\n" }

    @Test
    fun oneChangeWithContext() {
        val before = numbered(10)
        val after = before.replace("\n5\n", "\nfive\n")
        val result = build(before, after, LineChange(4, 5, 4, 5))
        assertEquals(
            listOf("@@ -2,7 +2,7 @@", " 2", " 3", " 4", "-5", "+five", " 6", " 7", " 8"),
            result.lines.text(),
        )
        assertEquals("#ff0000", result.lines[4].background)
        assertEquals("#00ff00", result.lines[5].background)
        assertFalse(result.truncated)
    }

    @Test
    fun nearbyChangesShareAHunkAndDistantOnesDoNot() {
        val text = numbered(40)
        val near = build(text, text, LineChange(1, 2, 1, 2), LineChange(7, 8, 7, 8))
        assertEquals(1, near.lines.text().count { it.startsWith("@@") })
        val far = build(text, text, LineChange(1, 2, 1, 2), LineChange(20, 21, 20, 21))
        assertEquals(2, far.lines.text().count { it.startsWith("@@") })
    }

    @Test
    fun additionToAnEmptyText() {
        val result = build("", "a\nb\n", LineChange(0, 1, 0, 3))
        assertTrue(result.lines.text().toString(), result.lines.text().containsAll(listOf("+a", "+b")))
    }

    @Test
    fun longDiffsAreCut() {
        val text = numbered(200)
        val result = build(text, text, LineChange(0, 150, 0, 150))
        assertEquals(DiffHunks.MAX_LINES, result.lines.size)
        assertTrue(result.truncated)
    }
}
