package me.prodoelmit.codejourney.ui

import me.prodoelmit.codejourney.questions.ProposalState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalHtmlTest {
    private fun page(vararg messages: QuestionView) =
        JourneyHtml.renderThreads(listOf(ThreadModel(messages.toList())), nonce = 7)

    private fun answered(state: ProposalState?) = QuestionView(
        "Fix?", "", answered = true, answer = StepView(null, "Nothing is written yet.", emptyList()),
        proposal = state?.let { ProposalView(it, listOf("a.cpp", "a<b>.h")) },
    )

    @Test
    fun onlyAnOpenProposalHasTheLink() {
        val open = page(answered(ProposalState.OPEN))
        assertTrue(open, "journey://approve/7/0" in open)
        assertTrue(open, "a.cpp, a&lt;b&gt;.h" in open)
        for (state in listOf(ProposalState.APPROVED, ProposalState.REPLACED, null)) {
            val html = page(answered(state))
            assertFalse(html, "journey://approve" in html)
        }
        assertTrue("<b>Approved</b>" in page(answered(ProposalState.APPROVED)))
        assertTrue("Replaced by a newer proposal" in page(answered(ProposalState.REPLACED)))
    }

    @Test
    fun anApprovalIsShownAsOneWithoutItsText() {
        val html = page(QuestionView("Approved. Apply", "", answered = false, request = true, approval = true))

        assertTrue(html, "<b>You</b> &middot; <b>Approved</b> &middot; <i>pending</i>" in html)
        assertFalse(html, "Request" in html)
        assertFalse(html, "Approved. Apply" in html)
    }
}
