package me.prodoelmit.codejourney.questions

import me.prodoelmit.codejourney.model.JourneyStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuestionThreadsTest {
    private fun question(
        id: String,
        at: Long,
        parent: String? = null,
        thread: String? = null,
        inReplyTo: String? = null,
        answered: Boolean = false,
    ) = Question(
        id, "j-1-1", 1, QuestionSelection(SelectionKind.PROSE, "x", inReplyTo = inReplyTo), id, at,
        status = if (answered) QuestionStatus.ANSWERED else QuestionStatus.PENDING,
        answer = if (answered) JourneyStep("a") else null,
        parentId = parent, threadId = thread,
    )

    private fun ids(vararg questions: Question) =
        QuestionThread.of(questions.toList()).map { thread -> thread.id to thread.messages.map { it.id } }

    @Test
    fun aNestedTreeIsOneThreadOldestFirst() {
        assertEquals(
            listOf("a" to listOf("a", "b", "c", "d"), "e" to listOf("e")),
            ids(
                question("e", 9),
                question("c", 3, parent = "b", thread = "a"),
                question("a", 1),
                question("b", 2, parent = "a", thread = "a"),
                question("d", 4, parent = "a", thread = "a"),
            ),
        )
    }

    @Test
    fun aRecordThatNamesItsParentInTheSelectionOnlyIsGrouped() {
        assertEquals(listOf("a" to listOf("a", "b")), ids(question("a", 1), question("b", 2, inReplyTo = "a")))
    }

    @Test
    fun repliesOfAGoneRootStayTogether() {
        assertEquals(
            listOf("gone" to listOf("b", "c"), "d" to listOf("d")),
            ids(
                question("b", 2, parent = "gone", thread = "gone"),
                question("c", 3, parent = "b", thread = "gone"),
                question("d", 4, inReplyTo = "lost"),
            ),
        )
    }

    @Test
    fun aCycleIsOneThread() {
        assertEquals(
            listOf("a" to listOf("a", "b", "c")),
            ids(question("a", 1, parent = "b"), question("b", 2, parent = "a"), question("c", 3, parent = "b")),
        )
    }

    @Test
    fun aThreadWaitsWhileAnyMessageDoes() {
        val root = question("a", 1, answered = true)
        assertFalse(QuestionThread.of(listOf(root)).single().waiting)
        assertTrue(QuestionThread.of(listOf(root, question("b", 2, parent = "a"))).single().waiting)
    }
}
