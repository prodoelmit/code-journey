package me.prodoelmit.codejourney.ui

/** A piece of a code line in one style; [color] is `#rrggbb`, null for the default text colour. */
data class StyledRun(
    val text: String,
    val color: String? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
)

/** One line of code without its line break. */
data class StyledLine(val runs: List<StyledRun>, val background: String? = null)

/** Backgrounds of added and removed diff lines, as `#rrggbb`. */
data class DiffPalette(val added: String, val removed: String)

/** Highlighted code as plain data, so that rendering it needs no IDE. */
object StyledCode {
    private const val TAB_WIDTH = 4
    private const val NUMBER_COLOR = "#8C8C8C"

    /** Splits [runs] at line breaks; the result has one line more than they contain `\n`. */
    fun lines(runs: List<StyledRun>): List<StyledLine> {
        val lines = mutableListOf<StyledLine>()
        var current = mutableListOf<StyledRun>()
        for (run in runs) {
            run.text.split('\n').forEachIndexed { index, part ->
                if (index > 0) {
                    lines += StyledLine(current)
                    current = mutableListOf()
                }
                if (part.isNotEmpty()) current += run.copy(text = part)
            }
        }
        lines += StyledLine(current)
        return lines
    }

    fun plain(text: String): List<StyledLine> = lines(listOf(StyledRun(text)))

    /** A unified diff written as text: added and removed lines get a background. */
    fun diff(text: String, palette: DiffPalette): List<StyledLine> = plain(text).map { line ->
        val content = line.runs.joinToString("") { it.text }
        val background = when {
            content.startsWith("+++") || content.startsWith("---") -> null
            content.startsWith("+") -> palette.added
            content.startsWith("-") -> palette.removed
            else -> null
        }
        line.copy(background = background)
    }

    /** Cuts a line longer than [max] characters, ending it with an ellipsis. */
    fun cut(line: StyledLine, max: Int): StyledLine {
        if (line.runs.sumOf { it.text.length } <= max) return line
        var left = max
        val runs = mutableListOf<StyledRun>()
        for (run in line.runs) {
            if (left <= 0) break
            val taken = run.text.take(left)
            runs += run.copy(text = taken)
            left -= taken.length
        }
        return line.copy(runs = runs + StyledRun("…"))
    }

    /**
     * @param firstNumber number of the first line; null for a block without line numbers
     * @param id of the element; needs no escaping
     */
    fun html(lines: List<StyledLine>, firstNumber: Int? = null, id: String? = null): String = buildString {
        append("<pre")
        if (id != null) append(" id=\"").append(id).append('"')
        append('>')
        val width = firstNumber?.let { (it + lines.size - 1).toString().length } ?: 0
        lines.forEachIndexed { index, line ->
            if (index > 0) append('\n')
            if (firstNumber != null) {
                val number = (firstNumber + index).toString().padStart(width)
                append("<span style=\"color: $NUMBER_COLOR\">").append(number).append("  </span>")
            }
            line.background?.let { append("<span style=\"background-color: ").append(it).append("\">") }
            var column = 0
            for (run in line.runs) {
                val text = expandTabs(run.text, column)
                column += text.length
                appendRun(run, text)
            }
            if (line.background != null) append("</span>")
        }
        append("</pre>")
    }

    private fun StringBuilder.appendRun(run: StyledRun, text: String) {
        if (run.bold) append("<b>")
        if (run.italic) append("<i>")
        if (run.color != null) append("<span style=\"color: ").append(run.color).append("\">")
        append(JourneyHtml.escape(text))
        if (run.color != null) append("</span>")
        if (run.italic) append("</i>")
        if (run.bold) append("</b>")
    }

    private fun expandTabs(text: String, startColumn: Int): String {
        if ('\t' !in text) return text
        return buildString {
            for (c in text) {
                if (c == '\t') repeat(TAB_WIDTH - (startColumn + length) % TAB_WIDTH) { append(' ') } else append(c)
            }
        }
    }
}
