package me.prodoelmit.codejourney.questions

import me.prodoelmit.codejourney.history.JourneyHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/** Files of earlier versions read as threads, and the cap on editor questions keeps threads whole. */
class QuestionThreadStorageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { folder.root.toPath().resolve("history") }

    private fun record(id: String, at: Long, extra: String = "", selection: String = "") =
        """{"id":"$id","step":0,"selection":{"kind":"editor","text":"x"$selection},"question":"$id","asked_at":$at$extra}"""

    private fun write(vararg records: String) {
        directory.createDirectories()
        directory.resolve("editor.questions.json").writeText("""{"questions":[${records.joinToString(",")}]}""")
    }

    @Test
    fun oldFilesLoadAsThreads() {
        write(
            record("a", 1),
            record("b", 2, ""","parent_id":"a","thread_id":"a""""),
            // 0.7 names the parent in the selection only.
            record("c", 3, selection = ""","in_reply_to":"b""""),
        )

        val questions = JourneyHistory(directory).editorQuestions()

        assertNull(questions[0].selection.occurrence)
        assertEquals(listOf("a" to listOf("a", "b", "c")), QuestionThread.of(questions).map { t -> t.id to t.messages.map { it.id } })
        // A reply to such a record names the thread of the first message.
        val reply = JourneyHistory(directory).askEditor(QuestionSelection(SelectionKind.ANSWER, "", inReplyTo = "c"), "d", "c")
        assertEquals("a", reply.threadId)
    }

    @Test
    fun theCapDropsWholeThreadsAnsweredFirstAndNotTheOneRepliedTo() {
        val answered = ""","status":"answered""""
        val records = mutableListOf(
            record("old", 1, answered),
            record("old-reply", 2, """$answered,"parent_id":"old","thread_id":"old""""),
            record("done", 3, answered),
            record("done-reply", 4, """$answered,"parent_id":"done","thread_id":"done""""),
        )
        for (n in 5..JourneyHistory.EDITOR_LIMIT) records += record("p$n", n.toLong())
        write(*records.toTypedArray())
        val history = JourneyHistory(directory)

        history.askEditor(QuestionSelection(SelectionKind.ANSWER, "", inReplyTo = "old"), "again", "old-reply")

        val ids = history.editorQuestions().map { it.id }
        assertEquals(JourneyHistory.EDITOR_LIMIT - 1, ids.size)
        assertEquals(listOf("old", "old-reply", "p5"), ids.take(3))
    }
}
