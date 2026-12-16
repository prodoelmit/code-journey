package me.prodoelmit.codejourney.history

import me.prodoelmit.codejourney.model.JourneyDiff
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.questions.ProposalState
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionException
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.QuestionStatus
import me.prodoelmit.codejourney.questions.QuestionThread
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.questions.proposalState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path

class ProposalTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val directory: Path get() = temporary.root.toPath().resolve("history")
    private var now = 1_000_000L
    private val history by lazy { JourneyHistory(directory) { ++now } }
    private val journey by lazy { history.add("Title", listOf(JourneyStep("prose")), null).id }

    private val answer = JourneyStep(
        "Nothing is written yet.",
        diffs = listOf(
            JourneyDiff("a.cpp", before_text = "a\n", after_text = "b\n"),
            JourneyDiff("a.h", before_text = "", after_text = "c\n"),
        ),
    )

    private fun ask(text: String, parent: String? = null): Question =
        history.ask(journey, 1, QuestionSelection(SelectionKind.PROSE, "prose", inReplyTo = parent), text, parent)

    private fun proposal(parent: String? = null): Question =
        history.answer(ask("Fix?", parent).id, answer, proposal = true)

    private fun state(id: String): ProposalState {
        val thread = QuestionThread.of(history.questions(journey))
            .first { thread -> thread.messages.any { it.id == id } }
        return proposalState(thread.messages.first { it.id == id }, thread.messages)
    }

    @Test
    fun whatIsNotAProposalStaysPending() {
        val question = ask("Fix?")
        val bad = listOf(
            null,
            listOf(JourneyDiff("a", base_ref = "HEAD")),
            listOf(JourneyDiff("a", before_text = "x", after_text = "y", head_ref = "HEAD")),
            listOf(JourneyDiff("a", before_text = "x")),
            listOf(JourneyDiff("a", after_text = "x")),
            listOf(JourneyDiff("a", before_text = "x", after_text = "x")),
            listOf(JourneyDiff(" ", before_text = "x", after_text = "y")),
            listOf(JourneyDiff("a", before_text = "x\u0000", after_text = "y")),
            listOf(JourneyDiff("a", before_text = "", after_text = "y".repeat(1024 * 1024 + 1))),
        )
        for (diffs in bad) {
            assertThrows(QuestionException::class.java) {
                history.answer(question.id, JourneyStep("x", diffs = diffs), proposal = true)
            }
        }
        assertEquals(QuestionStatus.PENDING, history.question(question.id)!!.status)
    }

    @Test
    fun approvingAddsOneRequestToTheThread() {
        val proposal = proposal()
        assertTrue(JourneyHistory(directory).question(proposal.id)!!.proposal)

        val (approval, created) = history.approve(proposal.id)

        assertTrue(created)
        assertEquals(
            listOf(proposal.id, proposal.id, proposal.id),
            listOf(approval.approves, approval.parentId, approval.threadId),
        )
        assertEquals(QuestionIntent.REQUEST to QuestionStatus.PENDING, approval.intent to approval.status)
        assertEquals(1, approval.step)
        assertTrue(approval.question, "a.cpp, a.h" in approval.question)
        assertEquals(ProposalState.APPROVED, state(proposal.id))

        val again = history.approve(proposal.id)
        assertFalse(again.created)
        assertEquals(approval, again.question)
        assertEquals(2, history.questions(journey).size)
    }

    @Test
    fun onlyTheNewestProposalOfAThreadCanBeApproved() {
        val first = proposal()
        assertEquals(ProposalState.OPEN, state(first.id))
        val second = proposal(first.id)

        assertEquals(ProposalState.REPLACED, state(first.id))
        assertEquals(ProposalState.OPEN, state(second.id))
        assertThrows(QuestionException::class.java) { history.approve(first.id) }
        assertEquals(2, history.questions(journey).size)
    }

    @Test
    fun anApprovedProposalStaysApprovedWhenANewerOneComes() {
        val first = proposal()
        history.approve(first.id)
        proposal(first.id)

        assertEquals(ProposalState.APPROVED, state(first.id))
    }

    @Test
    fun aProposalElsewhereDoesNotReplace() {
        val first = proposal()
        proposal()

        assertEquals(ProposalState.OPEN, state(first.id))
    }

    @Test
    fun onlyAnAnsweredProposalCanBeApproved() {
        val pending = ask("Fix?")
        assertThrows(QuestionException::class.java) { history.approve(pending.id) }
        history.answer(pending.id, answer)
        assertThrows(QuestionException::class.java) { history.approve(pending.id) }
        assertThrows(QuestionException::class.java) { history.approve("q-none") }
        assertNull(history.question(pending.id)!!.approves)
    }

    @Test
    fun aProposalOfAnEditorThreadIsApproved() {
        val question = history.askEditor(QuestionSelection(SelectionKind.EDITOR, "x", "a.cpp"), "Fix?")
        history.answer(question.id, answer, proposal = true)

        val approval = history.approve(question.id).question

        assertNull(approval.journeyId)
        assertEquals(listOf(question.id, approval.id), history.editorQuestions().map { it.id })
    }
}
