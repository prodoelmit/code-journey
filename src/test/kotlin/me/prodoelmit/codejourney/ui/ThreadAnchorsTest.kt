package me.prodoelmit.codejourney.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.SelectionKind
import javax.swing.text.Document

class ThreadAnchorsTest : BasePlatformTestCase() {
    private fun page(): Document {
        val pane = JourneyPane.create()
        com.intellij.openapi.util.Disposer.register(testRootDisposable, pane)
        pane.text = "<html><body><div id=\"cj-step-0\"><p>same words and same words</p>" +
            "<pre id=\"cj-code-0-0\">1  int a;\n2  int b;\n3  same words</pre>" +
            "<pre id=\"cj-diff-0-0\">@@ -1,1 +1,1 @@\n-old line\n+new line</pre>" +
            "<div id=\"cj-threads-0\"><p>only in the marker, same words</p></div></div></body></html>"
        return pane.document
    }

    private fun Document.found(selection: QuestionSelection): String? =
        ThreadAnchors.locate(this, 0, selection)?.let { getText(it.first, it.last - it.first + 1) }

    private fun prose(text: String, occurrence: Int? = null) =
        QuestionSelection(SelectionKind.PROSE, text, occurrence = occurrence)

    fun testRepeatedTextIsTakenByItsOccurrence() {
        val document = page()
        val all = document.getText(0, document.length)
        val first = ThreadAnchors.locate(document, 0, prose("same words"))!!
        val second = ThreadAnchors.locate(document, 0, prose("same words", 1))!!
        assertEquals(all.indexOf("same words"), first.first)
        assertEquals(all.indexOf("same words", first.first + 1), second.first)
        assertEquals(1, ThreadAnchors.occurrence(document, 0, prose("same words"), second.first))
    }

    fun testSeveralLinesOfCodeAndADiffAreFoundInTheirBlocks() {
        val document = page()
        val code = QuestionSelection(SelectionKind.CODE, "int a;\nint b;")
        assertEquals("int a;\n2  int b;", document.found(code))
        assertEquals("same words", document.found(QuestionSelection(SelectionKind.CODE, "same words")))
        assertTrue(ThreadAnchors.locate(document, 0, QuestionSelection(SelectionKind.CODE, "same words"))!!.first > 30)
        val diff = QuestionSelection(SelectionKind.DIFF, "-old line\n+new line", diff = 1)
        assertEquals("-old line\n+new line", document.found(diff))
    }

    fun testWhatIsNotThereIsNotFound() {
        val document = page()
        assertNull(document.found(prose("no such text")))
        assertNull(document.found(prose("only in the marker")))
        assertNull(document.found(prose("same words", 9)))
        assertNull(ThreadAnchors.locate(document, 3, prose("same words")))
    }
}
