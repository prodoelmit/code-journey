package me.prodoelmit.codejourney.questions

/** The question this one replies to; files of 0.7 may name it in the selection only. */
val Question.effectiveParent: String? get() = parentId ?: selection.inReplyTo

/** Whether a proposal can still be approved. */
enum class ProposalState { OPEN, APPROVED, REPLACED }

/**
 * The state of the proposal in the answer to [proposal], given the other messages of its thread: approved once a
 * message approves it, else replaced by a proposal answered later.
 */
fun proposalState(proposal: Question, thread: List<Question>): ProposalState {
    if (thread.any { it.approves == proposal.id }) return ProposalState.APPROVED
    val answeredAt = proposal.answeredAt ?: return ProposalState.OPEN
    val newer = thread.any { it.id != proposal.id && it.proposal && (it.answeredAt ?: Long.MIN_VALUE) > answeredAt }
    return if (newer) ProposalState.REPLACED else ProposalState.OPEN
}

/**
 * A view over the saved questions: a message is a question with its answer, a reply is a follow-up.
 *
 * @param id of the root question, which may be gone
 * @param messages oldest first; never empty
 */
data class QuestionThread(val id: String, val messages: List<Question>) {
    /** The first message: its selection is the place the thread is about. */
    val head: Question get() = messages.first()

    /** Whether any message still waits for its answer. */
    val waiting: Boolean get() = messages.any { it.status == QuestionStatus.PENDING }

    /** When something was last asked or answered. */
    val activity: Long get() = messages.maxOf { maxOf(it.askedAt, it.answeredAt ?: it.askedAt) }

    companion object {
        /** The threads of [questions], in the order their first messages were asked. */
        fun of(questions: List<Question>): List<QuestionThread> {
            val byId = questions.associateBy { it.id }
            return questions.groupBy { key(it, byId) }
                .map { (id, messages) -> QuestionThread(id, messages.sortedBy { it.askedAt }) }
                .sortedBy { it.head.askedAt }
        }

        private fun key(question: Question, byId: Map<String, Question>): String {
            val seen = LinkedHashSet<String>()
            var current = question
            while (seen.add(current.id)) {
                val parent = current.effectiveParent?.let(byId::get)
                    ?: return if (current.effectiveParent != null) current.threadId ?: current.id else current.id
                current = parent
            }
            // A cycle, which only an edited file could hold: any member names it, the same one for all.
            return seen.dropWhile { it != current.id }.min()
        }
    }
}
