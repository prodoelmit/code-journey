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

    /** Text of a file in the code editor; the question belongs to no journey. */
    @SerialName("editor") EDITOR,

    /** Nothing: typed in the Questions tab, about the project as a whole, with no file and no journey. */
    @SerialName("project") PROJECT,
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
 * @param language of the file, for an editor selection
 * @param touchesJourney for an editor selection that lies in a link or excerpt of the journey shown when it was made
 * @param touchesStep 1-based step of that journey
 * @param occurrence which match of [text] within its step the selection was, 0-based; null for the first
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
    val language: String? = null,
    @SerialName("touches_journey") val touchesJourney: String? = null,
    @SerialName("touches_step") val touchesStep: Int? = null,
    val occurrence: Int? = null,
)

@Serializable
enum class QuestionStatus {
    @SerialName("pending") PENDING,
    @SerialName("answered") ANSWERED,
}

/**
 * What the user wants of the agent: an explanation only, or an action.
 * A [REQUEST] typed in the IDE is the human's own instruction (say, "mark a TODO here"); the agent may carry it
 * out within its normal permissions and says what it did in the answer.
 */
@Serializable
enum class QuestionIntent {
    @SerialName("ask") ASK,
    @SerialName("request") REQUEST,
}

/**
 * A question the user asked about a step of a saved journey, or, with no [journeyId], about text in the editor.
 *
 * @param step 1-based; 0 without a journey
 * @param askedAt milliseconds since the epoch
 * @param answer the answer shown under the question; null if pending or answered by a journey
 * @param answerJourneyId the journey that answers the question
 * @param parentId the question in whose answer (or text) this follow-up was selected; null for a root question
 * @param threadId the root question of the thread; null for a root question
 * @param intent ask (explain only) or request (an action the user asks for)
 * @param proposal whether the diffs of [answer] are a change the agent offers to make, for the user to approve
 * @param approves the question whose proposal this message approves; only the Approve link sets it
 */
@Serializable
data class Question(
    val id: String,
    @SerialName("journey_id") val journeyId: String?,
    val step: Int,
    val selection: QuestionSelection,
    val question: String,
    @SerialName("asked_at") val askedAt: Long,
    val status: QuestionStatus = QuestionStatus.PENDING,
    val answer: JourneyStep? = null,
    @SerialName("answered_at") val answeredAt: Long? = null,
    @SerialName("answer_journey_id") val answerJourneyId: String? = null,
    @SerialName("parent_id") val parentId: String? = null,
    @SerialName("thread_id") val threadId: String? = null,
    val intent: QuestionIntent = QuestionIntent.ASK,
    val proposal: Boolean = false,
    val approves: String? = null,
)

/** A question cannot be asked or answered as requested; the message says why. */
class QuestionException(message: String) : Exception(message)
