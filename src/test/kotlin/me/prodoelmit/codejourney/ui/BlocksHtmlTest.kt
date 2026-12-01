package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rendering of code excerpts, diffs, images and fences. */
class BlocksHtmlTest {
    private fun render(step: StepView) = JourneyHtml.render("Title", listOf(step))

    private fun step(
        text: String = "",
        links: List<LinkView> = emptyList(),
        code: List<CodeView> = emptyList(),
        diffs: List<DiffView> = emptyList(),
        images: List<ImageView> = emptyList(),
        fences: List<List<StyledLine>> = emptyList(),
    ) = StepView(null, text, links, code, diffs, images, fences)

    @Test
    fun codeExcerptHasHeaderNumbersColoursAndEscaping() {
        val lines = listOf(
            StyledLine(listOf(StyledRun("if", "#cc7832", bold = true), StyledRun(" (a<b)"))),
            StyledLine(listOf(StyledRun("\treturn;"))),
        )
        val html = render(step(code = listOf(CodeView("src/a.cpp", "<Label>", 9, 10, lines, emptyList()))))
        assertTrue(html, "<a href=\"journey://code/0/0\">&lt;Label&gt;</a> <code>a.cpp:9-10</code></p>" in html)
        assertTrue(html, "<b><span style=\"color: #cc7832\">if</span></b> (a&lt;b)" in html)
        assertTrue(html, " 9  </span>" in html && "10  </span>    return;</pre>" in html)
    }

    @Test
    fun codeProblemsAreShownAndAMissingExcerptKeepsOnlyItsHeader() {
        val problem = Problem(BlockStatus.FILE_NOT_FOUND, "No <such> file")
        val views = step(code = listOf(CodeView("gone.cpp", null, null, null, emptyList(), listOf(problem))))
        val html = render(views)
        assertTrue(html, Regex("journey://code/0/0\"><span style=\"color: #\\w+\">&#10007; gone.cpp</span>") in html)
        assertTrue(html, "<i>File not found: No &lt;such&gt; file</i>" in html)
        assertFalse(html, "<pre>" in html)
        assertEquals("File not found: No <such> file", JourneyHtml.tooltip("journey://code/0/0", listOf(views)))
    }

    @Test
    fun diffsAreListedCitedAndShownInline() {
        val hunks = listOf(StyledLine(listOf(StyledRun("+new")), "#113311"))
        val diffs = listOf(
            DiffView("a.cpp", null, "HEAD → working tree", emptyList(), hunks),
            DiffView("b.cpp", "Other", "before → after", listOf(Problem(BlockStatus.UNKNOWN_REF, "No such revision"))),
        )
        val html = render(step("[one](diff:1) [two](diff:2) [three](diff:3)", diffs = diffs))
        assertTrue(html, "<a href=\"journey://diff/0/0\">one</a>" in html)
        assertTrue(html, Regex("journey://diff/0/1\"><span style=\"color: #\\w+\">&#10007; two</span>") in html)
        assertTrue(html, Regex("href=\"diff:3\"><span style=\"color: #\\w+\">&#10007; three</span>") in html)
        assertTrue(html, "Diff: a.cpp (HEAD → working tree)</a></p><pre id=\"cj-diff-0-0\">" in html)
        assertTrue(html, "<span style=\"background-color: #113311\">+new</span></pre>" in html)
        assertTrue(html, "<li><a href=\"journey://diff/0/1\">" in html && "Unknown ref: No such revision" in html)
        assertEquals(listOf("diff:3"), JourneyHtml.deadReferences("[one](diff:1) [three](diff:3)", 0, 2))
        assertTrue(JourneyHtml.isDeadReference("diff:3"))
    }

    @Test
    fun blocksFollowTheProseInOrder() {
        val view = step(
            "prose",
            links = listOf(LinkView("a.cpp", null, 1, LinkStatus.OK, null)),
            code = listOf(CodeView("a.cpp", null, 1, 1, StyledCode.plain("x"), emptyList())),
            diffs = listOf(DiffView("a.cpp", null, "r", emptyList(), emptyList())),
        )
        val kinds = JourneyHtml.blocks("T", listOf(view)).map { it.javaClass.simpleName }
        assertEquals(listOf("Heading", "Heading", "Prose", "Code", "DiffHunks", "LinkList"), kinds)
    }

