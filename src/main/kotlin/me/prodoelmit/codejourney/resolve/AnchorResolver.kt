package me.prodoelmit.codejourney.resolve

import java.util.TreeMap
import kotlin.math.abs

/** [PARTIAL]: the anchor occurs only as a piece of longer identifiers. */
enum class MatchKind { EXACT, NORMALIZED, PARTIAL, FUZZY }

/**
 * Where an anchor was found. Offsets refer to the text with line separators normalised to `\n`
 * (which is what an IDE document holds), [line] is the 1-based line of [startOffset].
 */
data class AnchorMatch(
    val kind: MatchKind,
    val startOffset: Int,
    val endOffset: Int,
    val line: Int,
    /** Several places matched equally well and the hint is not close enough to one of them to tell them apart. */
    val ambiguous: Boolean,
    /** Number of places (distinct lines) that competed for this match. */
    val candidates: Int,
)

/** Outcome of a search; [gaveUp] means the approximate search hit its cost limit before covering the file. */
data class AnchorSearch(val match: AnchorMatch?, val gaveUp: Boolean = false)

/**
 * Finds a verbatim-ish code snippet in a file: exact, then whitespace-insensitive, then inside
 * longer identifiers, then fuzzy.
 * The line hint only chooses between candidates, so a wrong hint never prevents a match.
 */
object AnchorResolver {
    const val MAX_ANCHOR_LENGTH = 500

    /** How far off a line hint may be and still be trusted to choose between several matches. */
    const val MAX_HINT_DRIFT = 20

    private const val MIN_FUZZY_LENGTH = 8
    private const val MIN_FUZZY_SCORE = 0.8
    private const val FUZZY_TIE_MARGIN = 0.05
    private const val EPSILON = 1e-9

    /** Lines a fuzzy match may span beyond the anchor's own: wrapped or inserted lines. */
    private const val FUZZY_LINE_SLACK = 3

    /** Cost limit of one fuzzy search in edit distance table cells; well under a second. */
    private const val MAX_FUZZY_CELLS = 200_000_000L

    private const val GRAM = 3
    private const val CHECK_INTERVAL = 1024

    fun resolve(text: CharSequence, anchor: String, lineHint: Int? = null): AnchorMatch? =
        search(text, anchor, lineHint).match

    /** @param checkCancelled called regularly during the search; throws to abort it. */
    fun search(
        text: CharSequence,
        anchor: String,
        lineHint: Int? = null,
        checkCancelled: () -> Unit = {},
    ): AnchorSearch {
        checkCancelled()
        val source = normalizeLineEnds(text.toString())
        val full = normalizeLineEnds(anchor).trim()
        val pattern = full.take(MAX_ANCHOR_LENGTH).trimEnd()
        if (pattern.isEmpty()) return AnchorSearch(null)
        // A cut anchor may end in the middle of an identifier.
        val checkEnd = full.length <= MAX_ANCHOR_LENGTH

        val lines = LineIndex(source)
        val exact = occurrences(source, pattern, checkCancelled)
        pickNearest(MatchKind.EXACT, exact.filter { isWhole(source, it, checkEnd) }, lines, lineHint)
            ?.let { return AnchorSearch(it) }

        val squashed = Squashed.of(source)
        val squashedPattern = Squashed.of(pattern)
        val normalized = occurrences(squashed.text, squashedPattern.text, checkCancelled)
        val toOriginal = { range: IntRange -> squashed.originalRange(range.first, range.last + 1) }
        val whole = normalized.filter { isWhole(squashed.text, it, checkEnd) }.map(toOriginal)
        pickNearest(MatchKind.NORMALIZED, whole, lines, lineHint)?.let { return AnchorSearch(it) }

        val partial = exact.ifEmpty { normalized.map(toOriginal) }
        pickNearest(MatchKind.PARTIAL, partial, lines, lineHint)?.let { return AnchorSearch(it) }

        if (squashedPattern.text.length < MIN_FUZZY_LENGTH) return AnchorSearch(null)
        val anchorLines = pattern.count { it == '\n' } + 1
        return fuzzy(squashed, squashedPattern, anchorLines, lines, lineHint, checkCancelled)
    }

    private fun normalizeLineEnds(s: String): String = s.replace("\r\n", "\n").replace('\r', '\n')

