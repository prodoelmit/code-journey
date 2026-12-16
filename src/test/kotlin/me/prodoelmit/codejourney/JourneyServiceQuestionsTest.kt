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
import kotlinx.coroutines.CompletableDeferred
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
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.ui.NewThread
import me.prodoelmit.codejourney.ui.JourneyPanel
import me.prodoelmit.codejourney.ui.PageSelection
import me.prodoelmit.codejourney.ui.QuestionsPanel
import me.prodoelmit.codejourney.ui.ThreadPopup
import me.prodoelmit.codejourney.ui.ThreadPopups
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
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "waiting" in page() }, 30)
        val text = page()
        // A line of the thread under its step, not the question itself.
        assertFalse(text, "Why nine" in text)
        assertTrue(text, text.indexOf("waiting \u00b7 1") in text.indexOf("row 12 of the file")..text.indexOf("The second prose"))
        assertEquals(9, service.journey!!.questions.single().target!!.outcome.line)
        // And the quoted text is marked where it was selected.
        val mark = panel.marks.single()
        assertEquals("row 9 of", text.substring(mark.range.first, mark.range.last + 1))
        assertTrue(mark.waiting)
        assertEquals(1, panel.pane.highlighter.highlights.size)
    }

    fun testAnswerIsShownInTheThreadWithItsLinks() {
        showSample()
        val question = ask("first prose", "Meaning?")
        val popup = ThreadPopup.open(project, question.id)
        val answer = JourneyStep(
            "It means [row twenty](link:1).",
            links = listOf(JourneyLink("sample.txt", "row 20 of the file", line = 1)),
            code = listOf(JourneyCode("sample.txt", "row 25 of the file", lines_after = 0)),
        )

        val (answered, report) = await { service.answer(question.id, answer) }

        assertEquals(QuestionStatus.ANSWERED, answered.status)
        assertEquals(20, report.links.single().line)
        assertEquals(25, report.code.single().first_line)
        val thread = popup.view.pane
        fun shown() = thread.document.let { it.getText(0, it.length) }
        // The open popup follows.
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "It means row twenty." in shown() }, 30)
        assertTrue(shown(), shown().indexOf("Meaning?") < shown().indexOf("It means"))
        assertTrue(shown(), "answered" in shown() && "pending" !in shown())
        assertTrue(thread.text, "journey://link/0/0" in thread.text)
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "answered" in page() }, 30)
        assertFalse(page(), "It means" in page() || "Meaning?" in page())
        assertFalse(panel.marks.single().waiting)
        assertEquals(20, service.questions.single().answer!!.links.single().outcome.line)

        // A quote from the code of the answer goes without the line numbers.
        val from = shown().indexOf("25  row 25")
        thread.select(from, from + "25  row 25 of".length)
        assertEquals("row 25 of" to question.id, popup.view.quote()!!.let { it.text to it.inReplyTo })
        Disposer.dispose(popup.popup)

        val again = runCatching { await { service.answer(question.id, JourneyStep("again")) } }
        assertTrue(again.toString(), generateSequence(again.exceptionOrNull()) { it.cause }.any { it is QuestionException })
    }

    fun testRepliesWithAndWithoutAQuote() {
        showSample()
        val root = ask("first prose", "Meaning?")
        await { service.answer(root.id, JourneyStep("It means little.")) }

        val quoting = await { service.reply(root.id, "How little?", QuestionIntent.ASK, "means little") }
        val plain = await { service.reply(quoting.id, "And?", QuestionIntent.REQUEST) }

        assertEquals(listOf(root.id, root.id), listOf(quoting.parentId, quoting.threadId))
        assertEquals(SelectionKind.ANSWER to "means little", quoting.selection.kind to quoting.selection.text)
        assertEquals(listOf(quoting.id, root.id, ""), listOf(plain.parentId, plain.threadId, plain.selection.text))
        assertEquals(QuestionIntent.REQUEST, plain.intent)
        assertEquals(3, service.feed!!.file.readLines().size)
        // Still one thread and one line of it in the page.
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "waiting \u00b7 3" in page() }, 30)
        assertEquals(1, panel.marks.size)
    }

    fun testQuotingOnTheQuestionsTabAndAnswersOfAJourneyThatIsNotShown() {
        showSample()
        val question = ask("first prose", "Meaning?")
        val asked = service.journey!!.id
        showSample("Other")
        val popup = ThreadPopup.open(project, question.id, headed = true)
        val view = popup.view
        fun shown() = view.pane.document.let { it.getText(0, it.length) }

        await { service.answer(question.id, JourneyStep("It means little.")) }

        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "It means little." in shown() }, 30)
        assertTrue(shown(), "Sample, step 1" in shown())
        val from = shown().indexOf("means little")
        view.pane.select(from, from + "means little".length)
        val quote = view.quote()!!
        assertEquals(question.id to "means little", quote.inReplyTo to quote.text)
        val reply = await { service.reply(quote.inReplyTo!!, "Why?", QuestionIntent.ASK, quote.text) }
        assertEquals(asked, reply.journeyId)
        popup.close()
    }

    fun testTheSameTextTwiceIsMarkedWhereItWasSelected() {
        showSample()
        val text = page()
        val second = text.indexOf("row", text.indexOf("row 10"))
        val from = text.indexOf("of the file", second)
        panel.pane.select(from, from + "of the file".length)
        val selection = panel.selection()!!
        await { service.ask(selection, "Which one?") }
        PlatformTestUtil.waitWithEventsDispatching("Not marked", { panel.marks.isNotEmpty() }, 30)
        assertEquals(page().indexOf("of the file", page().indexOf("row 10")), panel.marks.single().range.first)
    }

    fun testNothingCanBeAskedOnTheLinesOfThreads() {
        showSample()
        ask("first prose", "Meaning?")
        PlatformTestUtil.waitWithEventsDispatching("Not shown", { "waiting" in page() }, 30)
        assertNull(select("waiting"))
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
        assertTrue(panel.marks.isEmpty())
        await { service.reopen(restarted.journey!!.id!!) }
        PlatformTestUtil.waitWithEventsDispatching("Not marked", { panel.marks.size == 2 }, 30)
        assertEquals(listOf(false, true), panel.marks.map { it.waiting })
    }

    fun testAJourneyAnswersAQuestion() {
        showSample()
        val asked = service.journey!!.id!!
        val question = ask("first prose", "The whole flow?")

        val result = await { service.show("The flow", listOf(JourneyStep("flows")), null, question.id) }

        assertEquals(asked, service.journey!!.parent!!.id)
        PlatformTestUtil.waitWithEventsDispatching("No way back", { "Answers a question about Sample" in page() }, 30)
        await { service.reopen(asked) }
        val popup = ThreadPopup.open(project, question.id)
        val thread = popup.view.pane.document
        assertTrue("Answered by the journey The flow" in thread.getText(0, thread.length))
        Disposer.dispose(popup.popup)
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
        val popup = ThreadPopup.open(project, question.id)
        val thread = popup.view.pane
        assertTrue(thread.text, "journey://prompt/0/0" in thread.text)

        thread.fireHyperlinkUpdate(
            HyperlinkEvent(thread, HyperlinkEvent.EventType.ACTIVATED, null, "journey://prompt/0/0"),
        )
        Disposer.dispose(popup.popup)

        val prompt = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)!!
        for (part in listOf(question.id, question.journeyId!!, "step 1", "sample.txt:9", "row 9 of", "Why nine?")) {
            assertTrue("No $part in $prompt", part in prompt)
        }
    }

    fun testThreadPopupSendsTheFirstMessageAndThenReplies() {
        showSample()
        val selection = select("first prose")!!
        val popup = ThreadPopup.ask(project, NewThread("Sample, step 1", "first prose") { text, intent ->
            service.ask(selection, text, intent)
        })
        assertEquals(listOf("Ask", "Request"), (0 until popup.intent.itemCount).map { popup.intent.getItemAt(it) })
        assertFalse(popup.view.isVisible)

        popup.input.text = "Meaning?"
        popup.send()
        PlatformTestUtil.waitWithEventsDispatching("Not sent", { popup.view.messages.size == 1 }, 30)
        assertTrue(popup.view.isVisible)
        val first = service.questions.single().question

        popup.replyTo(first.id, "Meaning")
        popup.input.text = "Of what?"
        popup.send()
        PlatformTestUtil.waitWithEventsDispatching("Not sent", { popup.view.messages.size == 2 }, 30)
        val reply = service.questions.last().question
        assertEquals(listOf(first.id, "Meaning"), listOf(reply.parentId, reply.selection.text))
        assertNull(popup.quote)

        // What was typed and not sent is there again.
        popup.input.text = "half a thought"
        val again = ThreadPopup.open(project, first.id)
        assertEquals("half a thought", again.input.text)
        await(service.delete(first.journeyId!!))
        assertFalse(again.view.messages.isNotEmpty() && service.questions.isNotEmpty())
        Disposer.dispose(popup.popup)
        Disposer.dispose(again.popup)
    }

    fun testDraftAndQuoteSurviveReopeningThroughAnotherMessageOfTheThread() {
        showSample()
        val root = ask("first prose", "Meaning?")
        val reply = await { service.reply(root.id, "And?", QuestionIntent.ASK) }
        val popup = ThreadPopup.open(project, root.id)
        popup.replyTo(root.id, "Meaning")
        popup.input.text = "half a thought"

        val again = ThreadPopup.open(project, reply.id)

        assertEquals("half a thought", again.input.text)
        assertEquals("Meaning", again.quote)
        Disposer.dispose(popup.popup)
        Disposer.dispose(again.popup)
    }

    fun testAskingAboutTheSamePlaceTwiceKeepsTheText() {
        showSample()
        val start = NewThread("Sample, step 1", "first prose") { _, _ -> error("not sent") }
        val popup = ThreadPopup.ask(project, start)
        popup.input.text = "half a thought"

        val again = ThreadPopup.ask(project, start)

        assertEquals("half a thought", again.input.text)
        Disposer.dispose(popup.popup)
        Disposer.dispose(again.popup)
    }

    fun testReopeningWhileSendingDoesNotOfferTheMessageAgain() {
        showSample()
        val root = ask("first prose", "Meaning?")
        val popup = ThreadPopup.open(project, root.id)
        popup.replyTo(root.id, "Meaning")
        popup.input.text = "Of what?"
        popup.send()

        // Nothing is dispatched in between, so the send is still under way.
        val again = ThreadPopup.open(project, root.id)

        assertEquals("" to null, again.input.text to again.quote)
        again.send()
        PlatformTestUtil.waitWithEventsDispatching("Not sent", { again.view.messages.size == 2 }, 30)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals("", again.input.text)
        assertEquals(listOf("Meaning?", "Of what?"), service.questions.map { it.question.question })
        Disposer.dispose(again.popup)
    }

    fun testWhatFailsToBeSentAfterClosingIsTheDraftAgain() {
        showSample()
        val root = ask("first prose", "Meaning?")
        val popup = ThreadPopup.open(project, root.id)
        popup.replyTo(root.id, "Meaning")
        popup.input.text = "Of what?"
        // Gone from the history behind the popup's back, so the reply cannot be saved.
        service.history.delete(root.journeyId!!)
        popup.send()
        popup.close()
        val drafts = project.service<ThreadPopups>().drafts
        assertNull(drafts[root.id])

        PlatformTestUtil.waitWithEventsDispatching("No draft", { root.id in drafts }, 30)

        val again = ThreadPopup.open(project, root.id)
        assertEquals("Of what?" to "Meaning", again.input.text to again.quote)
        Disposer.dispose(again.popup)
    }

    fun testWhatFailsToBeSentComesBackToThePopupReopenedMeanwhile() {
        showSample()
        val failure = CompletableDeferred<Unit>()
        val start = NewThread("Sample, step 1", "first prose") { _, _ ->
            failure.await()
            throw QuestionException("no room")
        }
        val popup = ThreadPopup.ask(project, start)
        popup.input.text = "Meaning?"
        popup.send()
        val again = ThreadPopup.ask(project, start)
        assertEquals("", again.input.text)
        again.input.text = "And more"

        failure.complete(Unit)

        PlatformTestUtil.waitWithEventsDispatching("Not back", { again.input.text == "Meaning?\nAnd more" }, 30)
        Disposer.dispose(again.popup)
        val last = ThreadPopup.ask(project, start)
        assertEquals("Meaning?\nAnd more", last.input.text)
        Disposer.dispose(last.popup)
    }

    fun testWhatFailsToBeSentComesBackToTheOpenPopup() {
        showSample()
        val failure = CompletableDeferred<Unit>()
        val popup = ThreadPopup.ask(project, NewThread("Sample, step 1", "first prose") { _, _ ->
            failure.await()
            throw QuestionException("no room")
        })
        popup.replyTo("any", "first")
        popup.input.text = "Meaning?"
        popup.send()
        assertEquals("" to null, popup.input.text to popup.quote)

        failure.complete(Unit)

        PlatformTestUtil.waitWithEventsDispatching("Not back", { popup.input.text == "Meaning?" }, 30)
        assertEquals("first", popup.quote)
        Disposer.dispose(popup.popup)
    }

    fun testHiddenQuestionsTabIsRenderedWhenShown() {
        showSample()
        val tab = QuestionsPanel(project, testRootDisposable)
        ask("first prose", "Meaning?")
        assertTrue(tab.list.model.size == 0)

        tab.visible = { true }

        assertEquals("Meaning?", tab.list.model.getElementAt(0).text)
    }

    fun testActionIsRegisteredWithAFreeShortcut() {
        val manager = ActionManager.getInstance()
        val action = manager.getAction("CodeJourney.AskAboutSelection")
        assertNotNull(action)
        assertNotNull(manager.getAction("CodeJourney.NewQuestion"))
        assertNotNull(manager.getAction("CodeJourney.PageMenu"))
        for (name in listOf("\$default", "Mac OS X 10.5+")) {
            val keymap = KeymapManager.getInstance().getKeymap(name)!!
            // The macOS keymap has the shortcuts with its own modifiers.
            for (id in listOf("CodeJourney.AskAboutSelection", "CodeJourney.NewQuestion")) {
                val shortcut = keymap.getShortcuts(id).single() as KeyboardShortcut
                assertEquals(name, listOf(id), keymap.getActionIdList(shortcut))
            }
        }
    }
}
