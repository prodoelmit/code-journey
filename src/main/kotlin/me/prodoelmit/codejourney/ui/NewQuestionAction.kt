package me.prodoelmit.codejourney.ui

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ToolWindowManager
import me.prodoelmit.codejourney.JourneyService

/** Opens the Questions tab with the cursor in the field for a new question. */
class NewQuestionAction : DumbAwareAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val window = ToolWindowManager.getInstance(project).getToolWindow(JourneyService.TOOL_WINDOW_ID) ?: return
        window.activate({
            val content = window.contentManager.contents
                .firstOrNull { it.displayName == JourneyService.QUESTIONS_TAB } ?: return@activate
            window.contentManager.setSelectedContent(content)
            val panel = content.component as? QuestionsPanel ?: return@activate
            IdeFocusManager.getInstance(project).requestFocus(panel.input, true)
        }, false, false)
    }
}
