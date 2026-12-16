package me.prodoelmit.codejourney.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiDocumentManager
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.SelectionKind

/**
 * Asks the agent a question about the text selected in the Code Journey page or, in a code editor, the selected
 * text, else the caret line. The page's question belongs to its journey, the editor's to none.
 */
class AskAboutSelectionAction : DumbAwareAction() {
    // Reads the selection of a Swing component and of an editor, both of which belong to the EDT.
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val thread = e.getData(ThreadView.KEY)
        e.presentation.text = if (thread != null) "Reply with Quote" else "Ask About Selection"
        if (thread != null) {
            e.presentation.isVisible = true
            e.presentation.isEnabled = thread.quote() != null
            return
        }
        val panel = e.getData(JourneyPanel.KEY)
        if (panel != null) {
            e.presentation.isVisible = true
            e.presentation.isEnabled = panel.selection() != null
            return
        }
        val editor = e.getData(CommonDataKeys.EDITOR)
        val ready = e.project != null && editor != null && EditorQuestion.canAsk(editor)
        e.presentation.isVisible = e.project != null && editor != null
        e.presentation.isEnabled = ready
    }

    override fun actionPerformed(e: AnActionEvent) {
        val thread = e.getData(ThreadView.KEY)
        if (thread != null) {
            thread.replyWithQuote()
            return
        }
        val panel = e.getData(JourneyPanel.KEY)
        if (panel != null) {
            panel.askAboutSelection()
            return
        }
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        // Taken now: the selection may change while the question is typed.
        val question = EditorQuestion.of(project, editor) ?: return
        val service = project.service<JourneyService>()
        val selection = question.selection
        val lines = listOfNotNull(selection.startLine, selection.endLine).distinct().joinToString("-")
        val place = selection.file.orEmpty().substringAfterLast('/') + ":" + lines
        val start = NewThread(place, selection.text) { text, intent ->
            service.askEditor(selection, text, question.path, intent)
        }
        ThreadPopup.ask(project, start).popup.showInBestPositionFor(editor)
    }
}

/** What a question about text of a code editor is about. @param path of the file, as the file system names it */
internal class EditorQuestion(val selection: QuestionSelection, val path: String) {
    companion object {
        private const val MAX_ANCHOR = 500

        /** Whether there is something to ask about: a selection, else a caret line that is not blank. */
        fun canAsk(editor: Editor): Boolean {
            if (editor.virtualFile == null) return false
            if (editor.selectionModel.hasSelection()) return true
            val document = editor.document
            if (document.textLength == 0) return false
            val line = document.getLineNumber(editor.caretModel.offset)
            return !document.getText(TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))).isBlank()
        }

        /** The selected text, else the caret line; null if there is none or the editor shows no file. */
        fun of(project: Project, editor: Editor): EditorQuestion? {
            val file = editor.virtualFile ?: return null
            val document = editor.document
            val model = editor.selectionModel
            val range = if (model.hasSelection()) {
                TextRange(model.selectionStart, model.selectionEnd)
            } else {
                if (document.textLength == 0) return null
                val line = document.getLineNumber(editor.caretModel.offset)
                TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))
            }
            val text = document.getText(range)
            if (text.isBlank()) return null
            val first = document.getLineNumber(range.startOffset) + 1
            // A selection that ends at the start of a line does not include that line.
            val last = document.getLineNumber(maxOf(range.startOffset, range.endOffset - 1)) + 1
            val base = project.basePath
            val relative = base?.let { FileUtil.getRelativePath(it, file.path, '/') }?.takeIf { !it.startsWith("..") }
            val language = PsiDocumentManager.getInstance(project).getCachedPsiFile(document)?.language?.displayName
                ?: file.fileType.displayName
            val selection = QuestionSelection(
                kind = SelectionKind.EDITOR,
                text = if (text.length <= PageSelection.MAX_TEXT) text else text.take(PageSelection.MAX_TEXT) + "…",
                file = relative ?: file.path,
                startLine = first,
                endLine = last,
                anchor = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(MAX_ANCHOR),
                language = language,
            )
            return EditorQuestion(selection, file.path)
        }
    }
}

/** Copies the text selected in the Code Journey page. */
class CopySelectionAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val thread = e.getData(ThreadView.KEY)
        val panel = e.getData(JourneyPanel.KEY)
        e.presentation.isVisible = panel != null || thread != null
        e.presentation.isEnabled = (thread?.hasSelection() ?: panel?.hasSelection()) == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val thread = e.getData(ThreadView.KEY)
        if (thread != null) thread.copySelection() else e.getData(JourneyPanel.KEY)?.copySelection()
    }
}
