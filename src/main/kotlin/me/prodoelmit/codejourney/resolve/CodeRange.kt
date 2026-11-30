package me.prodoelmit.codejourney.resolve

import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.JourneyCode
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.Problem

/** Which lines of a file a code excerpt shows. */
object CodeRange {
    const val MAX_LINES = 60
    const val MAX_LINE_LENGTH = 300

    /** Lines shown after the anchor when nothing says where the excerpt ends. */
    const val DEFAULT_LINES_AFTER = 9

    /**
     * @param outcome what is known about the anchor
     * @param anchorMatch offsets of the anchor; null if it was not found
     * @param firstLine 1-based, null if there is nothing to show
     */
    data class Result(
        val outcome: LinkOutcome,
        val anchorMatch: AnchorMatch?,
        val firstLine: Int?,
        val lastLine: Int?,
        val problems: List<Problem>,
    )

    /** @param text the file with `\n` line separators */
    fun resolve(text: CharSequence, code: JourneyCode, checkCancelled: () -> Unit = {}): Result {
        val lineStarts = lineStarts(text)
        val search = AnchorResolver.search(text, code.anchor, code.line, checkCancelled)
        val outcome = LinkOutcome.of(search, code.anchor, code.line, lineStarts.size)
        val match = search.match
        val problems = mutableListOf<Problem>()
        when (outcome.status) {
            LinkStatus.OK -> {}
            LinkStatus.AMBIGUOUS -> problems += Problem(BlockStatus.AMBIGUOUS, outcome.message.orEmpty())
            LinkStatus.FUZZY -> problems += Problem(BlockStatus.FUZZY, outcome.message.orEmpty())
            LinkStatus.UNRESOLVED, LinkStatus.FILE_NOT_FOUND ->
                problems += Problem(BlockStatus.UNRESOLVED, outcome.message.orEmpty())
        }
        if (match == null) return Result(outcome, null, null, null, problems)

        val anchorLast = lineOf(lineStarts, match.endOffset - 1)
        var end: Int? = null
        val endAnchor = code.end_anchor?.takeIf { it.isNotBlank() }
        if (endAnchor != null) {
            // Searched from the anchor on, so the first occurrence after it wins.
            val rest = text.subSequence(match.startOffset, text.length)
            val found = AnchorResolver.search(rest, endAnchor, 1, checkCancelled).match
            if (found == null) {
                problems += Problem(
                    BlockStatus.END_ANCHOR_NOT_FOUND,
                    "end_anchor not found at or after the anchor; showing the default number of lines",
                )
            } else {
                end = lineOf(lineStarts, match.startOffset + found.endOffset - 1)
                if (found.kind == MatchKind.FUZZY || found.kind == MatchKind.PARTIAL) {
                    problems += Problem(BlockStatus.FUZZY, "end_anchor matched only approximately, at line $end")
                }
            }
        }
        val after = code.lines_after ?: if (end != null) 0 else DEFAULT_LINES_AFTER
        val first = (match.line - (code.lines_before ?: 0).coerceIn(0, lineStarts.size)).coerceAtLeast(1)
        val wanted = ((end ?: anchorLast) + after.coerceIn(0, lineStarts.size))
            .coerceAtMost(lineStarts.size)
            .coerceAtLeast(first)
        val last = minOf(wanted, first + MAX_LINES - 1)
        if (last < wanted) {
            problems += Problem(BlockStatus.TRUNCATED, "Cut to $MAX_LINES lines; lines $first-$wanted were asked for")
        }
        val long = (first..last).count { lineLength(text, lineStarts, it) > MAX_LINE_LENGTH }
        if (long > 0) {
            problems += Problem(BlockStatus.TRUNCATED, "$long line(s) cut to $MAX_LINE_LENGTH characters")
        }
        return Result(outcome, match, first, last, problems)
    }

    /** Offsets of the lines; a final line break does not start another line. */
    fun lineStarts(text: CharSequence): IntArray = buildList {
        add(0)
        for (i in 0 until text.length - 1) if (text[i] == '\n') add(i + 1)
    }.toIntArray()

    /** Offset of the end of 1-based [line], before its line break. */
    fun lineEnd(text: CharSequence, lineStarts: IntArray, line: Int): Int {
        if (line < lineStarts.size) return lineStarts[line] - 1
        return if (text.endsWith('\n')) text.length - 1 else text.length
    }

    private fun lineLength(text: CharSequence, lineStarts: IntArray, line: Int): Int =
        lineEnd(text, lineStarts, line) - lineStarts[line - 1]

    private fun lineOf(lineStarts: IntArray, offset: Int): Int {
        val i = lineStarts.binarySearch(offset)
        return if (i >= 0) i + 1 else -i - 1
    }
}
