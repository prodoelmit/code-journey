package me.prodoelmit.codejourney.questions

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import me.prodoelmit.codejourney.model.JourneyStep

/** Where in the page the user selected the text a question is about. */
@Serializable
enum class SelectionKind {
    @SerialName("prose") PROSE,
    @SerialName("code") CODE,
    @SerialName("diff") DIFF,

    /** Anything in an earlier question or its answer that is not a code excerpt or diff. */
    @SerialName("answer") ANSWER,
}

/**
 * The selected text and, in a code excerpt or inline diff, the place in the code it shows.
 *
 * @param file as the journey names it, so relative to the journey's root
 * @param startLine 1-based, as shown when the question was asked
 * @param anchor the first selected line that is not blank, as the code has it
 * @param diff 1-based position of the diff among those of its step
 * @param side `before` if only removed lines are selected, else `after`; the lines count on that side
 * @param inReplyTo the question in whose block the selection is
 */
@Serializable
data class QuestionSelection(
    val kind: SelectionKind,
    val text: String,
    val file: String? = null,
    @SerialName("start_line") val startLine: Int? = null,
    @SerialName("end_line") val endLine: Int? = null,
    val anchor: String? = null,
    val diff: Int? = null,
    val side: String? = null,
    @SerialName("in_reply_to") val inReplyTo: String? = null,
)

@Serializable
enum class QuestionStatus {
    @SerialName("pending") PENDING,
    @SerialName("answered") ANSWERED,
}

/**
 * A question the user asked about a step of a saved journey.
 *
 * @param step 1-based
 * @param askedAt milliseconds since the epoch
 * @param answer the answer shown under the question; null if pending or answered by a journey
 * @param answerJourneyId the journey that answers the question
 */
@Serializable
data class Question(
    val id: String,
    @SerialName("journey_id") val journeyId: String,
    val step: Int,
    val selection: QuestionSelection,
    val question: String,
    @SerialName("asked_at") val askedAt: Long,
    val status: QuestionStatus = QuestionStatus.PENDING,
    val answer: JourneyStep? = null,
    @SerialName("answered_at") val answeredAt: Long? = null,
    @SerialName("answer_journey_id") val answerJourneyId: String? = null,
)

/** A question cannot be asked or answered as requested; the message says why. */
class QuestionException(message: String) : Exception(message)