    private fun isWord(c: Char) = c.isLetterOrDigit() || c == '_'

    /** Whether the occurrence neither starts nor (with [checkEnd]) ends inside a longer identifier. */
    private fun isWhole(text: String, range: IntRange, checkEnd: Boolean): Boolean {
        val cutsStart = range.first > 0 && isWord(text[range.first]) && isWord(text[range.first - 1])
        val cutsEnd = checkEnd && range.last + 1 < text.length && isWord(text[range.last]) && isWord(text[range.last + 1])
        return !cutsStart && !cutsEnd
    }

    private fun occurrences(text: String, pattern: String, checkCancelled: () -> Unit): List<IntRange> {
        val found = ArrayList<IntRange>()
        var from = text.indexOf(pattern)
        while (from >= 0) {
            if (found.size % CHECK_INTERVAL == 0) checkCancelled()
            found += from until from + pattern.length
            from = text.indexOf(pattern, from + 1)
        }
        return found
    }

    private fun pickNearest(kind: MatchKind, ranges: List<IntRange>, lines: LineIndex, hint: Int?): AnchorMatch? {
        // Repeats within one line lead to the same place, so only the first of them competes.
        val perLine = ranges.distinctBy { lines.lineOf(it.first) }
        if (perLine.isEmpty()) return null
        val distance = { range: IntRange -> distance(lines.lineOf(range.first), hint) }
        val best = perLine.minBy(distance)
        val ambiguous = isAmbiguous(perLine.map(distance), hint)
        return AnchorMatch(kind, best.first, best.last + 1, lines.lineOf(best.first), ambiguous, perLine.size)
    }

    private fun distance(line: Int, hint: Int?): Long = if (hint == null) 0L else abs(line.toLong() - hint)

    /** Whether the hint fails to single out one of the competing places, given their distances from it. */
    private fun isAmbiguous(distances: List<Long>, hint: Int?): Boolean {
        if (distances.size < 2) return false
        if (hint == null) return true
        val best = distances.min()
        return best > MAX_HINT_DRIFT || distances.count { it == best } > 1
    }

    private class Scored(val range: IntRange, val score: Double)

