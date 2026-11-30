package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.model.LinkStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JourneyHtmlTest {
    private fun link(status: LinkStatus = LinkStatus.OK, label: String? = null) =
        LinkView("src/Foo.kt", label, 12, status, null)

    private fun render(text: String, links: List<LinkView> = emptyList()) =
        JourneyHtml.render("Title", listOf(StepView(null, text, links)))

    @Test
    fun inlineLinkReferencesBecomeJourneyHrefs() {
        val html = render("see [here](link:1) and [nowhere](link:7)", listOf(link()))
        assertTrue(html, html.contains("<a href=\"journey://link/0/0\">here</a>"))
        assertTrue(html, html.contains("href=\"link:7\""))
        assertTrue(html, html.contains(">Foo.kt:12</a>"))
    }

    @Test
    fun markdownIsRendered() {
        val html = render("**bold** and `code`")
        assertTrue(html, html.contains("<strong>bold</strong>"))
        assertTrue(html, html.contains("<code>code</code>"))
    }

    @Test
    fun resourceLoadingTagsAreRemoved() {
        val html = render("![x](http://example.com/a.png)\n\n<object classid=\"javax.swing.JButton\"></object> <IFRAME src=x>\n\n<<img>img src=y")
        assertFalse(html, Regex("<\\s*/?\\s*(img|object|iframe)", RegexOption.IGNORE_CASE).containsMatchIn(html))
    }

    @Test
    fun titlesAndLabelsAreEscapedAndProblemsMarked() {
        val html = JourneyHtml.render(
            "<b>t</b>",
            listOf(StepView("a<b", "x", listOf(link(LinkStatus.FILE_NOT_FOUND, "<img>")))),
        )
        assertTrue(html, html.contains("&lt;b&gt;t&lt;/b&gt;"))
        assertTrue(html, html.contains("a&lt;b"))
        assertTrue(html, html.contains("&lt;img&gt;"))
        assertTrue(html, html.contains("file not found"))
    }

    @Test
    fun hrefRoundTrip() {
        assertEquals(3 to 4, JourneyHtml.parseHref(JourneyHtml.href(3, 4)))
        assertNull(JourneyHtml.parseHref("https://example.com"))
        assertNull(JourneyHtml.parseHref("journey://link/1"))
    }
}
