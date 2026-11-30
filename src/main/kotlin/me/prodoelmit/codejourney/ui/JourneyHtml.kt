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

    private val INLINE_LINK = Regex("""href="link:(\d+)"""")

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

    fun render(title: String, steps: List<StepView>): String = buildString {
        append("<html><body>")
        append("<h2>").append(escape(title)).append("</h2>")
        steps.forEachIndexed { stepIndex, step ->
            append("<h3>").append(stepIndex + 1).append('.')
            step.title?.takeIf { it.isNotBlank() }?.let { append(' ').append(escape(it)) }
            append("</h3>")
            append(markdown(step.text, stepIndex, step.links.size))
            if (step.links.isNotEmpty()) {
                append("<ul>")
                step.links.forEachIndexed { linkIndex, link -> appendLink(href(stepIndex, linkIndex), link) }
                append("</ul>")
            }
        }
        append("</body></html>")
    }

    private fun StringBuilder.appendLink(href: String, link: LinkView) {
        val location = link.file.substringAfterLast('/') + (link.line?.let { ":$it" } ?: "")
        val label = link.label?.takeIf { it.isNotBlank() }
        append("<li><a href=\"").append(href).append("\">").append(escape(label ?: location)).append("</a>")
        if (label != null) append(" <code>").append(escape(location)).append("</code>")
        if (link.status != LinkStatus.OK) {
            append(" <i>&#9888; ").append(link.status.wireName.replace('_', ' '))
            link.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(escape(it)) }
            append("</i>")
        }
        append("</li>")
    }

    private fun markdown(source: String, step: Int, linkCount: Int): String {
        val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(source)
        val html = HtmlGenerator(source, tree, flavour).generateHtml()
            .removePrefix("<body>")
            .removeSuffix("</body>")
        return sanitize(html).replace(INLINE_LINK) { match ->
            val number = match.groupValues[1].toIntOrNull()
            if (number != null && number in 1..linkCount) "href=\"${href(step, number - 1)}\"" else match.value
        }
    }

    private fun sanitize(html: String): String =
        html.replace(FORBIDDEN_TAG, "").replace(FORBIDDEN_OPENING, "&lt;")

    private fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