    /**
     * For every line, the closest approximation of the pattern that starts on it. Lines that cannot
     * hold one are rejected cheaply, the others are examined nearest to the hint first.
     */
    private fun fuzzy(
        source: Squashed,
        pattern: Squashed,
        anchorLines: Int,
        lines: LineIndex,
        hint: Int?,
        checkCancelled: () -> Unit,
    ): AnchorSearch {
        val length = pattern.text.length
        val maxDistance = ((1 - MIN_FUZZY_SCORE) * length + EPSILON).toInt()
        val size = anchorLines + FUZZY_LINE_SLACK
        // Offsets of the lines in the squashed text, with its end as the last element.
        val starts = IntArray(lines.count + 1) {
            if (it < lines.count) source.indexAtOrAfter(lines.startOf(it)) else source.text.length
        }
        val grams = sharedGramsBefore(source.text, pattern.text, starts, checkCancelled)
        // An edit destroys at most GRAM of the pattern's grams.
        val neededGrams = length - GRAM + 1 - GRAM * maxDistance
        var windows = (0 until lines.count).filter {
            starts[it] < starts[it + 1] && grams[minOf(it + size, lines.count)] - grams[it] >= neededGrams
        }
        if (hint != null) windows = windows.sortedBy { distance(it + 1, hint) }

        val matcher = ApproximateMatcher(pattern.text, pattern.lineBreaks())
        val found = ArrayList<Scored>()
        var budget = MAX_FUZZY_CELLS
        var gaveUp = false
        for (first in windows) {
            checkCancelled()
            val end = minOf(first + size, lines.count)
            val from = starts[first]
            val to = if (anchorLines > 1) starts[end]
            else minOf(starts[end].toLong(), starts[first + 1].toLong() + length + maxDistance).toInt()
            if (!matcher.mayMatch(source.text, from, to, maxDistance)) continue
            val cells = (to - from).toLong() * length
            if (cells > budget) {
                gaveUp = true
                continue
            }
            budget -= cells
            val hit = matcher.find(source.text, starts, first, to, checkCancelled) ?: continue
            if (hit.distance > maxDistance) continue
            found += Scored(source.originalRange(hit.start, hit.end), 1.0 - hit.distance.toDouble() / length)
        }
        if (found.isEmpty()) return AnchorSearch(null, gaveUp)

        // Neighbouring windows see parts of the same place: keep the best one of each overlapping group.
        val distinct = ArrayList<Scored>()
        val taken = TreeMap<Int, Int>()
        for (candidate in found.sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.range.first })) {
            val before = taken.floorEntry(candidate.range.last)
            if (before == null || before.value < candidate.range.first) {
                taken[candidate.range.first] = candidate.range.last
                distinct += candidate
            }
        }
        val best = distinct.first().score
        val close = distinct.filter { best - it.score <= FUZZY_TIE_MARGIN + EPSILON }
        val distance = { s: Scored -> distance(lines.lineOf(s.range.first), hint) }
        // `close` is ordered by score, so without a hint the best score wins.
        val chosen = close.minBy(distance)
        val match = AnchorMatch(
            MatchKind.FUZZY,
            chosen.range.first,
            chosen.range.last + 1,
            lines.lineOf(chosen.range.first),
            isAmbiguous(close.map(distance), hint),
            close.size,
        )
        return AnchorSearch(match, gaveUp)
    }

    /**
     * Element `i` counts the positions on the lines before line `i` whose gram also occurs in the
     * pattern (hash collisions only make the count larger, which is safe for rejecting).
     */
    private fun sharedGramsBefore(
        text: String,
        pattern: String,
        starts: IntArray,
        checkCancelled: () -> Unit,
    ): IntArray {
        fun hash(s: String, at: Int) = ((s[at].code * 961) + (s[at + 1].code * 31) + s[at + 2].code) and 0xFFFF
        val wanted = BooleanArray(0x10000)
        for (i in 0..pattern.length - GRAM) wanted[hash(pattern, i)] = true
        val counts = IntArray(starts.size)
        for (line in 0 until starts.size - 1) {
            if (line % CHECK_INTERVAL == 0) checkCancelled()
            var count = counts[line]
            for (i in starts[line] until minOf(starts[line + 1], text.length - GRAM + 1)) {
                if (wanted[hash(text, i)]) count++
            }
            counts[line + 1] = count
        }
        return counts
    }

    private class LineIndex(text: String) {
        private val starts: IntArray = buildList {
            add(0)
            text.forEachIndexed { i, c -> if (c == '\n' && i + 1 < text.length) add(i + 1) }
        }.toIntArray()

        val count: Int get() = starts.size

        fun startOf(index: Int): Int = starts[index]

        /** 1-based line containing [offset]. */
        fun lineOf(offset: Int): Int {
            val i = starts.binarySearch(offset)
            return if (i >= 0) i + 1 else -i - 1
        }
    }

    /**
     * Text with whitespace runs collapsed to one space between two word characters and dropped
     * everywhere else; [offsets] maps every remaining character back to the original.
     */
    private class Squashed(private val original: String, val text: String, private val offsets: IntArray) {
        fun originalRange(start: Int, end: Int): IntRange = offsets[start]..offsets[end - 1]

        fun indexAtOrAfter(originalOffset: Int): Int {
            val i = offsets.binarySearch(originalOffset)
            return if (i >= 0) i else -i - 1
        }

        /** Element `i` is true if the original has a line break between characters `i - 1` and `i`. */
        fun lineBreaks(): BooleanArray = BooleanArray(text.length) { i ->
            i > 0 && (offsets[i - 1] until offsets[i]).any { original[it] == '\n' }
        }

        companion object {
            fun of(source: String): Squashed {
                val out = StringBuilder(source.length)
                val offsets = IntArray(source.length)
                var gapStart = -1
                source.forEachIndexed { i, c ->
                    if (c.isWhitespace()) {
                        if (gapStart < 0) gapStart = i
                    } else {
                        if (gapStart >= 0 && out.isNotEmpty() && isWord(out.last()) && isWord(c)) {
                            offsets[out.length] = gapStart
                            out.append(' ')
                        }
                        gapStart = -1
                        offsets[out.length] = i
                        out.append(c)
                    }
                }
                return Squashed(source, out.toString(), offsets.copyOf(out.length))
            }
        }
    }

    private class Hit(val start: Int, val end: Int, val distance: Int)

    /**
     * Edit distance between the pattern and the closest substring of a text range (Sellers).
     * Where the pattern breaks a line ([lineBreaks]), a whole line of the text may be skipped for
     * the price of one edit.
     */
    private class ApproximateMatcher(private val pattern: String, lineBreaks: BooleanArray) {
        private val cost = IntArray(pattern.length + 1)
        private val origin = IntArray(pattern.length + 1)
        private val breaks: IntArray = lineBreaks.indices.filter { lineBreaks[it] }.toIntArray()

        /** [cost] and [origin] at the break positions as they were when the current line began. */
        private val skippedCost = IntArray(breaks.size)
        private val skippedOrigin = IntArray(breaks.size)
        private val needed: Map<Char, Int> = pattern.groupingBy { it }.eachCount()

        /** Cheap rejection: every pattern character missing from the range costs at least one edit. */
        fun mayMatch(text: String, from: Int, to: Int, maxDistance: Int): Boolean {
            val remaining = HashMap(needed)
            var missing = pattern.length
            for (i in from until to) {
                val left = remaining[text[i]] ?: continue
                if (left > 0) {
                    remaining[text[i]] = left - 1
                    missing--
                }
            }
            return missing <= maxDistance
        }

        /**
         * The best substring that starts on line [firstLine] and ends before [to].
         *
         * @param lineStarts offsets of the lines in [text]
         */
        fun find(
            text: String,
            lineStarts: IntArray,
            firstLine: Int,
            to: Int,
            checkCancelled: () -> Unit,
        ): Hit? {
            val m = pattern.length
            val from = lineStarts[firstLine]
            val firstLineEnd = lineStarts[firstLine + 1]
            for (j in 0..m) {
                cost[j] = j
                origin[j] = from
            }
            var nextLine = firstLine + 1
            var remembered = false
            var best: Hit? = null
            for (t in from until to) {
                if ((t - from) % CHECK_INTERVAL == 0) checkCancelled()
                if (t >= lineStarts[nextLine]) {
                    // Empty lines share their start offset with the following one.
                    while (t >= lineStarts[nextLine]) nextLine++
                    if (remembered) skipLine()
                    rememberLineStart()
                    remembered = true
                }
                var diagonal = cost[0]
                var diagonalOrigin = origin[0]
                // A match may start anywhere on the first line; later characters before it are edits.
                if (t + 1 < firstLineEnd) {
                    cost[0] = 0
                    origin[0] = t + 1
                } else {
                    cost[0] = diagonal + 1
                }
                for (j in 1..m) {
                    val above = cost[j]
                    val aboveOrigin = origin[j]
                    var value = diagonal + if (pattern[j - 1] == text[t]) 0 else 1
                    var start = diagonalOrigin
                    if (above + 1 < value) {
                        value = above + 1
                        start = aboveOrigin
                    }
                    if (cost[j - 1] + 1 < value) {
                        value = cost[j - 1] + 1
                        start = origin[j - 1]
                    }
                    cost[j] = value
                    origin[j] = start
                    diagonal = above
                    diagonalOrigin = aboveOrigin
                }
                val start = origin[m]
                val end = t + 1
                if (end <= start || start >= firstLineEnd) continue
                val current = best
                // Among equally distant substrings prefer the one whose length is closest to the pattern's.
                if (current == null || cost[m] < current.distance ||
                    cost[m] == current.distance && abs(end - start - m) < abs(current.end - current.start - m)
                ) {
                    best = Hit(start, end, cost[m])
                }
            }
            return best
        }

        private fun rememberLineStart() {
            for (i in breaks.indices) {
                skippedCost[i] = cost[breaks[i]]
                skippedOrigin[i] = origin[breaks[i]]
            }
        }

        /** Called at the end of a line other than the first: offers to have ignored it altogether. */
        private fun skipLine() {
            for (i in breaks.indices) {
                var j = breaks[i]
                var value = skippedCost[i] + 1
                val start = skippedOrigin[i]
                // The cheaper cell also makes the ones after it cheaper.
                while (j <= pattern.length && value < cost[j]) {
                    cost[j] = value++
                    origin[j] = start
                    j++
                }
            }
        }
    }
}
