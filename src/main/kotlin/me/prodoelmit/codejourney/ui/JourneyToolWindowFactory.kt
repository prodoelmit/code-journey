package me.prodoelmit.codejourney.ui

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import me.prodoelmit.codejourney.JourneyService

class JourneyToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val factory = ContentFactory.getInstance()
        val journey = factory.createContent(JourneyPanel(project, toolWindow.disposable), JOURNEY_TAB, false)
        val panel = QuestionsPanel(project, toolWindow.disposable)
        val questions = factory.createContent(panel, JourneyService.QUESTIONS_TAB, false)
        questions.preferredFocusableComponent = panel.input
        // Tabs are not closed by the user: the panels live as long as the tool window.
        journey.isCloseable = false
        questions.isCloseable = false
        toolWindow.contentManager.addContent(journey)
        toolWindow.contentManager.addContent(questions)
    }

    private companion object {
        const val JOURNEY_TAB = "Journey"
    }
}
