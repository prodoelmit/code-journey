package me.prodoelmit.codejourney.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomShortcutSet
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
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import me.prodoelmit.codejourney.questions.QuestionIntent
import java.awt.BorderLayout
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JPanel
import javax.swing.KeyStroke

/**
 * Asks the agent a question about the text selected in the Code Journey page or, in a code editor, the selected
 * text, else the caret line. The page's question belongs to its journey, the editor's to none.
 */
class AskAboutSelectionAction : DumbAwareAction() {
    // Reads the selection of a Swing component and of an editor, both of which belong to the EDT.
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val questions = e.getData(QuestionsPanel.KEY)
        if (questions != null) {
            e.presentation.isVisible = true
            e.presentation.isEnabled = questions.selection() != null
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
        val questions = e.getData(QuestionsPanel.KEY)
        if (questions != null) {
            questions.askAboutSelection()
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
        AskPopup(project) { text, intent -> service.submitEditor(question.selection, question.path, text, intent) }.popup
            .showInBestPositionFor(editor)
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
        val questions = e.getData(QuestionsPanel.KEY)
        val panel = e.getData(JourneyPanel.KEY)
        e.presentation.isVisible = panel != null || questions != null
        e.presentation.isEnabled = (questions?.hasSelection() ?: panel?.hasSelection()) == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val questions = e.getData(QuestionsPanel.KEY)
        if (questions != null) questions.copySelection() else e.getData(JourneyPanel.KEY)?.copySelection()
    }
}

/**
 * The small input for a question, with the choice of what it is: "Ask" (explain only) or "Request" (an action
 * the agent is asked to carry out, such as marking a TODO). Enter sends, Shift+Enter breaks the line, Escape gives up.
 */
internal class AskPopup(project: Project, onAsk: (String, QuestionIntent) -> Unit) {
    val input = JBTextArea(4, 40).apply {
        lineWrap = true
        wrapStyleWord = true
        emptyText.text = "Your question"
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "insert-break")
    }

    /** What the typed text is. */
    val intent = ComboBox(arrayOf(ASK, REQUEST)).apply {
        toolTipText = "Ask: the agent only explains. Request: the agent may carry out the action you ask for."
        addActionListener { input.emptyText.text = if (selectedItem == REQUEST) "What should be done?" else "Your question" }
    }

    private val content = JPanel(BorderLayout()).apply {
        add(intent, BorderLayout.NORTH)
        add(JBScrollPane(input), BorderLayout.CENTER)
    }

    val popup: JBPopup = JBPopupFactory.getInstance()
        .createComponentPopupBuilder(content, input)
        .setProject(project)
        .setTitle("Ask About Selection")
        .setAdText("Enter to send, Shift+Enter for a new line")
        .setRequestFocus(true)
        .setFocusable(true)
        .setMovable(true)
        .setResizable(true)
        // A click elsewhere, say to look something up, must not lose the typed question.
        .setCancelOnClickOutside(false)
        .setCancelOnOtherWindowOpen(false)
        .createPopup()

    init {
        val enter = CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))
        DumbAwareAction.create {
            val question = input.text.trim()
            if (question.isEmpty()) return@create
            val chosen = if (intent.selectedItem == REQUEST) QuestionIntent.REQUEST else QuestionIntent.ASK
            popup.closeOk(null)
            onAsk(question, chosen)
        }.registerCustomShortcutSet(enter, input, popup)
    }

    private companion object {
        const val ASK = "Ask"
        const val REQUEST = "Request"
    }
}
