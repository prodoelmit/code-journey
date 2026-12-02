package me.prodoelmit.codejourney

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.prodoelmit.codejourney.model.JourneyCode
import me.prodoelmit.codejourney.model.JourneyDiff
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionException
import me.prodoelmit.codejourney.questions.QuestionStatus
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.ui.AskPopup
import me.prodoelmit.codejourney.ui.JourneyPanel
import me.prodoelmit.codejourney.ui.PageSelection
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.util.concurrent.Callable
import javax.swing.event.HyperlinkEvent
import kotlin.io.path.exists
import kotlin.io.path.readLines

/** Questions from a selection of the rendered page to the answer under the step. */
class JourneyServiceQuestionsTest : BasePlatformTestCase() {
    private lateinit var directory: File
    private val scopes = mutableListOf<CoroutineScope>()
    private val service get() = project.service<JourneyService>()
    private lateinit var panel: JourneyPanel

    override fun setUp() {
        super.setUp()
        // The light project, its history and its feed outlive a test.
        FileUtil.delete(project.getProjectDataPath(JourneyService.HISTORY_DIRECTORY).toFile())
        service.feed!!.file.toFile().delete()
        directory = FileUtil.createTempDirectory("journey", null)
        File(directory, "sample.txt").writeText((1..30).joinToString("") { "row $it of the file\n" })
        panel = JourneyPanel(project, testRootDisposable)
    }

    override fun tearDown() {
        try {
            scopes.forEach { it.cancel() }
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

    private fun page(): String = panel.pane.document.let { it.getText(0, it.length) }

    private fun showSample(title: String = "Sample") {
        val steps = listOf(
            JourneyStep(
                "The first prose.",
                title = "Excerpt",
                links = listOf(JourneyLink("sample.txt", "row 2 of the file")),
                code = listOf(JourneyCode("sample.txt", "row 8 of the file", lines_after = 4)),
            ),
            JourneyStep(
                "The second prose.\n\n```text\nfenced words\n```",
                title = "Change",
                diffs = listOf(
                    JourneyDiff(
                        "a.txt", before_text = "keep\nold line\ntail\n", after_text = "keep\nnew line\nmore\ntail\n",
                        inline = true,
                    ),
                ),
            ),
        )
        await { service.show(title, steps, directory.path) }
        PlatformTestUtil.waitWithEventsDispatching("Not rendered", { "The second prose" in page() }, 30)
    }

    /** Selects from the start of [from] to the end of [to] and says what a question would be about. */
    private fun select(from: String, to: String = from): PageSelection? {
        val text = page()
        val start = text.indexOf(from)
        assertTrue("No $from in $text", start >= 0)
        val end = text.indexOf(to, start)
        assertTrue("No $to in $text", end >= 0)
        panel.pane.select(start, end + to.length)
        return panel.selection()
    }

    private fun ask(from: String, text: String): Question = await { service.ask(select(from)!!, text) }

    fun testSelectionInProseNamesTheStep() {
        showSample()
        val first = select("first prose")!!
        assertEquals(1, first.step)
        assertEquals(service.journey!!.id, first.journeyId)
        assertEquals(SelectionKind.PROSE, first.selection.kind)
        assertEquals("first prose", first.selection.text)
        assertNull(first.selection.file)
        assertEquals(2, select("second prose")!!.step)
        assertEquals(SelectionKind.PROSE, select("fenced words")!!.selection.kind)
    }

    fun testSelectionInAnExcerptNamesFileAndLines() {
        showSample()
        val one = select("9 of the")!!.selection
        assertEquals(SelectionKind.CODE, one.kind)
        assertEquals("sample.txt", one.file)
        assertEquals(9 to 9, one.startLine to one.endLine)
        assertEquals("9 of the", one.text)
        assertEquals("row 9 of the file", one.anchor)

        // Across lines, from the line number in front of the first one: the numbers are not part of the text.
        val several = select(" 9  row 9", "row 11")!!.selection
        assertEquals(9 to 11, several.startLine to several.endLine)
        assertEquals("row 9 of the file\nrow 10 of the file\nrow 11", several.text)

        val first = select("row 8")!!.selection
        assertEquals(8 to 8, first.startLine to first.endLine)
        val last = select("row 12 of the file")!!.selection
        assertEquals(12 to 12, last.startLine to last.endLine)
    }

    fun testSelectionInADiffNamesSideAndLines() {
        showSample()
        val added = select("new line", "more")!!.selection
        assertEquals(SelectionKind.DIFF, added.kind)
        assertEquals(listOf("a.txt", "after", "new line"), listOf(added.file, added.side, added.anchor))
        assertEquals(2 to 3, added.startLine to added.endLine)
        assertEquals(1, added.diff)

        val removed = select("old line")!!.selection
        assertEquals("before" to 2, removed.side to removed.startLine)
        assertEquals("old line", removed.anchor)

        val context = select("tail")!!.selection
        assertEquals("after" to 4, context.side to context.startLine)
    }

    fun testNothingToAskAbout() {
        assertNull(panel.selection())
        showSample()
        assertNull(panel.selection())
        assertNull(select("Sample"))
        // From the title into a step is about that step.
        assertEquals(1, select("Sample", "first prose")!!.step)
    }

    fun testAskedQuestionIsSavedAnnouncedAndShownPending() {
        showSample()
        val question = ask("row 9 of", "Why nine & <so>?")

        assertEquals(listOf(question), service.history.questions(service.journey!!.id!!))
        val line = service.feed!!.file.readLines().single()
        assertTrue(line, "\"question_id\":\"${question.id}\"" in line)
        assertFalse(line, "Why" in line || "row" in line)
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "Why nine & <so>?" in page() }, 30)
        val text = page()
        assertTrue(text, "pending" in text)
        // Under its step, before the next one.
        assertTrue(text, text.indexOf("Why nine") < text.indexOf("The second prose"))
        assertTrue(text, text.indexOf("Why nine") > text.indexOf("row 12 of the file"))
        assertEquals(9, service.journey!!.questions.single().target!!.outcome.line)
    }

