package me.prodoelmit.codejourney.resolve

import kotlin.math.abs

enum class MatchKind { EXACT, NORMALIZED, FUZZY }

/**
 * Where an anchor was found. Offsets refer to the text with line separators normalised to `\n`
 * (which is what an IDE document holds), [line] is the 1-based line of [startOffset].
 */
data class AnchorMatch(
    val kind: MatchKind,
    val startOffset: Int,
    val endOffset: Int,
    val line: Int,
    /** Several places matched equally well and the hint could not tell them apart. */
    val ambiguous: Boolean,
    /** Number of places (distinct lines) that competed for this match. */
    val candidates: Int,
)

/**
 * Finds a verbatim-ish code snippet in a file: exact, then whitespace-insensitive, then fuzzy.
 * The line hint only chooses between candidates, so a wrong hint never prevents a match.
 */
object AnchorResolver {
    const val MAX_ANCHOR_LENGTH = 500

    private const val MIN_FUZZY_LENGTH = 8
    private const val MIN_FUZZY_SCORE = 0.8
    private const val FUZZY_TIE_MARGIN = 0.05
    private const val EPSILON = 1e-9

    fun resolve(text: CharSequence, anchor: String, lineHint: Int? = null): AnchorMatch? {
        val source = normalizeLineEnds(text.toString())
        val pattern = normalizeLineEnds(anchor).trim().take(MAX_ANCHOR_LENGTH).trimEnd()
        if (pattern.isEmpty()) return null

        val lines = LineIndex(source)
        pickNearest(MatchKind.EXACT, occurrences(source, pattern), lines, lineHint)?.let { return it }

        val squashed = Squashed.of(source)
        val squashedPattern = Squashed.of(pattern).text
        val normalized = occurrences(squashed.text, squashedPattern).map {
            squashed.originalRange(it.first, it.last + 1)
        }
        pickNearest(MatchKind.NORMALIZED, normalized, lines, lineHint)?.let { return it }

        if (squashedPattern.length < MIN_FUZZY_LENGTH) return null
        val windowSize = pattern.count { it == '\n' } + 1
        return fuzzy(squashed, squashedPattern, windowSize, lines, lineHint)
    }

    private fun normalizeLineEnds(s: String): String = s.replace("\r\n", "\n").replace('\r', '\n')

    private fun occurrences(text: String, pattern: String): List<IntRange> =
        generateSequence(text.indexOf(pattern).takeIf { it >= 0 }) { previous ->
            text.indexOf(pattern, previous + 1).takeIf { it >= 0 }
        }.map { it until it + pattern.length }.toList()

    private fun pickNearest(kind: MatchKind, ranges: List<IntRange>, lines: LineIndex, hint: Int?): AnchorMatch? {
        // Repeats within one line lead to the same place, so only the first of them competes.
        val perLine = ranges.distinctBy { lines.lineOf(it.first) }
        if (perLine.isEmpty()) return null
        val distance = { range: IntRange -> if (hint == null) 0L else abs(lines.lineOf(range.first).toLong() - hint) }
        val best = perLine.minBy(distance)
        val ambiguous = perLine.count { distance(it) == distance(best) } > 1
        return AnchorMatch(kind, best.first, best.last + 1, lines.lineOf(best.first), ambiguous, perLine.size)
    }

    private class Scored(val range: IntRange, val score: Double)

    private fun fuzzy(
        source: Squashed,
        pattern: String,
        windowSize: Int,
        lines: LineIndex,
        hint: Int?,
    ): AnchorMatch? {
        val maxDistance = ((1 - MIN_FUZZY_SCORE) * pattern.length + EPSILON).toInt()
        val size = windowSize.coerceAtMost(lines.count)
        val found = ArrayList<Scored>()
        val matcher = ApproximateMatcher(pattern)
        for (first in 0..lines.count - size) {
            val from = source.indexAtOrAfter(lines.startOf(first))
            val to = if (first + size < lines.count) source.indexAtOrAfter(lines.startOf(first + size)) else source.text.length
            if (!matcher.mayMatch(source.text, from, to, maxDistance)) continue
            val hit = matcher.find(source.text, from, to) ?: continue
            if (hit.distance > maxDistance) continue
            val score = 1.0 - hit.distance.toDouble() / pattern.length
            found += Scored(source.originalRange(hit.start, hit.end), score)
        }
        if (found.isEmpty()) return null

        // Neighbouring windows see parts of the same place: keep the best one of each overlapping group.
        val distinct = ArrayList<Scored>()
        for (candidate in found.sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.range.first })) {
            if (distinct.none { it.range.first <= candidate.range.last && candidate.range.first <= it.range.last }) {
                distinct += candidate
            }
        }
        val best = distinct.first().score
        val close = distinct.filter { best - it.score <= FUZZY_TIE_MARGIN + EPSILON }
        val distance = { s: Scored -> if (hint == null) 0L else abs(lines.lineOf(s.range.first).toLong() - hint) }
        // `close` is ordered by score, so without a hint the best score wins.
        val chosen = close.minBy(distance)
        val ambiguous = if (hint == null) close.size > 1 else close.count { distance(it) == distance(chosen) } > 1
        return AnchorMatch(
            MatchKind.FUZZY,
            chosen.range.first,
            chosen.range.last + 1,
            lines.lineOf(chosen.range.first),
            ambiguous,
            close.size,
        )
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
    private class Squashed(val text: String, private val offsets: IntArray) {
        fun originalRange(start: Int, end: Int): IntRange = offsets[start]..offsets[end - 1]

        fun indexAtOrAfter(originalOffset: Int): Int {
            val i = offsets.binarySearch(originalOffset)
            return if (i >= 0) i else -i - 1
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
                return Squashed(out.toString(), offsets.copyOf(out.length))
            }

            private fun isWord(c: Char) = c.isLetterOrDigit() || c == '_'
        }
    }

    private class Hit(val start: Int, val end: Int, val distance: Int)

    /** Edit distance between the pattern and the closest substring of a text range (Sellers). */
    private class ApproximateMatcher(private val pattern: String) {
        private val cost = IntArray(pattern.length + 1)
        private val origin = IntArray(pattern.length + 1)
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

        fun find(text: String, from: Int, to: Int): Hit? {
            val m = pattern.length
            for (j in 0..m) {
                cost[j] = j
                origin[j] = from
            }
            var best: Hit? = null
            for (t in from until to) {
                var diagonal = cost[0]
                var diagonalOrigin = origin[0]
                cost[0] = 0
                origin[0] = t + 1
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
                if (end <= start) continue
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
    }
}
