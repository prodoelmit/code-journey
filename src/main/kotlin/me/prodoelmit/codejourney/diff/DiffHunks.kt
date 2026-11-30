package me.prodoelmit.codejourney.diff

import me.prodoelmit.codejourney.ui.DiffPalette
import me.prodoelmit.codejourney.ui.StyledLine
import me.prodoelmit.codejourney.ui.StyledRun

/** Lines `[start1, end1)` of the old text were replaced by lines `[start2, end2)` of the new one; 0-based. */
data class LineChange(val start1: Int, val end1: Int, val start2: Int, val end2: Int)

/** Unified diff hunks, built from line changes. */
object DiffHunks {
    const val CONTEXT = 3
    const val MAX_LINES = 80
    private const val HEADER_COLOR = "#8C8C8C"

    /** @param truncated whether lines were left out because of [MAX_LINES] */
    data class Result(val lines: List<StyledLine>, val truncated: Boolean)

    /**
     * @param before highlighted lines of the old text, as many as splitting it at `\n` gives
     * @param after the same for the new text
     * @param changes in order, not overlapping
     */
    fun build(
        before: List<StyledLine>,
        after: List<StyledLine>,
        changes: List<LineChange>,
        palette: DiffPalette,
    ): Result {
        val out = mutableListOf<StyledLine>()
        // The empty piece after a final line break is not a line worth showing as context.
        val size1 = before.size - if (before.lastOrNull()?.runs?.isEmpty() == true) 1 else 0
        val size2 = after.size - if (after.lastOrNull()?.runs?.isEmpty() == true) 1 else 0
        for (group in group(changes)) {
            val head = group.first()
            val tail = group.last()
            val from1 = (head.start1 - CONTEXT).coerceAtLeast(0)
            val from2 = (head.start2 - CONTEXT).coerceAtLeast(0)
            val to1 = maxOf(minOf(tail.end1 + CONTEXT, size1), tail.end1)
            val to2 = maxOf(minOf(tail.end2 + CONTEXT, size2), tail.end2)
            val header = "@@ -${range(from1, to1)} +${range(from2, to2)} @@"
            out += StyledLine(listOf(StyledRun(header, HEADER_COLOR)))
            var next = from1
            for (change in group) {
                for (i in next until change.start1) out += signed(" ", before[i], null)
                for (i in change.start1 until change.end1) out += signed("-", before[i], palette.removed)
                for (i in change.start2 until change.end2) out += signed("+", after[i], palette.added)
                next = change.end1
            }
            for (i in next until to1) out += signed(" ", before[i], null)
            if (out.size > MAX_LINES) break
        }
        return if (out.size > MAX_LINES) Result(out.take(MAX_LINES), true) else Result(out, false)
    }

    /** `start,count` of a hunk header; an empty range names the line before it. */
    private fun range(from: Int, to: Int): String = "${if (to > from) from + 1 else from},${to - from}"

    /** Changes whose context lines touch share a hunk. */
    private fun group(changes: List<LineChange>): List<List<LineChange>> {
        val groups = mutableListOf<MutableList<LineChange>>()
        for (change in changes) {
            val previous = groups.lastOrNull()?.last()
            if (previous != null && change.start1 - previous.end1 <= 2 * CONTEXT) groups.last() += change
            else groups += mutableListOf(change)
        }
        return groups
    }

    private fun signed(sign: String, line: StyledLine, background: String?): StyledLine =
        StyledLine(listOf(StyledRun(sign)) + line.runs, background)
}
