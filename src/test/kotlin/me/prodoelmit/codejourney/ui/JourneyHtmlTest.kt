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
    fun deadCitationsAreReportedAndMarked() {
        val text = "[zero](link:0) [one](link:1) [two](link:two) [again](link:0) `[code](link:9)`"
        assertEquals(listOf("link:0", "link:two"), JourneyHtml.deadReferences(text, 1))
        val html = render(text, listOf(link()))
        assertTrue(html, Regex("<a href=\"link:0\"><span style=\"color: #\\w+\">&#10007; zero</span></a>") in html)
        assertEquals("Dead link: this step has no link:0", JourneyHtml.tooltip("link:0", emptyList()))
    }

    @Test
    fun doubtfulLinksAreMarkedInProseAndListAndExplainedOnHover() {
        val links = listOf(
            LinkView("src/Foo.kt", null, 12, LinkStatus.UNRESOLVED, "Anchor not found in the file"),
            LinkView("src/Bar.kt", null, 3, LinkStatus.AMBIGUOUS, "Two lines"),
        )
        val html = render("[a](link:1) [b](link:2)", links)
        assertTrue(html, Regex("link/0/0\"><span style=\"color: #\\w+\">&#10007; a</span>") in html)
        assertTrue(html, Regex("link/0/1\"><span style=\"color: #\\w+\">&#9888; b</span>") in html)
        assertTrue(html, html.contains("&#10007; Foo.kt</span></a>"))
        assertTrue(html, html.contains("&#9888; Bar.kt:3</span></a>"))
        val steps = listOf(StepView(null, "", links + link()))
        assertEquals("Unresolved: Anchor not found in the file", JourneyHtml.tooltip(JourneyHtml.href(0, 0), steps))
        assertNull(JourneyHtml.tooltip(JourneyHtml.href(0, 2), steps))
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
    fun stepNumberIsNotAddedToATitleThatHasOne() {
        fun heading(title: String?) = JourneyHtml.blocks("T", listOf(StepView(title, "x", emptyList())))
            .filterIsInstance<Block.Heading>().last().text

        for (numbered in listOf("0. The symptom", "2) Cause", "3: Fix", "4 - Check", "1.2 Detail", "1.2. Detail")) {
            assertEquals(numbered, heading(numbered))
        }
        for (plain in listOf("The symptom", "2 callers disagree", "3D view", "64-bit offsets", "2.5x slower")) {
            assertEquals("1. $plain", heading(plain))
        }
        assertEquals("1.", heading(null))
    }

    @Test
    fun hrefRoundTrip() {
        assertEquals(Target(TargetKind.LINK, 3, 4),JourneyHtml.parseHref(JourneyHtml.href(3, 4)))
        assertNull(JourneyHtml.parseHref("https://example.com"))
        assertNull(JourneyHtml.parseHref("journey://link/1"))
    }

    private fun asked(text: String, answer: String? = null, re: String? = null, request: Boolean = false) = QuestionView(
        question = text,
        selected = "sel",
        answered = answer != null,
        answer = answer?.let { StepView(null, it, emptyList()) },
        re = re,
        request = request,
    )

    @Test
    fun theJourneyPageHasALinePerThreadAndNoMessages() {
        val markers = listOf(ThreadMarker("a <quoted> " + "x".repeat(60), true, 1), ThreadMarker("", false, 3))
        val html = JourneyHtml.render("T", listOf(StepView("S", "prose", emptyList())), mapOf(0 to markers))

        assertTrue(html, "<div id=\"cj-threads-0\">" in html)
        assertTrue(html, "journey://thread/0/0" in html && "journey://thread/0/1" in html)
        assertTrue(html, "&laquo;a &lt;quoted&gt; " in html && "&hellip;&raquo; &middot; waiting &middot; 1" in html)
        assertTrue(html, "&#128172; answered &middot; 3" in html)
        assertFalse(html, "cj-question-" in html)
    }

    @Test
    fun aThreadIsFlatWithAReplyLinkAfterIt() {
        val first = ThreadModel(
            listOf(asked("first?", "ANSWER-ONE"), asked("mark a TODO", "DONE-TODO", request = true), asked("which file?", re = "first?")),
            ThreadHeading("Sample, step 1", openable = true, journey = true, waiting = true),
        )
        val second = ThreadModel(listOf(asked("other?").copy(selected = "")))

        val html = JourneyHtml.renderThreads(listOf(first, second))

        val order = listOf("Sample, step 1", "first?", "ANSWER-ONE", "mark a TODO", "DONE-TODO", "which file?", "other?")
            .map { html.indexOf(it) }
        assertTrue(order.toString(), order.all { it >= 0 } && order == order.sorted())
        assertEquals(4, Regex("""<div id="cj-question-\d">""").findAll(html).count())
        // Only the quotes are block quotes: nothing is nested.
        assertEquals(3, Regex("<blockquote>").findAll(html).count())
        assertTrue(html, "re: <i>first?</i>" in html && "<b>Request</b>" in html)
        // The reply link of a thread counts to its last message.
        assertTrue(html, "journey://respond/0/2" in html && "journey://respond/0/3" in html)
        assertTrue(html, "journey://journey/0/0" in html)
    }
}
