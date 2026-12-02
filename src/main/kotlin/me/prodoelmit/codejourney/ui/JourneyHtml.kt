package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.Problem
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.MarkdownParser

/** What a `journey://` href points at. */
enum class TargetKind(val segment: String) {
    LINK("link"),
    CODE("code"),
    DIFF("diff"),
    IMAGE("image"),

    /** The code a question was asked about; for this and the next two the index counts questions. */
    QUESTION("question"),

    /** Copies a question as a prompt. */
    PROMPT("prompt"),

    /** The journey answering a question. */
    REPLY("reply"),

    /** The journey whose question the shown one answers. */
    PARENT("parent"),

    /** The journey an editor question touches; the index counts questions. */
    TOUCHED("touched"),
}

/**
 * @param step 0-based unit: a step, or after the steps the answer to a question; 0 for question targets
 * @param index 0-based among the step's targets of this [kind]
 */
data class Target(val kind: TargetKind, val step: Int, val index: Int)

/** A fenced block of the prose that names a language. */
data class Fence(val language: String, val code: String)

/** An image shown by the prose; [source] is as written, with HTML escapes removed. */
data class ImageRef(val source: String, val alt: String)

/** Pure rendering of a journey to the HTML shown in the tool window. */
object JourneyHtml {
    private const val SCHEME = "journey://"
    private const val LINK_CITATION = "link:"
    private const val DIFF_CITATION = "diff:"

