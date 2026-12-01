package me.prodoelmit.codejourney.questions

import me.prodoelmit.codejourney.history.JourneyHistory
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Questions as the history keeps them. */
class QuestionStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var now = 1000L
    private val directory by lazy { folder.root.toPath() }

    private fun history() = JourneyHistory(directory) { now++ }

    private val steps = listOf(JourneyStep("one"), JourneyStep("two"))
    private val selection = QuestionSelection(
        SelectionKind.CODE, "x = 1", "a.cpp", 3, 4, "x = 1",
    )

    @Test
    fun questionsAndAnswersSurviveARestart() {
        val journey = history().add("J", steps, null)
        val first = history().ask(journey.id, 2, selection, "why?")
        val second = history().ask(journey.id, 1, QuestionSelection(SelectionKind.PROSE, "one"), "what?")

        assertEquals(listOf(first, second), history().questions(journey.id))
        assertEquals(QuestionStatus.PENDING, first.status)

        val answer = JourneyStep("because [here](link:1)", links = listOf(JourneyLink("a.cpp", "x = 1")))
        val answered = history().answer(first.id, answer)

        assertEquals(listOf(answered, second), history().questions(journey.id))
        assertEquals(answer, history().question(first.id)!!.answer)
        assertEquals(QuestionStatus.ANSWERED, history().question(first.id)!!.status)
        // The journeys themselves are unaffected.
        assertEquals(listOf("J"), history().snapshot().entries.map { it.title })
    }

    @Test
    fun aQuestionIsAnsweredOnce() {
        val history = history()
        val journey = history.add("J", steps, null)
        val question = history.ask(journey.id, 1, selection, "why?")
        history.answer(question.id, JourneyStep("first"))

        assertThrows(QuestionException::class.java) { history.answer(question.id, JourneyStep("second")) }
        assertThrows(QuestionException::class.java) { history.add("Reply", steps, null, question.id) }
        assertThrows(QuestionException::class.java) { history.answer("q-none", JourneyStep("x")) }
        assertEquals("first", history.question(question.id)!!.answer!!.text)
        assertEquals(1, history.snapshot().entries.size)
    }

    @Test
    fun aJourneyCanAnswerAQuestion() {
        val history = history()
        val journey = history.add("J", steps, null)
        val question = history.ask(journey.id, 1, selection, "why?")

        val reply = history.add("Reply", steps, null, question.id)

        assertEquals(question.id, history().get(reply.id)!!.replyTo)
        val saved = history().question(question.id)!!
        assertEquals(QuestionStatus.ANSWERED to reply.id, saved.status to saved.answerJourneyId)
    }

    @Test
    fun onlyAStepOfASavedJourneyCanBeAskedAbout() {
        val history = history()
        val journey = history.add("J", steps, null)
        assertThrows(QuestionException::class.java) { history.ask(journey.id, 3, selection, "?") }
        assertThrows(QuestionException::class.java) { history.ask("j-1-abc", 1, selection, "?") }
        assertThrows(QuestionException::class.java) { history.ask("../x", 1, selection, "?") }
    }

    @Test
    fun questionsGoWithTheirJourney() {
        val history = history()
        val deleted = history.add("Deleted", steps, null)
        history.ask(deleted.id, 1, selection, "?")
        history.delete(deleted.id)
        assertFalse(directory.resolve("${deleted.id}.questions.json").exists())

        val evicted = history.add("Evicted", steps, null)
        history.ask(evicted.id, 1, selection, "?")
        repeat(JourneyHistory.LIMIT) { history.add("J$it", steps, null) }
        assertFalse(directory.resolve("${evicted.id}.questions.json").exists())
        assertTrue(history.allQuestions().isEmpty())
    }

    @Test
    fun anUnreadableQuestionFileIsNotWrittenOver() {
        val history = history()
        val broken = history.add("Broken", steps, null)
        val fine = history.add("Fine", steps, null)
        val file = directory.resolve("${broken.id}.questions.json")
        file.writeText("{half")
        history.ask(fine.id, 1, selection, "?")

        assertThrows(IOException::class.java) { history.ask(broken.id, 1, selection, "?") }
        assertEquals("{half", file.readText())
        assertEquals(listOf(fine.id), history.allQuestions().map { it.journeyId })
    }
}
