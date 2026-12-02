package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.Problem

/** A piece of the rendered page, in reading order. */
sealed interface Block {
    /**
     * @param text plain text
     * @param step 0-based, for the heading that starts a step
     */
    data class Heading(val level: Int, val text: String, val step: Int? = null) : Block

    /** @param html rendered, sanitized markdown */
    data class Prose(val html: String) : Block

    /**
     * A code excerpt under its clickable header.
     *
     * @param location file name and lines, shown beside a custom label
     * @param lines empty if there is nothing to show
     */
    data class Code(
        val href: String,
        val label: String,
        val location: String?,
        val firstLine: Int?,
        val lines: List<StyledLine>,
        val problems: List<Problem>,
    ) : Block

    /** The changed hunks of a diff under its clickable header. */
    data class DiffHunks(
        val href: String,
        val label: String,
        val lines: List<StyledLine>,
        val problems: List<Problem>,
    ) : Block

    /** The way back from a journey that answers a question. */
    data class Parent(val href: String, val title: String) : Block

    /** @param index 0-based among the journey's questions, @param answer what shows the answer */
    data class Question(
        val index: Int,
        val view: QuestionView,
        val answer: List<Block>,
        /** Follow-ups in its thread, shown nested under it. */
        val replies: List<Question> = emptyList(),
    ) : Block

    data class LinkList(val links: List<Item>, val diffs: List<DiffItem>) : Block {
        data class Item(val href: String, val link: LinkView)

        data class DiffItem(val href: String, val label: String, val problems: List<Problem>)
    }
}

data class LinkView(
    val file: String,
    val label: String?,
    val line: Int?,
    val status: LinkStatus,
    val message: String?,
)

data class CodeView(
    val file: String,
    val label: String?,
    val firstLine: Int?,
    val lastLine: Int?,
    val lines: List<StyledLine>,
    val problems: List<Problem>,
)

/** @param hunks null unless the diff is shown inline */
data class DiffView(
    val file: String,
    val label: String?,
    /** What is compared, e.g. `HEAD~1 → working tree`. */
    val revisions: String,
    val problems: List<Problem>,
    val hunks: List<StyledLine>? = null,
)

/**
 * @param url what the pane's image resolver knows the loaded image by; null if it was not loaded
 * @param openable whether there is a local file to open
 */
data class ImageView(val url: String?, val openable: Boolean, val problem: Problem?)

data class StepView(
    val title: String?,
    val text: String,
    val links: List<LinkView>,
    val code: List<CodeView> = emptyList(),
    val diffs: List<DiffView> = emptyList(),
    /** Parallel to [JourneyHtml.images] of [text]. */
    val images: List<ImageView> = emptyList(),
    /** Parallel to [JourneyHtml.fences] of [text]; a missing entry is shown plain. */
    val fences: List<List<StyledLine>> = emptyList(),
)

/**
 * @param step 0-based step the question is under
 * @param location file and lines of selected code
 * @param locationStatus how well that code was found; null if there is nothing to open
 * @param answer null if pending or answered by a journey
 * @param replyTitle title of the journey that answers the question
 * @param touches for an editor question, what journey step it lies in, as shown; null if it lies in none
 * @param parent 0-based position among the shown questions of the question this one follows up; null for a root
 * @param request whether the user asked for an action rather than an explanation
 */
data class QuestionView(
    val step: Int,
    val question: String,
    val selected: String,
    val answered: Boolean,
    val location: String? = null,
    val locationStatus: LinkStatus? = null,
    val answer: StepView? = null,
    val replyTitle: String? = null,
    val touches: String? = null,
    val parent: Int? = null,
    val request: Boolean = false,
)
