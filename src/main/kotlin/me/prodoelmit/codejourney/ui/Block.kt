package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.Problem
import me.prodoelmit.codejourney.questions.ProposalState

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

    /** The line of the page per thread of a step; its text and replies are in the thread's popup. */
    data class Threads(val step: Int, val items: List<ThreadMarker>) : Block

    /** What tells the threads of the Questions tab apart. */
    data class ThreadTitle(val index: Int, val heading: ThreadHeading) : Block

    /** @param index 0-based among the messages of the page, @param answer what shows the answer */
    data class Message(val index: Int, val view: QuestionView, val answer: List<Block>, val approveHref: String) : Block

    /** @param index of the last message of the thread */
    data class Reply(val index: Int) : Block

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

/** A thread as the line under its step tells of it. @param quote empty for none */
data class ThreadMarker(val quote: String, val waiting: Boolean, val messages: Int)

/**
 * The heading of a thread on the Questions tab.
 *
 * @param place of a journey thread its journey and step, else the file and line
 * @param openable whether [place] is a link
 * @param journey whether [place] leads to a journey, else to the code
 * @param touches for an editor thread, what journey step it lies in, as shown; null if it lies in none
 */
data class ThreadHeading(
    val place: String,
    val openable: Boolean,
    val journey: Boolean,
    val waiting: Boolean,
    val touches: String? = null,
)

/** A thread to show: its messages oldest first, under [heading] if it has one. */
data class ThreadModel(val messages: List<QuestionView>, val heading: ThreadHeading? = null)

/**
 * One message of a thread: the user's text and the agent's answer.
 *
 * @param selected the quoted text; empty for a reply that quotes nothing
 * @param answer null if pending or answered by a journey
 * @param replyTitle title of the journey that answers the question
 * @param re start of the question this one replies to, if that is not the message before it
 * @param request whether the user asked for an action rather than an explanation
 * @param proposal set if the diffs of the answer are offered for approval
 * @param approval whether the message is the user's approval of a proposal
 */
data class QuestionView(
    val question: String,
    val selected: String,
    val answered: Boolean,
    val answer: StepView? = null,
    val replyTitle: String? = null,
    val re: String? = null,
    val request: Boolean = false,
    val proposal: ProposalView? = null,
    val approval: Boolean = false,
)

/** @param files of the proposed diffs */
data class ProposalView(val state: ProposalState, val files: List<String>)