    @Test
    fun fencesAreExtractedUnescapedAndReplacedByHighlightedLines() {
        val text = "```cpp\nif (a < b && c > \"d\") {}\n&amp;\n```\n\n```\nplain <x>\n```\n\n```diff\n+a\n```"
        assertEquals(
            listOf(Fence("cpp", "if (a < b && c > \"d\") {}\n&amp;"), Fence("diff", "+a")),
            JourneyHtml.fences(text),
        )
        val coloured = listOf(StyledLine(listOf(StyledRun("COLOURED", "#123456"))))
        val html = render(step(text, fences = listOf(coloured)))
        assertTrue(html, "<pre><span style=\"color: #123456\">COLOURED</span></pre>" in html)
        // A fence without highlighted lines is shown plain, one without a language stays as markdown made it.
        assertTrue(html, "<pre>+a</pre>" in html)
        assertTrue(html, "plain &lt;x&gt;" in html)
        assertFalse(html, "<x>" in html)
    }

    @Test
    fun loadedImagesAreEmittedByUsAndLinkToTheFile() {
        val text = "![A shot](pics/a.png) and <img src='b.png' onerror=\"x\" alt='B &quot;2&quot;'>"
        assertEquals(
            listOf(ImageRef("pics/a.png", "A shot"), ImageRef("b.png", "B \"2\"")),
            JourneyHtml.images(text),
        )
        val views = listOf(
            ImageView("http://code-journey.invalid/1/0/0.png", true, null),
            ImageView("http://code-journey.invalid/1/0/1.png", true, null),
        )
        val html = render(step(text, images = views))
        assertTrue(
            html,
            "<a href=\"journey://image/0/0\"><img src=\"http://code-journey.invalid/1/0/0.png\" " +
                "alt=\"A shot\"></a>" in html,
        )
        assertEquals(html, 2, Regex("<img").findAll(html).count())
        assertTrue(html, "alt=\"B &quot;2&quot;\">" in html)
        assertFalse(html, "onerror" in html)
        assertFalse(html, "pics/a.png" in html)
    }

    @Test
    fun imageInsideALinkIsNotWrappedAgain() {
        val view = ImageView("http://code-journey.invalid/1/0/0.png", true, null)
        val html = render(step("[![a](a.png)](https://example.com)", images = listOf(view)))
        assertFalse(html, "journey://image" in html)
    }

    @Test
    fun imagesThatAreNotShownNeverBecomeImageTags() {
        val text = "![remote](https://example.com/a.png) ![inline](data:image/png;base64,AAAA) ![bad](bad.webp)"
        val views = listOf(
            ImageView(null, false, Problem(BlockStatus.REMOTE, "remote")),
            ImageView(null, false, Problem(BlockStatus.FORBIDDEN_SCHEME, "scheme")),
            ImageView(null, true, Problem(BlockStatus.UNSUPPORTED, "format")),
        )
        val html = render(step(text, images = views))
        assertFalse(html, "<img" in html)
        assertTrue(html, "<a href=\"https://example.com/a.png\">" in html)
        assertFalse(html, "data:" in html)
        assertTrue(html, "<a href=\"journey://image/0/2\">" in html)
    }

    @Test
    fun placeholdersCannotBeForged() {
        val html = render(step("\u0001image:0\u0001 &#1;fence:3&#1;"))
        assertFalse(html, '\u0001' in html)
    }

    @Test
    fun diffTextColoursChangedLinesOnly() {
        val lines = StyledCode.diff("--- a\n+++ b\n same\n-old\n+new", DiffPalette("#00ff00", "#ff0000"))
        assertEquals(listOf(null, null, null, "#ff0000", "#00ff00"), lines.map { it.background })
    }

    @Test
    fun longLinesAreCut() {
        val line = StyledLine(listOf(StyledRun("abc"), StyledRun("defg")))
        assertEquals("abcd…", StyledCode.cut(line, 4).runs.joinToString("") { it.text })
        assertEquals(line, StyledCode.cut(line, 7))
    }
}
