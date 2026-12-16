package me.prodoelmit.codejourney

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.prodoelmit.codejourney.model.JourneyDiff
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionPrompt
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.QuestionSubscriptions
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.ui.QuestionsPanel
import me.prodoelmit.codejourney.ui.ThreadPopup
import me.prodoelmit.codejourney.ui.ThreadState
import java.util.concurrent.Callable

/** The list of the Questions tab and the questions about the project typed above it, with no journey shown. */
class JourneyServiceQuestionListTest : BasePlatformTestCase() {
    private val service get() = project.service<JourneyService>()
    private lateinit var panel: QuestionsPanel
    private var scope: CoroutineScope? = null

    override fun setUp() {
        super.setUp()
        FileUtil.delete(project.getProjectDataPath(JourneyService.HISTORY_DIRECTORY).toFile())
        service.feed.file.toFile().delete()
        panel = QuestionsPanel(project, testRootDisposable).apply { visible = { true } }
        // The project and its service outlive a test; the history does not.
        await(service.loadQuestions())
        waitFor("Questions of an earlier test") { rows().isEmpty() }
    }

    override fun tearDown() {
        try {
            scope?.cancel()
        } finally {
            super.tearDown()
        }
    }

    private fun <T> await(action: suspend () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { runBlocking { action() } })
        return PlatformTestUtil.waitForFuture(future, 30_000L)
    }

    private fun await(job: Job) = PlatformTestUtil.waitWithEventsDispatching(
        "The job did not finish", { job.isCompleted }, 30,
    )

    private fun rows() = (0 until panel.list.model.size).map { panel.list.model.getElementAt(it) }

    private fun waitFor(message: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching(message, condition, 30)

    private fun type(text: String) {
        val before = rows().size
        panel.input.text = text
        panel.send()
        waitFor("Not listed") { rows().size == before + 1 }
    }

    private fun id(text: String) = service.questions.single { it.question.question == text }.question.id

    fun testATypedQuestionIsAboutTheProjectAndReachesTheFeed() {
        assertTrue(service.history.snapshot().entries.isEmpty())

        type("  Where is\n the entry point?  ")

        assertEquals("", panel.input.text)
        val question = service.questions.single().question
        assertNull(question.journeyId)
        assertNull(question.selection.file)
        assertEquals(SelectionKind.PROJECT, question.selection.kind)
        assertEquals("Where is the entry point?", rows().single().text)
        assertEquals(ThreadState.WAITING, rows().single().state)
        waitFor("Not announced") { service.feed.file.toFile().exists() && service.feed.file.toFile().readLines().size == 1 }
        val line = service.feed.file.toFile().readLines().single()
        // What the installed monitors and subscriptions look for.
        assertTrue(line, QuestionSubscriptions.pattern(QuestionSubscriptions.normalize(project.basePath!!)) in line)
        assertTrue(line, "\"v\":3" in line && "\"question_id\":\"${question.id}\"" in line)
        val prompt = QuestionPrompt.of(question, null, null)
        assertTrue(prompt, "about this project" in prompt && "Selected" !in prompt)
    }

    fun testBlankInputAsksNothing() {
        panel.input.text = "   "
        panel.send()
        assertEquals("   ", panel.input.text)
        assertTrue(service.history.allQuestions().isEmpty())
    }

    fun testOnlyFirstMessagesAreListedAndTheNewestActivityIsOnTop() {
        type("First?")
        type("Second?")
        assertEquals(listOf("Second?", "First?"), rows().map { it.text })

        await { service.answer(id("First?"), JourneyStep("The answer.")) }
        waitFor("Not updated") { rows().first().text == "First?" }
        await { service.reply(id("First?"), "A follow-up", QuestionIntent.ASK) }

        waitFor("Not waiting") { rows().first().state == ThreadState.WAITING }
        assertEquals(listOf("First?", "Second?"), rows().map { it.text })
    }

    fun testAnOpenProposalIsMarkedUntilItIsApproved() {
        type("Fix it?")
        val diffs = listOf(JourneyDiff("a.txt", before_text = "x", after_text = "y"))

        await { service.answer(id("Fix it?"), JourneyStep("Like so.", diffs = diffs), proposal = true) }
        waitFor("Not marked") { rows().single().state == ThreadState.PROPOSAL }

        await { service.approve(id("Fix it?")) }
        waitFor("Still marked") { rows().single().state == ThreadState.WAITING }
    }

    fun testAnAnswerKeepsTheSelectionAndTheScrollPosition() {
        for (number in 1..40) await { service.askEditor(projectSelection(), "Question $number?") }
        waitFor("Not listed") { rows().size == 40 }
        panel.scrollPane.setSize(300, 100)
        panel.scrollPane.doLayout()
        panel.scrollPane.viewport.doLayout()
        panel.list.selectedIndex = rows().indexOfFirst { it.text == "Question 20?" }
        panel.scrollPane.viewport.viewPosition = java.awt.Point(0, 100)

        await { service.answer(id("Question 3?"), JourneyStep("Here.")) }
        waitFor("Not moved") { rows().first().text == "Question 3?" }

        assertEquals("Question 20?", panel.list.selectedValue.text)
        assertEquals(100, panel.scrollPane.viewport.viewPosition.y)
        assertEquals(ThreadState.ANSWERED, rows().first().state)
    }

    fun testAThreadOpenedFromTheListHasItsMessagesAndTakesAReply() {
        type("Why?")
        await { service.answer(id("Why?"), JourneyStep("Because.")) }
        waitFor("Not answered") { rows().single().state == ThreadState.ANSWERED }

        val popup = ThreadPopup.open(project, rows().single().id, headed = true)
        val text = popup.view.pane.document.let { it.getText(0, it.length) }

        assertTrue(text, "Project" in text && "Why?" in text && "Because." in text)
        popup.input.text = "And then?"
        popup.send()
        waitFor("No reply") { service.questions.size == 2 }
        assertEquals(1, rows().size)
        popup.close()
    }

    fun testAProjectQuestionSurvivesARestart() {
        type("Kept?")

        val own = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scope = it }
        val restarted = JourneyService(project, own)
        await(restarted.restore())
        waitFor("Not restored") { restarted.questions.size == 1 }

        assertEquals("Kept?", restarted.questions.single().question.question)
        assertEquals(SelectionKind.PROJECT, restarted.questions.single().question.selection.kind)
    }

    private fun projectSelection() =
        QuestionSelection(SelectionKind.PROJECT, "")
}
