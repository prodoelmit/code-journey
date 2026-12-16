package me.prodoelmit.codejourney

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.prodoelmit.codejourney.model.JourneyCode
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.QuestionStatus
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.ui.EditorQuestion
import me.prodoelmit.codejourney.ui.EditorThreadMarkers
import me.prodoelmit.codejourney.ui.ThreadView
import me.prodoelmit.codejourney.ui.headingOf
import me.prodoelmit.codejourney.ui.shownThreads
import java.io.File
import java.util.concurrent.Callable
import javax.swing.event.HyperlinkEvent

/** Questions asked about code in the editor: saved, shown in their threads, answered and kept across restarts. */
class JourneyServiceEditorQuestionsTest : BasePlatformTestCase() {
    private lateinit var directory: File
    private val scopes = mutableListOf<CoroutineScope>()
    private val service get() = project.service<JourneyService>()
    /** All threads on one page, headed as a popup opened from the list heads its own. */
    private lateinit var view: ThreadView

    override fun setUp() {
        super.setUp()
        FileUtil.delete(project.getProjectDataPath(JourneyService.HISTORY_DIRECTORY).toFile())
        service.feed.file.toFile().delete()
        directory = FileUtil.createTempDirectory("journey", null)
        File(directory, "sample.txt").writeText((1..30).joinToString("") { "row $it of the file\n" })
        view = ThreadView(project, testRootDisposable) { _, _ -> }
        service.addListener(testRootDisposable) {
            view.show(shownThreads(service.questions).map { it to headingOf(it, service.entries) })
        }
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

    private fun page(): String = view.pane.document.let { it.getText(0, it.length) }

    // Absolute, so that the sample file is found although it is not in the project.
    private fun selection(file: String = File(directory, "sample.txt").path, first: Int = 9, last: Int = 9) = QuestionSelection(
        SelectionKind.EDITOR, "row $first of the file", file, first, last, "row $first of the file", language = "Text",
    )

    private fun ask(text: String, first: Int = 9, path: String? = null): Question =
        await { service.askEditor(selection(first = first, last = first), text, path) }

    fun testAskedQuestionIsSavedAnnouncedAndListedPending() {
        val question = ask("Why nine & <so>?")

        assertEquals(listOf(question), service.history.editorQuestions())
        assertNull(question.journeyId)
        assertEquals(question, service.history.question(question.id))
        val line = service.feed.file.toFile().readLines().single()
        assertTrue(line, "\"kind\":\"editor\"" in line && "\"journey_id\":null" in line)
        assertTrue(line, "\"question_id\":\"${question.id}\"" in line)
        assertFalse(line, "Why" in line || "row" in line)
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "Why nine & <so>?" in page() }, 30)
        assertTrue(page(), "pending" in page() && ":9" in page() && "waiting" in page())
    }

    fun testAnswerIsShownUnderTheQuestionWithItsLinks() {
        val question = ask("Meaning?")
        val sample = File(directory, "sample.txt").path
        val answer = JourneyStep(
            "It means [row twenty](link:1).",
            links = listOf(JourneyLink(sample, "row 20 of the file", line = 1)),
            code = listOf(JourneyCode(sample, "row 25 of the file", lines_after = 0)),
        )

        val (answered, report) = await { service.answer(question.id, answer) }

        assertEquals(QuestionStatus.ANSWERED, answered.status)
        assertNull(answered.journeyId)
        assertNull(report.journey_id)
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "It means row twenty." in page() }, 30)
        assertTrue(page(), "answered" in page() && "pending" !in page())
        assertTrue(view.pane.text, "journey://link/0/0" in view.pane.text && "journey://code/0/0" in view.pane.text)
        // The answer's link opens like any other: the question's own answer, not a journey's.
        assertEquals(20, service.editorQuestions.single().answer!!.links.single().outcome.line)
        view.pane.fireHyperlinkUpdate(
            HyperlinkEvent(view.pane, HyperlinkEvent.EventType.ENTERED, null, "journey://link/0/0"),
        )
    }

    fun testQuestionsAreKeptAcrossARestart() {
        val answered = ask("Answered one?")
        ask("Waiting one?", first = 10)
        await { service.answer(answered.id, JourneyStep("The reply text.")) }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
        val restarted = JourneyService(project, scope)
        await(restarted.restore())
        PlatformTestUtil.waitWithEventsDispatching(
            "Not restored", { restarted.editorQuestions.size == 2 }, 30,
        )

        val questions = restarted.editorQuestions
        assertEquals(listOf("Answered one?", "Waiting one?"), questions.map { it.question.question })
        assertEquals("The reply text.", questions[0].answer!!.step.text)
        assertNull(questions[1].answer)
        assertEquals(listOf(null, null), questions.map { it.question.journeyId })
        assertEquals(10, questions[1].target!!.outcome.line)
    }

    fun testQuestionTouchingAJourneyStepSaysWhich() {
        val steps = listOf(
            JourneyStep("Prose.", code = listOf(JourneyCode("sample.txt", "row 8 of the file", lines_after = 4))),
            JourneyStep("Other.", links = listOf(JourneyLink("sample.txt", "row 20 of the file"))),
        )
        val shown = await { service.show("Sample", steps, directory.path) }
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { service.journey?.id == shown.journey_id }, 30)
        val path = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(directory, "sample.txt"))!!.path

        val inExcerpt = ask("In the excerpt?", first = 10, path = path)
        val inLink = ask("In the link?", first = 20, path = path)
        val elsewhere = ask("Elsewhere?", first = 28, path = path)

        assertEquals(shown.journey_id to 1, inExcerpt.selection.touchesJourney to inExcerpt.selection.touchesStep)
        assertEquals(shown.journey_id to 2, inLink.selection.touchesJourney to inLink.selection.touchesStep)
        assertNull(elsewhere.selection.touchesJourney)
        // Still standalone: the journey has no questions of its own.
        assertTrue(service.history.questions(shown.journey_id!!).isEmpty())
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "Elsewhere?" in page() }, 30)
        assertTrue(page(), "touches \"Sample\", step 1" in page() && "touches \"Sample\", step 2" in page())
    }

    fun testSelectionOfAnEditorIsTheSelectedTextElseTheCaretLine() {
        myFixture.configureByText("a.cpp", "int a;\n<selection>  int b;\nint c;</selection>\nint d;\n")
        val selected = EditorQuestion.of(project, myFixture.editor)!!
        assertEquals(SelectionKind.EDITOR, selected.selection.kind)
        assertEquals("  int b;\nint c;", selected.selection.text)
        assertEquals(2 to 3, selected.selection.startLine to selected.selection.endLine)
        assertEquals("int b;", selected.selection.anchor)
        assertTrue(selected.selection.file!!, selected.selection.file!!.endsWith("a.cpp"))
        assertTrue(selected.path, selected.path.endsWith("a.cpp"))
        assertNotNull(selected.selection.language)

        // A selection that ends at the start of a line does not include it.
        myFixture.configureByText("a.cpp", "int a;\n<selection>int b;\n</selection>int c;\n")
        assertEquals(2 to 2, EditorQuestion.of(project, myFixture.editor)!!.selection.let { it.startLine to it.endLine })

        myFixture.configureByText("a.cpp", "int a;\nint <caret>b;\n")
        assertTrue(EditorQuestion.canAsk(myFixture.editor))
        val line = EditorQuestion.of(project, myFixture.editor)!!.selection
        assertEquals(listOf("int b;", 2, 2), listOf(line.text, line.startLine, line.endLine))

        myFixture.configureByText("a.cpp", "int a;\n<caret>\nint c;\n")
        assertFalse(EditorQuestion.canAsk(myFixture.editor))
        assertNull(EditorQuestion.of(project, myFixture.editor))
    }

    fun testAnEditorThreadHasAGutterIconThatFollowsItsState() {
        val file = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(directory, "sample.txt"))!!
        VfsRootAccess.allowRootAccess(testRootDisposable, directory.path)
        myFixture.configureFromExistingVirtualFile(file)
        val markers = project.service<EditorThreadMarkers>()
        fun icons() = myFixture.editor.markupModel.allHighlighters.filter { it.gutterIconRenderer != null }
        fun tooltips() = icons().map { (it.gutterIconRenderer as GutterIconRenderer).tooltipText }

        val question = ask("Why nine?")
        PlatformTestUtil.waitWithEventsDispatching("No icon", { icons().isNotEmpty() }, 30)
        assertEquals(listOf("Thread: waiting for the agent"), tooltips())
        assertEquals(8, myFixture.editor.document.getLineNumber(icons().single().startOffset))

        await { service.answer(question.id, JourneyStep("Because.")) }
        PlatformTestUtil.waitWithEventsDispatching("Still waiting", { tooltips() == listOf("Thread: answered") }, 30)
        Disposer.dispose(markers)
        assertTrue(icons().isEmpty())
    }

    fun testActionIsInTheEditorContextMenu() {
        val manager = ActionManager.getInstance()
        assertNotNull(manager.getAction("CodeJourney.AskAboutSelection"))
        val menu = manager.getAction("EditorPopupMenu") as DefaultActionGroup
        val ids = menu.childActionsOrStubs.map { manager.getId(it) ?: (it as? com.intellij.openapi.actionSystem.ActionStubBase)?.id }
        assertTrue(ids.toString(), "CodeJourney.AskAboutSelection" in ids)
    }

    fun testSelectingInAnAnswerRepliesWithAQuote() {
        val question = ask("Why nine?")
        await { service.answer(question.id, JourneyStep("It is a pre-existing issue, out of scope.")) }
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "pre-existing" in page() }, 30)

        val text = "pre-existing issue"
        val start = page().indexOf(text)
        view.pane.select(start, start + text.length)
        val picked = view.quote()!!
        assertEquals(question.id, picked.inReplyTo)
        assertEquals(SelectionKind.ANSWER, picked.kind)
        assertEquals(text, picked.text)

        val follow = await { service.reply(picked.inReplyTo!!, "Mark a TODO", QuestionIntent.REQUEST, picked.text) }
        assertEquals(question.id, follow.parentId)
        assertEquals(question.id, follow.threadId)
        assertEquals(QuestionIntent.REQUEST, follow.intent)
        assertEquals(follow, service.history.question(follow.id))
        val line = service.feed.file.toFile().readLines().last()
        assertTrue(line, "\"parent_id\":\"${question.id}\"" in line && "\"thread_id\":\"${question.id}\"" in line)
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "Mark a TODO" in page() }, 30)
        view.pane.select(0, 0)
        assertNull(view.quote())
        // One thread, both messages in it.
        assertEquals(listOf(question.id, follow.id), shownThreads(service.editorQuestions).single().map { it.question.id })
    }

    fun testSelectionOutsideAnyQuestionAsksNothing() {
        ask("Why nine?")
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "Why nine?" in page() }, 30)
        view.pane.select(0, 2)
        assertNull(view.quote())
    }
}