    fun testAnswerRendersUnderTheQuestionWithItsLinks() {
        showSample()
        val question = ask("first prose", "Meaning?")
        val answer = JourneyStep(
            "It means [row twenty](link:1).",
            links = listOf(JourneyLink("sample.txt", "row 20 of the file", line = 1)),
            code = listOf(JourneyCode("sample.txt", "row 25 of the file", lines_after = 0)),
        )

        val (answered, report) = await { service.answer(question.id, answer) }

        assertEquals(QuestionStatus.ANSWERED, answered.status)
        assertEquals(20, report.links.single().line)
        assertEquals(25, report.code.single().first_line)
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "It means row twenty." in page() }, 30)
        val text = page()
        assertTrue(text, text.indexOf("Meaning?") < text.indexOf("It means"))
        assertTrue(text, text.indexOf("row 25 of the file") < text.indexOf("The second prose"))
        assertTrue(text, "answered" in text && "pending" !in text)
        // The answer's links are those of unit 2: the first after the two steps.
        assertEquals(20, service.journey!!.shownLinks(2)!!.single().outcome.line)
        assertTrue(panel.pane.text, "journey://link/2/0" in panel.pane.text)

        // A follow-up question from the answer, and from the code in it.
        val follow = select("It means")!!
        assertEquals(1, follow.step)
        assertEquals(SelectionKind.ANSWER to question.id, follow.selection.kind to follow.selection.inReplyTo)
        val code = select("25 of the")!!.selection
        assertEquals(SelectionKind.CODE, code.kind)
        assertEquals(25 to question.id, code.startLine to code.inReplyTo)

        val again = runCatching { await { service.answer(question.id, JourneyStep("again")) } }
        assertTrue(again.toString(), generateSequence(again.exceptionOrNull()) { it.cause }.any { it is QuestionException })
    }

    fun testRestoredJourneyKeepsItsQuestions() {
        showSample()
        val answered = ask("first prose", "Answered one?")
        ask("second prose", "Waiting one?")
        await { service.answer(answered.id, JourneyStep("The reply text.")) }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
        val restarted = JourneyService(project, scope)
        await(restarted.restore())

        val questions = restarted.journey!!.questions
        assertEquals(listOf("Answered one?", "Waiting one?"), questions.map { it.question.question })
        assertEquals("The reply text.", questions[0].answer!!.step.text)
        assertNull(questions[1].answer)
        // And in the view, after switching away and back.
        showSample("Other")
        assertFalse(page(), "Waiting one?" in page())
        await { service.reopen(restarted.journey!!.id!!) }
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "The reply text." in page() }, 30)
        assertTrue(page(), "Waiting one?" in page())
    }

    fun testAJourneyAnswersAQuestion() {
        showSample()
        val asked = service.journey!!.id!!
        val question = ask("first prose", "The whole flow?")

        val result = await { service.show("The flow", listOf(JourneyStep("flows")), null, question.id) }

        assertEquals(asked, service.journey!!.parent!!.id)
        PlatformTestUtil.waitWithEventsDispatching("No way back", { "Answers a question about Sample" in page() }, 30)
        await { service.reopen(asked) }
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "Answered by the journey The flow" in page() }, 30)
        assertEquals(result.journey_id, service.journey!!.questions.single().question.answerJourneyId)
    }

    fun testDeletingTheJourneyDropsItsQuestions() {
        showSample()
        val id = service.journey!!.id!!
        ask("first prose", "?")
        await(service.delete(id))
        assertTrue(service.history.allQuestions().isEmpty())
        assertTrue(service.feed!!.file.exists())
    }

    fun testCopyAsPromptPutsTheQuestionAndItsContextOnTheClipboard() {
        showSample()
        val question = ask("row 9 of", "Why nine?")
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "Why nine?" in page() }, 30)
        assertTrue(panel.pane.text, "journey://prompt/0/0" in panel.pane.text)

        panel.pane.fireHyperlinkUpdate(
            HyperlinkEvent(panel.pane, HyperlinkEvent.EventType.ACTIVATED, null, "journey://prompt/0/0"),
        )

        val prompt = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)!!
        for (part in listOf(question.id, question.journeyId!!, "step 1", "sample.txt:9", "row 9 of", "Why nine?")) {
            assertTrue("No $part in $prompt", part in prompt)
        }
    }

    fun testAskPopupIsBuilt() {
        val popup = AskPopup(project) { _, _ -> }
        assertTrue(popup.input.isEditable)
        assertEquals(listOf("Ask", "Request"), (0 until popup.intent.itemCount).map { popup.intent.getItemAt(it) })
        Disposer.dispose(popup.popup)
    }

    fun testActionIsRegisteredWithAFreeShortcut() {
        val manager = ActionManager.getInstance()
        val action = manager.getAction("CodeJourney.AskAboutSelection")
        assertNotNull(action)
        assertNotNull(manager.getAction("CodeJourney.PageMenu"))
        for (name in listOf("\$default", "Mac OS X 10.5+")) {
            val keymap = KeymapManager.getInstance().getKeymap(name)!!
            // The macOS keymap has the shortcut with its own modifiers.
            val shortcut = keymap.getShortcuts("CodeJourney.AskAboutSelection").single() as KeyboardShortcut
            assertEquals(name, listOf("CodeJourney.AskAboutSelection"), keymap.getActionIdList(shortcut))
        }
    }
}
