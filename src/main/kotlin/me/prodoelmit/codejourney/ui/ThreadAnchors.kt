package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.SelectionKind
import javax.swing.text.Document
import javax.swing.text.Element
import javax.swing.text.html.HTML

/**
 * Finds the text a thread is about in the rendered journey page, by its first and last lines: within its step,
 * and within the excerpts or the diff it was selected in.
 */
object ThreadAnchors {
    /** The characters of [document] that [selection] of step [step] (0-based) covers, null if they are not there. */
    fun locate(document: Document, step: Int, selection: QuestionSelection): IntRange? {
        val (first, last) = edges(selection.text) ?: return null
        val matches = matches(document, step, selection, first)
        val (start, region) = matches.getOrNull(selection.occurrence ?: 0) ?: return null
        var end = start + first.length
        if (last != null) {
            val rest = document.getText(end, region.last + 1 - end)
            val at = rest.indexOf(last)
            if (at >= 0) end += at + last.length
        }
        return start until end
    }

    /** Which match of its text the selection that starts at [from] is. */
    fun occurrence(document: Document, step: Int, selection: QuestionSelection, from: Int): Int {
        val (first, _) = edges(selection.text) ?: return 0
        return matches(document, step, selection, first).count { it.first < from }
    }

    /** The first and, of several, the last line of [text] that is not blank. */
    private fun edges(text: String): Pair<String, String?>? {
        val lines = text.removeSuffix("…").split('\n').filter { it.isNotBlank() }
        val first = lines.firstOrNull() ?: return null
        return first to lines.drop(1).lastOrNull()
    }

    /** Where [line] starts, each with the region it lies in, in document order. */
    private fun matches(document: Document, step: Int, selection: QuestionSelection, line: String): List<Pair<Int, IntRange>> =
        regions(document, step, selection).flatMap { region ->
            val text = document.getText(region.first, region.last - region.first + 1)
            generateSequence(text.indexOf(line).takeIf { it >= 0 }) { previous ->
                text.indexOf(line, previous + 1).takeIf { it >= 0 }
            }.map { region.first + it to region }.toList()
        }

    /** The parts of the page the selection may be in. */
    private fun regions(document: Document, step: Int, selection: QuestionSelection): List<IntRange> {
        val stepElement = elements(document.defaultRootElement) { it == PageSelection.stepId(step) }.firstOrNull()
            ?: return emptyList()
        val diff = selection.diff
        val blocks = when {
            selection.kind == SelectionKind.CODE -> elements(stepElement) { it.startsWith("cj-code-$step-") }
            selection.kind == SelectionKind.DIFF && diff != null ->
                elements(stepElement) { it == "cj-diff-$step-${diff - 1}" }

            else -> emptyList()
        }
        if (blocks.isNotEmpty()) return blocks.map { it.startOffset until minOf(it.endOffset, document.length) }
        // The whole step, but for the lines of its threads, which repeat the quotes.
        val markers = elements(stepElement) { it == PageSelection.threadsId(step) }.firstOrNull()
        val end = minOf(markers?.startOffset ?: stepElement.endOffset, document.length)
        return listOf(stepElement.startOffset until end)
    }

    /** The outermost elements under [root], itself included, whose id [matches]. */
    private fun elements(root: Element, matches: (String) -> Boolean): List<Element> {
        val id = root.attributes.getAttribute(HTML.Attribute.ID) as? String
        if (id != null && matches(id)) return listOf(root)
        return (0 until root.elementCount).flatMap { elements(root.getElement(it), matches) }
    }
}
