package me.prodoelmit.codejourney.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.KeyStroke

/** Asks the agent a question about the text selected in the Code Journey page. */
class AskAboutSelectionAction : DumbAwareAction() {
    // Reads the selection of a Swing component.
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val panel = e.getData(JourneyPanel.KEY)
        e.presentation.isVisible = panel != null
        e.presentation.isEnabled = panel?.selection() != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.getData(JourneyPanel.KEY)?.askAboutSelection()
    }
}

/** Copies the text selected in the Code Journey page. */
class CopySelectionAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val panel = e.getData(JourneyPanel.KEY)
        e.presentation.isVisible = panel != null
        e.presentation.isEnabled = panel?.hasSelection() == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.getData(JourneyPanel.KEY)?.copySelection()
    }
}

/** The small input for a question. Enter asks, Shift+Enter breaks the line, Escape gives up. */
internal class AskPopup(project: Project, onAsk: (String) -> Unit) {
    val input = JBTextArea(4, 40).apply {
        lineWrap = true
        wrapStyleWord = true
        emptyText.text = "Your question"
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "insert-break")
    }

    val popup: JBPopup = JBPopupFactory.getInstance()
        .createComponentPopupBuilder(JBScrollPane(input), input)
        .setProject(project)
        .setTitle("Ask About Selection")
        .setAdText("Enter to ask, Shift+Enter for a new line")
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
            popup.closeOk(null)
            onAsk(question)
        }.registerCustomShortcutSet(enter, input, popup)
    }
}
