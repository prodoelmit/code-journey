package me.prodoelmit.codejourney

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import me.prodoelmit.codejourney.model.JourneyDiff
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionPrompt
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.ui.ThreadPopup
import java.util.concurrent.Callable
import javax.swing.event.HyperlinkEvent
import kotlin.io.path.readLines

/** From a proposal in a thread to the approval the agent hears of. */
class JourneyServiceApprovalTest : BasePlatformTestCase() {
    private val service get() = project.service<JourneyService>()

    override fun setUp() {
        super.setUp()
        FileUtil.delete(project.getProjectDataPath(JourneyService.HISTORY_DIRECTORY).toFile())
        service.feed.file.toFile().delete()
    }

    private fun <T> await(action: suspend () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { runBlocking { action() } })
        return PlatformTestUtil.waitForFuture(future, 30_000L)
    }

    private val answer = JourneyStep(
        "Nothing is written yet.",
        diffs = listOf(JourneyDiff("a.cpp", before_text = "old line\n", after_text = "new line\n")),
    )

    private fun proposal(): Question {
        val question = await {
            service.askEditor(QuestionSelection(SelectionKind.EDITOR, "x", "a.cpp", 1, 1, "x"), "Fix?")
        }
        return await { service.answer(question.id, answer, proposal = true) }.first
    }

    private fun feedLines() = service.feed.file.readLines()

    fun testApprovalIsOneFeedLineShapedLikeAMessage() {
        val proposal = proposal()
        // Every diff of a proposal is on the page, whether or not it asked to be inline.
        assertTrue(service.questions.single().answer!!.blocks.diffs.single().changes != null)
        val typed = await { service.reply(proposal.id, "Approved.", me.prodoelmit.codejourney.questions.QuestionIntent.REQUEST) }
        assertNull(typed.approves)

        val approval = await { service.approve(proposal.id) }
        assertEquals(approval.id, await { service.approve(proposal.id) }.id)

        val lines = feedLines()
        assertEquals(3, lines.size)
        val keys = Regex("\"(\\w+)\":")
        assertEquals(keys.findAll(lines[1]).map { it.value }.toList(), keys.findAll(lines[2]).map { it.value }.toList())
        assertTrue(lines[2], approval.id in lines[2] && "\"intent\":\"request\"" in lines[2])
    }

    fun testOnlyTheLinkOfTheViewApproves() {
        val proposal = proposal()
        val popup = ThreadPopup.open(project, proposal.id)
        val pane = popup.view.pane
        fun follow(href: String) =
            pane.fireHyperlinkUpdate(HyperlinkEvent(pane, HyperlinkEvent.EventType.ACTIVATED, null, href))
        val href = Regex("journey://approve/(\\d+)/0").find(pane.text)!!
        val nonce = href.groupValues[1].toInt()

        follow("journey://approve/${nonce + 1}/0")
        follow("journey://approve/0/0")
        follow(href.value)

        PlatformTestUtil.waitWithEventsDispatching("Not approved", { service.questions.size == 2 }, 30)
        assertEquals(proposal.id, service.questions.last().question.approves)
        assertEquals(2, feedLines().size)
        PlatformTestUtil.waitWithEventsDispatching(
            "Link stays", { "journey://approve" !in pane.text && "Approved" in pane.text }, 30,
        )
        Disposer.dispose(popup.popup)
    }

    fun testCopyAsPromptOfAnApprovalHasTheDiffs() {
        val proposal = proposal()
        val approval = await { service.approve(proposal.id) }

        val prompt = QuestionPrompt.of(approval, null, null, service.questions.map { it.question })

        for (part in listOf("clicked Approve", proposal.id, "a.cpp, before:", "old line", "new line", approval.id)) {
            assertTrue("No $part in $prompt", part in prompt)
        }
    }
}