    /** A rendered inline citation: the tag up to the href, kind, cited number, the rest of the tag, the text. */
    private val CITATION = Regex(
        """(<a\s[^>]*?href=")($LINK_CITATION|$DIFF_CITATION)([^"]*)("[^>]*>)(.*?)</a>""",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** The generator escapes the content of a fence, so it holds no tags. */
    private val FENCE = Regex("""<pre><code class="language-([^"]*)">([^<]*)</code></pre>""")
    private val IMAGE = Regex("""<\s*img\b((?:[^>"']|"[^"]*"|'[^']*')*)>""", RegexOption.IGNORE_CASE)
    private val ATTRIBUTE = Regex("""([^\s=/"'<>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?""")
    private val ENTITY = Regex("""&(amp|lt|gt|quot|apos|#\d{1,7}|#[xX][0-9a-fA-F]{1,6});""")

    /** Stands for an extracted block until the page is assembled; removed from the input beforehand. */
    private const val MARK = '\u0001'
    private val PLACEHOLDER = Regex("$MARK(fence|image):(\\d+)$MARK")

    /** "0. Title", "2) Title", "3 - Title", "1.2 Title"; not a title that merely counts, as "2 callers". */
    private val OWN_NUMBER = Regex("""^(?:\d+(?:\.\d+)*(?:[.):]|\s*[-–—])|\d+(?:\.\d+)+)(?:\s|$)""")

    /** Readable on both light and dark backgrounds. */
    private const val BROKEN_COLOR = "#DB5C5C"
    private const val DOUBTFUL_COLOR = "#C4841D"

    /** How much of the selected text a question repeats. */
    private const val QUOTE_LINES = 6
    private const val QUOTE_WIDTH = 120

    /** Tags that make a Swing HTML view load resources or instantiate components. */
    private const val FORBIDDEN = "img|image|iframe|object|frameset|frame|embed|applet|link|meta|base"
    private val FORBIDDEN_TAG = Regex("""<\s*/?\s*(?:$FORBIDDEN)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val FORBIDDEN_OPENING = Regex("""<(?=\s*/?\s*(?:$FORBIDDEN)\b)""", RegexOption.IGNORE_CASE)

    private val flavour = GFMFlavourDescriptor()

    /** Sanitized HTML with placeholders where [fences] and [images] belong. */
    private class Parsed(val html: String, val fences: List<Fence>, val images: List<ImageRef>)

    /** @param step 0-based, @param link 0-based */
    fun href(step: Int, link: Int): String = href(Target(TargetKind.LINK, step, link))

    fun href(target: Target): String = "$SCHEME${target.kind.segment}/${target.step}/${target.index}"

    /** Inverse of [href]; null for anything else. */
    fun parseHref(href: String): Target? {
        if (!href.startsWith(SCHEME)) return null
        val parts = href.removePrefix(SCHEME).split('/')
        if (parts.size != 3) return null
        val kind = TargetKind.entries.firstOrNull { it.segment == parts[0] } ?: return null
        val step = parts[1].toIntOrNull() ?: return null
        val index = parts[2].toIntOrNull() ?: return null
        return Target(kind, step, index)
    }

    /** Inline citations in a step's prose that point at none of its links or diffs. */
    fun deadReferences(text: String, linkCount: Int, diffCount: Int = 0): List<String> =
        CITATION.findAll(parse(text).html)
            .filter { cited(it.groupValues[3], count(it.groupValues[2], linkCount, diffCount)) == null }
            .map { it.groupValues[2] + it.groupValues[3] }
            .distinct()
            .toList()

    /** The language fences of a step's prose, in order. */
    fun fences(text: String): List<Fence> = parse(text).fences

    /** The images of a step's prose, in order. */
    fun images(text: String): List<ImageRef> = parse(text).images

    /** Whether [href] is a citation that [render] could not turn into a link. */
    fun isDeadReference(href: String): Boolean = href.startsWith(LINK_CITATION) || href.startsWith(DIFF_CITATION)

    /** What hovering over [href] should say; null where there is nothing to warn about. */
    fun tooltip(href: String, steps: List<StepView>, questions: List<QuestionView> = emptyList()): String? {
        if (isDeadReference(href)) return "Dead link: this step has no $href"
        val target = parseHref(href) ?: return null
        // The answers are units that follow the steps.
        val step = steps.getOrNull(target.step)
            ?: questions.getOrNull(target.step - steps.size)?.answer
            ?: return null
        return when (target.kind) {
            TargetKind.LINK -> {
                val link = step.links.getOrNull(target.index) ?: return null
                if (link.status == LinkStatus.OK) null
                else describe(link.status.wireName, link.message.orEmpty())
            }

            TargetKind.CODE -> step.code.getOrNull(target.index)?.problems?.let(::describe)
            TargetKind.DIFF -> step.diffs.getOrNull(target.index)?.problems?.let(::describe)
            TargetKind.IMAGE -> step.images.getOrNull(target.index)?.problem?.let { describe(listOf(it)) }
            TargetKind.QUESTION, TargetKind.PROMPT, TargetKind.REPLY, TargetKind.PARENT, TargetKind.TOUCHED -> null
        }
    }

    /** The page of the Questions tab: the questions asked in the editor with their answers; the answers are units 0.. */
    fun renderQuestions(questions: List<QuestionView>): String = html(
        buildList {
            add(Block.Heading(2, "Questions"))
            questions.forEachIndexed { index, question ->
                if (question.parent !in questions.indices) add(thread(index, questions, 0))
            }
        },
    )

    /**
     * The question [index] with its follow-ups, nested. The answers are units numbered from [first]:
     * the answer of question n is unit `first + n`.
     */
    private fun thread(index: Int, questions: List<QuestionView>, first: Int): Block.Question {
        val question = questions[index]
        return Block.Question(
            index,
            question,
            question.answer?.let { content(it, first + index) }.orEmpty(),
            questions.indices.filter { questions[it].parent == index && it != index }.map { thread(it, questions, first) },
        )
    }

    private fun describe(problems: List<Problem>): String? =
        problems.takeIf { it.isNotEmpty() }?.joinToString("; ") { describe(it.status.wireName, it.message) }

    private fun describe(status: String, message: String): String =
        status.replace('_', ' ').replaceFirstChar { it.uppercase() } +
            message.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()

    /** @param parent title of the journey whose question this one answers */
    fun render(
        title: String,
        steps: List<StepView>,
        questions: List<QuestionView> = emptyList(),
        parent: String? = null,
    ): String = html(blocks(title, steps, questions, parent))

    /** Per step: heading, prose, code excerpts, inline diffs, links and the list of diffs, questions. */
    fun blocks(
        title: String,
        steps: List<StepView>,
        questions: List<QuestionView> = emptyList(),
        parent: String? = null,
    ): List<Block> = buildList {
        add(Block.Heading(2, title))
        if (parent != null) add(Block.Parent(href(Target(TargetKind.PARENT, 0, 0)), parent))
        steps.forEachIndexed { stepIndex, step ->
            add(Block.Heading(3, stepHeading(stepIndex + 1, step.title), stepIndex))
            addAll(content(step, stepIndex))
            questions.forEachIndexed { index, question ->
                // A follow-up is shown nested under the question it follows, which is under the same step.
                if (question.step != stepIndex || question.parent in questions.indices) return@forEachIndexed
                add(thread(index, questions, steps.size))
            }
        }
    }

    /** What a step, or an answer, shows under its heading. */
    private fun content(step: StepView, unit: Int): List<Block> = buildList {
        add(Block.Prose(prose(step, unit)))
        step.code.forEachIndexed { index, code ->
            add(codeBlock(href(Target(TargetKind.CODE, unit, index)), code))
        }
        step.diffs.forEachIndexed { index, diff ->
            val hunks = diff.hunks ?: return@forEachIndexed
            val href = href(Target(TargetKind.DIFF, unit, index))
            add(Block.DiffHunks(href, diffLabel(diff), hunks, diff.problems))
        }
        if (step.links.isNotEmpty() || step.diffs.isNotEmpty()) {
            add(
                Block.LinkList(
                    step.links.mapIndexed { index, link -> Block.LinkList.Item(href(unit, index), link) },
                    step.diffs.mapIndexed { index, diff ->
                        val href = href(Target(TargetKind.DIFF, unit, index))
                        Block.LinkList.DiffItem(href, diffLabel(diff), diff.problems)
                    },
                ),
            )
        }
    }

    /** The [number] is left out where the [title] brings its own. */
    private fun stepHeading(number: Int, title: String?): String {
        val text = title?.trim().orEmpty()
        return when {
            text.isEmpty() -> "$number."
            OWN_NUMBER.containsMatchIn(text) -> text
            else -> "$number. $text"
        }
    }

    fun html(blocks: List<Block>): String = buildString {
        append("<html><body>")
        var inStep = false
        for (block in blocks) {
            if (block is Block.Heading && block.step != null) {
                if (inStep) append("</div>")
                inStep = true
                append("<div id=\"").append(PageSelection.stepId(block.step)).append("\">")
            }
            appendBlock(block)
        }
        if (inStep) append("</div>")
        append("</body></html>")
    }

    private fun StringBuilder.appendBlock(block: Block) {
        when (block) {
            is Block.Heading -> append("<h${block.level}>").append(escape(block.text)).append("</h${block.level}>")
            is Block.Prose -> append(block.html)
            is Block.Code -> {
                appendHeader(block.href, block.label, block.location, block.problems)
                if (block.lines.isNotEmpty()) {
                    append(StyledCode.html(block.lines, block.firstLine, elementId(block.href)))
                }
            }

            is Block.DiffHunks -> {
                appendHeader(block.href, "Diff: ${block.label}", null, block.problems)
                if (block.lines.isNotEmpty()) append(StyledCode.html(block.lines, id = elementId(block.href)))
            }

            is Block.LinkList -> {
                append("<ul>")
                block.links.forEach { appendLink(it.href, it.link) }
                block.diffs.forEach {
                    append("<li><a href=\"").append(it.href).append("\">")
                    append(mark(escape("Diff: ${it.label}"), it.problems)).append("</a>")
                    appendProblems(it.problems)
                    append("</li>")
                }
                append("</ul>")
            }

            is Block.Parent -> {
                append("<p>Answers a question about <a href=\"").append(block.href).append("\">")
                append(escape(block.title)).append("</a></p>")
            }

            is Block.Question -> appendQuestion(block)
        }
    }

    private fun elementId(href: String): String? = parseHref(href)?.let(PageSelection::blockId)

    private fun StringBuilder.appendQuestion(block: Block.Question) {
        val view = block.view
        fun href(kind: TargetKind) = href(Target(kind, 0, block.index))
        fun lines(text: String) = escape(text).replace("\n", "<br>")
        append("<div id=\"").append(PageSelection.questionId(block.index)).append("\">")
        val label = when {
            view.request -> "Request"
            view.parent != null -> "Follow-up"
            else -> "Question"
        }
        append("<p><b>").append(label).append("</b> &middot; <i>").append(if (view.answered) "answered" else "pending").append("</i>")
        if (view.location != null) {
            append(" &middot; ")
            val status = view.locationStatus
            if (status == null) {
                append("<code>").append(escape(view.location)).append("</code>")
            } else {
                append("<a href=\"").append(href(TargetKind.QUESTION)).append("\">")
                append(mark(escape(view.location), status)).append("</a>")
            }
        }
        if (view.touches != null) {
            append(" &middot; <a href=\"").append(href(TargetKind.TOUCHED)).append("\">")
            append(escape(view.touches)).append("</a>")
        }
        append(" &middot; <a href=\"").append(href(TargetKind.PROMPT)).append("\">Copy as prompt</a></p>")
        val quoted = view.selected.split('\n')
        val quote = quoted.take(QUOTE_LINES).joinToString("\n") { it.take(QUOTE_WIDTH) }
        append("<blockquote><i>").append(lines(quote))
        if (quote != view.selected) append("&hellip;")
        append("</i></blockquote>")
        append("<p><b>").append(lines(view.question)).append("</b></p>")
        when {
            !view.answered -> append(
                "<p><i>Waiting for the agent. If it does not react, tell it &quot;check questions&quot;.</i></p>",
            )

            view.answer != null -> block.answer.forEach { appendBlock(it) }
            view.replyTitle != null -> {
                append("<p>Answered by the journey <a href=\"").append(href(TargetKind.REPLY)).append("\">")
                append(escape(view.replyTitle)).append("</a></p>")
            }

            else -> append("<p><i>Answered by a journey that is not in the history any more.</i></p>")
        }
        append("</div>")
        // Outside the question's own element, so that a selection in a reply is about the reply, not its parent.
        if (block.replies.isNotEmpty()) {
            append("<blockquote>")
            block.replies.forEach { appendQuestion(it) }
            append("</blockquote>")
        }
    }

    fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun codeBlock(href: String, code: CodeView): Block.Code {
        val first = code.firstLine
        val range = when {
            first == null -> ""
            code.lastLine == null || code.lastLine == first -> ":$first"
            else -> ":$first-${code.lastLine}"
        }
        val location = code.file.substringAfterLast('/') + range
        val label = code.label?.takeIf { it.isNotBlank() }
        return Block.Code(href, label ?: location, location.takeIf { label != null }, first, code.lines, code.problems)
    }

    private fun diffLabel(diff: DiffView): String =
        diff.label?.takeIf { it.isNotBlank() } ?: "${diff.file.substringAfterLast('/')} (${diff.revisions})"

    private fun StringBuilder.appendHeader(href: String, label: String, location: String?, problems: List<Problem>) {
        append("<p><a href=\"").append(href).append("\">").append(mark(escape(label), problems)).append("</a>")
        if (location != null) append(" <code>").append(escape(location)).append("</code>")
        appendProblems(problems)
        append("</p>")
    }

    private fun StringBuilder.appendProblems(problems: List<Problem>) {
        val text = describe(problems) ?: return
        append(" <i>").append(escape(text)).append("</i>")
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

    private fun prose(step: StepView, stepIndex: Int): String {
        val parsed = parse(step.text)
        val cited = CITATION.replace(parsed.html) { match ->
            val (opening, kind, number, rest, text) = match.destructured
            val index = cited(number, count(kind, step.links.size, step.diffs.size))
            val marked = when {
                index == null -> mark(text, null)
                kind == LINK_CITATION -> mark(text, step.links[index].status)
                else -> mark(text, step.diffs[index].problems)
            }
            val target = when {
                index == null -> kind + number
                kind == LINK_CITATION -> href(stepIndex, index)
                else -> href(Target(TargetKind.DIFF, stepIndex, index))
            }
            "$opening$target$rest$marked</a>"
        }
        return PLACEHOLDER.replace(cited) { match ->
            val index = match.groupValues[2].toInt()
            if (match.groupValues[1] == "fence") {
                val fence = parsed.fences[index]
                StyledCode.html(step.fences.getOrNull(index) ?: StyledCode.plain(fence.code))
            } else {
                val inLink = insideLink(cited, match.range.first)
                val href = href(Target(TargetKind.IMAGE, stepIndex, index))
                image(href, parsed.images[index], step.images.getOrNull(index), inLink)
            }
        }
    }

    private fun insideLink(html: String, at: Int): Boolean {
        val before = html.substring(0, at)
        return maxOf(before.lastIndexOf("<a "), before.lastIndexOf("<a>")) > before.lastIndexOf("</a>")
    }

    private fun image(href: String, ref: ImageRef, view: ImageView?, inLink: Boolean): String {
        val name = escape(ref.alt.ifBlank { ref.source })
        fun linked(target: String, content: String) =
            if (inLink) content else "<a href=\"$target\">$content</a>"
        val url = view?.url
        if (url != null) return linked(href, "<img src=\"${escape(url)}\" alt=\"${escape(ref.alt)}\">")
        val problem = view?.problem ?: return name
        val note = " <i>${escape(describe(listOf(problem)).orEmpty())}</i>"
        val marked = mark(name, listOf(problem))
        return when {
            problem.status == BlockStatus.REMOTE -> linked(escape(ref.source), marked) + note
            view.openable -> linked(href, marked) + note
            else -> marked + note
        }
    }

    private fun parse(source: String): Parsed {
        val text = source.replace(MARK.toString(), "")
        val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(text)
        val generated = HtmlGenerator(text, tree, flavour).generateHtml()
            .removePrefix("<body>")
            .removeSuffix("</body>")
            // The generator decodes character references, which could spell a mark again.
            .replace(MARK.toString(), "")
        val fences = mutableListOf<Fence>()
        val fenced = FENCE.replace(generated) { match ->
            val language = unescape(match.groupValues[1]).trim()
            if (language.isEmpty()) return@replace match.value
            fences += Fence(language, unescape(match.groupValues[2]).removeSuffix("\n"))
            "${MARK}fence:${fences.lastIndex}$MARK"
        }
        val images = mutableListOf<ImageRef>()
        val extracted = IMAGE.replace(fenced) { match ->
            val attributes = ATTRIBUTE.findAll(match.groupValues[1]).associate { attribute ->
                val value = attribute.groups[2] ?: attribute.groups[3] ?: attribute.groups[4]
                attribute.groupValues[1].lowercase() to unescape(value?.value.orEmpty())
            }
            val src = attributes["src"]?.trim().orEmpty()
            if (src.isEmpty()) return@replace ""
            images += ImageRef(src, attributes["alt"].orEmpty())
            "${MARK}image:${images.lastIndex}$MARK"
        }
        return Parsed(sanitize(extracted), fences, images)
    }

    private fun unescape(s: String): String = ENTITY.replace(s) { match ->
        when (val name = match.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (name[1] == 'x' || name[1] == 'X') name.drop(2).toIntOrNull(16)
                else name.drop(1).toIntOrNull()
                if (code == null || !Character.isValidCodePoint(code)) match.value
                else String(Character.toChars(code))
            }
        }
    }

    private fun count(kind: String, links: Int, diffs: Int): Int = if (kind == LINK_CITATION) links else diffs

    /** 0-based index of the target cited by [number] among [count] of its kind. */
    private fun cited(number: String, count: Int): Int? =
        number.toIntOrNull()?.takeIf { it in 1..count }?.minus(1)

    /** Sets apart the text of a link that cannot be trusted; a null [status] is a dead citation. */
    private fun mark(html: String, status: LinkStatus?): String = when (status) {
        LinkStatus.OK -> html
        LinkStatus.AMBIGUOUS, LinkStatus.FUZZY -> marked(html, broken = false)
        LinkStatus.UNRESOLVED, LinkStatus.FILE_NOT_FOUND, null -> marked(html, broken = true)
    }

    private fun mark(html: String, problems: List<Problem>): String {
        if (problems.isEmpty()) return html
        val doubtful = setOf(
            BlockStatus.TRUNCATED, BlockStatus.AMBIGUOUS, BlockStatus.FUZZY,
            BlockStatus.END_ANCHOR_NOT_FOUND, BlockStatus.EMPTY_DIFF, BlockStatus.REMOTE,
        )
        // A cut block is complete as far as it goes: nothing to doubt about its target.
        if (problems.all { it.status == BlockStatus.TRUNCATED }) return html
        return marked(html, broken = problems.any { it.status !in doubtful })
    }

    private fun marked(html: String, broken: Boolean): String {
        val (color, sign) = if (broken) BROKEN_COLOR to "&#10007;" else DOUBTFUL_COLOR to "&#9888;"
        return "<span style=\"color: $color\">$sign $html</span>"
    }

    private fun sanitize(html: String): String =
        html.replace(FORBIDDEN_TAG, "").replace(FORBIDDEN_OPENING, "&lt;")
}
