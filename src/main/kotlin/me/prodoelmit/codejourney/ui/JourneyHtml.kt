package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.model.LinkStatus
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.MarkdownParser

data class LinkView(
    val file: String,
    val label: String?,
    val line: Int?,
    val status: LinkStatus,
    val message: String?,
)

data class StepView(val title: String?, val text: String, val links: List<LinkView>)

/** Pure rendering of a journey to the HTML shown in the tool window. */
object JourneyHtml {
    private const val HREF_PREFIX = "journey://link/"
    private const val CITATION_PREFIX = "link:"

    /** A rendered inline citation: the tag up to the href, the cited number, the rest of the tag, the text. */
    private val CITATION = Regex(
        """(<a\s[^>]*?href=")$CITATION_PREFIX([^"]*)("[^>]*>)(.*?)</a>""",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** Readable on both light and dark backgrounds. */
    private const val BROKEN_COLOR = "#DB5C5C"
    private const val DOUBTFUL_COLOR = "#C4841D"

    /** Tags that make a Swing HTML view load resources or instantiate components. */
    private const val FORBIDDEN = "img|image|iframe|object|frameset|frame|embed|applet|link|meta|base"
    private val FORBIDDEN_TAG = Regex("""<\s*/?\s*(?:$FORBIDDEN)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val FORBIDDEN_OPENING = Regex("""<(?=\s*/?\s*(?:$FORBIDDEN)\b)""", RegexOption.IGNORE_CASE)

    private val flavour = GFMFlavourDescriptor()

    /** @param step 0-based, @param link 0-based */
    fun href(step: Int, link: Int): String = "$HREF_PREFIX$step/$link"

    /** Inverse of [href]; null for anything else. */
    fun parseHref(href: String): Pair<Int, Int>? {
        if (!href.startsWith(HREF_PREFIX)) return null
        val parts = href.removePrefix(HREF_PREFIX).split('/')
        if (parts.size != 2) return null
        val step = parts[0].toIntOrNull() ?: return null
        val link = parts[1].toIntOrNull() ?: return null
        return step to link
    }

    /** Inline citations in a step's prose that point at none of its [linkCount] links. */
    fun deadReferences(text: String, linkCount: Int): List<String> = CITATION.findAll(toHtml(text))
        .map { it.groupValues[2] }
        .filter { cited(it, linkCount) == null }
        .map { CITATION_PREFIX + it }
        .distinct()
        .toList()

    /** Whether [href] is a citation that [render] could not turn into a link. */
    fun isDeadReference(href: String): Boolean = href.startsWith(CITATION_PREFIX)

    /** What hovering over [href] should say; null where there is nothing to warn about. */
    fun tooltip(href: String, steps: List<StepView>): String? {
        if (isDeadReference(href)) return "Dead link: this step has no $href"
        val (step, index) = parseHref(href) ?: return null
        val link = steps.getOrNull(step)?.links?.getOrNull(index) ?: return null
        if (link.status == LinkStatus.OK) return null
        val status = link.status.wireName.replace('_', ' ').replaceFirstChar { it.uppercase() }
        return status + link.message?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
    }

    fun render(title: String, steps: List<StepView>): String = buildString {
        append("<html><body>")
        append("<h2>").append(escape(title)).append("</h2>")
        steps.forEachIndexed { stepIndex, step ->
            append("<h3>").append(stepIndex + 1).append('.')
            step.title?.takeIf { it.isNotBlank() }?.let { append(' ').append(escape(it)) }
            append("</h3>")
            append(markdown(step.text, stepIndex, step.links))
            if (step.links.isNotEmpty()) {
                append("<ul>")
                step.links.forEachIndexed { linkIndex, link -> appendLink(href(stepIndex, linkIndex), link) }
                append("</ul>")
            }
        }
        append("</body></html>")
    }

    private fun StringBuilder.appendLink(href: String, link: LinkView) {
        // The line of an unresolved link is only the hint: showing it would read as the place of a match.
        val line = link.line?.takeIf { link.status != LinkStatus.UNRESOLVED }
        val location = link.file.substringAfterLast('/') + (line?.let { ":$it" } ?: "")
        val label = link.label?.takeIf { it.isNotBlank() }
        append("<li><a href=\"").append(href).append("\">")
        append(mark(escape(label ?: location), link.status)).append("</a>")
        if (label != null) append(" <code>").append(escape(location)).append("</code>")
        if (link.status != LinkStatus.OK) {
            append(" <i>").append(link.status.wireName.replace('_', ' '))
            link.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(escape(it)) }
            append("</i>")
        }
        append("</li>")
    }

    private fun markdown(source: String, step: Int, links: List<LinkView>): String =
        CITATION.replace(toHtml(source)) { match ->
            val (opening, number, rest, text) = match.destructured
            val index = cited(number, links.size)
            val target = if (index == null) CITATION_PREFIX + number else href(step, index)
            val status = if (index == null) null else links[index].status
            "$opening$target$rest${mark(text, status)}</a>"
        }

    private fun toHtml(source: String): String {
        val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(source)
        val html = HtmlGenerator(source, tree, flavour).generateHtml()
            .removePrefix("<body>")
            .removeSuffix("</body>")
        return sanitize(html)
    }

    /** 0-based index of the link cited as `link:number`. */
    private fun cited(number: String, linkCount: Int): Int? =
        number.toIntOrNull()?.takeIf { it in 1..linkCount }?.minus(1)

    /** Sets apart the text of a link that cannot be trusted; a null [status] is a dead citation. */
    private fun mark(html: String, status: LinkStatus?): String {
        val (color, sign) = when (status) {
            LinkStatus.OK -> return html
            LinkStatus.AMBIGUOUS, LinkStatus.FUZZY -> DOUBTFUL_COLOR to "&#9888;"
            LinkStatus.UNRESOLVED, LinkStatus.FILE_NOT_FOUND, null -> BROKEN_COLOR to "&#10007;"
        }
        return "<span style=\"color: $color\">$sign $html</span>"
    }

    private fun sanitize(html: String): String =
        html.replace(FORBIDDEN_TAG, "").replace(FORBIDDEN_OPENING, "&lt;")

    private fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
