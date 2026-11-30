package me.prodoelmit.codejourney.resolve

import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.LinkStatus

/** What is known about the target of a link. */
data class LinkOutcome(
    val status: LinkStatus,
    /** 1-based line the link opens at; null if the file was not found or not searched. */
    val line: Int?,
    val message: String?,
) {
    companion object {
        val FILE_NOT_FOUND = LinkOutcome(LinkStatus.FILE_NOT_FOUND, null, "No such file")

        /** The file exists but could not be searched. */
        fun unsearched(reason: String) = LinkOutcome(LinkStatus.UNRESOLVED, null, reason)

        /** @param lineCount number of lines of the searched file, which an unmatched link's [hint] is clamped to */
        fun of(search: AnchorSearch, anchor: String, hint: Int?, lineCount: Int): LinkOutcome {
            val match = search.match
            if (match == null) {
                val reason = when {
                    anchor.isBlank() -> "Empty anchor"
                    search.gaveUp -> "Anchor not found verbatim, and the approximate search stopped at its cost limit"
                    else -> "Anchor not found in the file"
                }
                return LinkOutcome(LinkStatus.UNRESOLVED, (hint ?: 1).coerceIn(1, lineCount.coerceAtLeast(1)), reason)
            }
            val places = if (match.candidates > 1) ", one of ${match.candidates} similar places" else ""
            return when {
                match.kind == MatchKind.PARTIAL -> LinkOutcome(
                    LinkStatus.FUZZY,
                    match.line,
                    "The anchor only occurs inside a longer identifier$places",
                )

                match.kind == MatchKind.FUZZY -> LinkOutcome(
                    LinkStatus.FUZZY,
                    match.line,
                    "Only an approximate match of the anchor$places" +
                        if (search.gaveUp) "; the search stopped at its cost limit" else "",
                )

                match.ambiguous -> LinkOutcome(
                    LinkStatus.AMBIGUOUS,
                    match.line,
                    "The anchor matches ${match.candidates} lines and the line hint does not single one out; " +
                        "picked line ${match.line}. Use a longer anchor or a closer line hint",
                )

                else -> LinkOutcome(LinkStatus.OK, match.line, null)
            }
        }
    }

    private val isBroken get() = status == LinkStatus.UNRESOLVED || status == LinkStatus.FILE_NOT_FOUND

    /**
     * The outcome after the anchor had to be located again. A match found around an earlier guess
     * is no more certain than that guess, so doubts about it stay.
     */
    fun relocated(fresh: LinkOutcome): LinkOutcome =
        if (fresh.isBroken || isBroken || status == LinkStatus.OK) fresh else copy(line = fresh.line)

    /** What to tell the user who clicked [link]; null if it leads where it claims to. */
    fun clickNotice(link: JourneyLink): String? = when (status) {
        LinkStatus.OK -> null
        LinkStatus.AMBIGUOUS -> "Ambiguous link, this may not be the intended place. ${message.orEmpty()}"
        LinkStatus.FUZZY -> "Approximate match, this may not be the intended place. ${message.orEmpty()}"
        LinkStatus.UNRESOLVED -> {
            val target = if (link.line != null) "the line hint" else "no line hint given"
            "Unresolved link: opened at line ${line ?: link.line ?: 1} ($target), " +
                "which is not a verified location. ${message.orEmpty()}"
        }

        LinkStatus.FILE_NOT_FOUND -> "File not found: ${link.file}"
    }
}
