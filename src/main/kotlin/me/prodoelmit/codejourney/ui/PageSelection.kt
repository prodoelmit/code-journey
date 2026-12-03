package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.Journey
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.SelectionKind
import javax.swing.text.Document
import javax.swing.text.Element
import javax.swing.text.html.HTML

/** A selection of the page of a saved journey. @param step 1-based */
data class PageSelection(val journeyId: String, val step: Int, val selection: QuestionSelection) {
    companion object {
        const val MAX_TEXT = 4000

        /** Element ids of the page, which tell what a selection is in. */
        fun stepId(step: Int) = "cj-step-$step"

        fun questionId(index: Int) = "cj-question-$index"

        /** The id of the excerpt or diff behind [target]. */
        fun blockId(target: Target) = "cj-${target.kind.segment}-${target.step}-${target.index}"

        private val BLOCK = Regex("cj-(code|diff)-(\\d+)-(\\d+)")
        private val HUNK = Regex("""@@ -(\d+),\d+ \+(\d+),\d+ @@.*""")

        /**
         * What the selection `[start, end)` of [document], the rendered page of [journey], is about;
         * null if it holds no text or lies outside every step, or the journey is not saved.
         */
        fun of(journey: Journey, document: Document, start: Int, end: Int): PageSelection? {
            val journeyId = journey.id ?: return null
            val (from, to) = trimmed(document, start, end) ?: return null
            val first = path(document, from)
            val last = path(document, to - 1)

            val step = (first.keys + last.keys).firstNotNullOfOrNull { id ->
                id.removePrefix("cj-step-").takeIf { it != id }?.toIntOrNull()
            } ?: return null
            val question = first.keys.firstNotNullOfOrNull { id ->
                id.removePrefix("cj-question-").takeIf { it != id }?.toIntOrNull()
            }?.let { journey.questions.getOrNull(it)?.question }

            val whole = QuestionSelection(
                kind = if (question == null) SelectionKind.PROSE else SelectionKind.ANSWER,
                text = cut(document.getText(from, to - from)),
                inReplyTo = question?.id,
            )
            val block = first.keys.firstOrNull { BLOCK.matches(it) && it in last.keys }
            val selection = block?.let { id ->
                val (kind, unit, index) = BLOCK.matchEntire(id)!!.destructured
                val element = first.getValue(id)
                val rendered = document.getText(element.startOffset, element.endOffset - element.startOffset)
                val range = from - element.startOffset until to - element.startOffset
                if (kind == "code") {
                    code(journey, unit.toInt(), index.toInt(), rendered, range, whole)
                } else {
                    diff(journey, unit.toInt(), index.toInt(), rendered, range, whole)
                }
            } ?: whole
            return PageSelection(journeyId, step + 1, selection)
        }

        /**
         * What the selection `[start, end)` of [document], the page of the Questions tab, is about: text of the
         * question or answer [questions] shows there, so a follow-up to it; null if it holds no text or lies in none.
         */
        fun ofQuestions(questions: List<Question>, document: Document, start: Int, end: Int): QuestionSelection? {
            val (from, to) = trimmed(document, start, end) ?: return null
            val first = path(document, from)
            val asked = first.keys.firstNotNullOfOrNull { id ->
                id.removePrefix("cj-question-").takeIf { it != id }?.toIntOrNull()
            }?.let { questions.getOrNull(it) } ?: return null
            return QuestionSelection(
                kind = SelectionKind.ANSWER,
                text = cut(document.getText(from, to - from)),
                inReplyTo = asked.id,
            )
        }

        /** [start, end) without the blank edges, which belong to the neighbouring elements; null if nothing is left. */
        private fun trimmed(document: Document, start: Int, end: Int): Pair<Int, Int>? {
            if (end <= start || document.getText(start, end - start).isBlank()) return null
            var from = start
            var to = end
            while (document.getText(from, 1).isBlank()) from++
            while (document.getText(to - 1, 1).isBlank()) to--
            return from to to
        }

        /** The elements with an id that hold [offset], by id, outermost first. */
        private fun path(document: Document, offset: Int): Map<String, Element> = buildMap {
            var element = document.defaultRootElement
            while (true) {
                // The outermost element of an id: Swing's paragraphs inside a <pre> may carry its attributes too.
                (element.attributes.getAttribute(HTML.Attribute.ID) as? String)?.let { putIfAbsent(it, element) }
                if (element.isLeaf) break
                element = element.getElement(element.getElementIndex(offset))
            }
        }

        /** The lines of [rendered] the [range] touches. */
        private fun touched(rendered: String, range: IntRange): IntRange {
            fun line(offset: Int) = rendered.substring(0, offset).count { it == '\n' }
            return line(range.first)..line(range.last)
        }

        private fun code(
            journey: Journey,
            unit: Int,
            index: Int,
            rendered: String,
            range: IntRange,
            whole: QuestionSelection,
        ): QuestionSelection? {
            val code = journey.shownBlocks(unit)?.code?.getOrNull(index) ?: return null
            val first = code.firstLine ?: return null
            val last = code.lastLine ?: return null
            val lines = touched(rendered, range)
            // The line number and two spaces in front of every line, see StyledCode.
            val gutter = last.toString().length + 2
            var offset = 0
            val text = rendered.split('\n').mapIndexedNotNull { number, line ->
                val from = maxOf(range.first - offset, gutter).coerceAtMost(line.length)
                val to = (range.last + 1 - offset).coerceIn(from, line.length)
                offset += line.length + 1
                if (number in lines) line.substring(from, to) else null
            }.joinToString("\n")
            val source = code.text.split('\n')
            val startLine = first + lines.first
            val endLine = minOf(first + lines.last, last)
            return whole.copy(
                kind = SelectionKind.CODE,
                text = cut(text),
                file = code.spec.file,
                startLine = startLine,
                endLine = endLine,
                anchor = (startLine..endLine).firstNotNullOfOrNull { source.getOrNull(it - 1)?.takeIf(String::isNotBlank) }
                    ?.trim(),
            )
        }

        private fun diff(
            journey: Journey,
            unit: Int,
            index: Int,
            rendered: String,
            range: IntRange,
            whole: QuestionSelection,
        ): QuestionSelection? {
            val diff = journey.shownBlocks(unit)?.diffs?.getOrNull(index) ?: return null
            class Line(val sign: Char, val before: Int, val after: Int)

            var before = 0
            var after = 0
            val lines = rendered.split('\n').map { line ->
                val hunk = HUNK.matchEntire(line)
                if (hunk != null) {
                    before = hunk.groupValues[1].toInt()
                    after = hunk.groupValues[2].toInt()
                    null
                } else {
                    val sign = line.firstOrNull() ?: ' '
                    Line(sign, before, after).also {
                        if (sign != '+') before++
                        if (sign != '-') after++
                    }
                }
            }
            val selected = touched(rendered, range).mapNotNull { lines.getOrNull(it) }
            val removedOnly = selected.isNotEmpty() && selected.all { it.sign == '-' }
            val numbers = if (removedOnly) {
                selected.map { it.before }
            } else {
                selected.filter { it.sign != '-' }.map { it.after }
            }
            val source = (if (removedOnly) diff.before else diff.after)?.split('\n').orEmpty()
            return whole.copy(
                kind = SelectionKind.DIFF,
                file = diff.spec.file,
                startLine = numbers.firstOrNull(),
                endLine = numbers.lastOrNull(),
                anchor = numbers.firstNotNullOfOrNull { source.getOrNull(it - 1)?.takeIf(String::isNotBlank) }?.trim(),
                diff = index + 1,
                side = if (removedOnly) "before" else "after",
            )
        }

        private fun cut(text: String) = if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT) + "…"
    }
}
