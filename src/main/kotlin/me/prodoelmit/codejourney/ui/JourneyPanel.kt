package me.prodoelmit.codejourney.ui

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBHtmlPane
import com.intellij.util.ui.JBUI
import me.prodoelmit.codejourney.Journey
import me.prodoelmit.codejourney.JourneyService
import java.awt.BorderLayout
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkEvent

/** One scrolling page with the project's current journey. */
class JourneyPanel(project: Project, parent: Disposable) : JBPanelWithEmptyText(BorderLayout()) {
    private val service = project.service<JourneyService>()
    private val pane = JBHtmlPane()
    private val scrollPane = JBScrollPane(pane)
    private var rendered: Journey? = null

    init {
        Disposer.register(parent, pane)
        emptyText.text = "No journey yet"
        emptyText.appendLine("Ask an agent connected to the IDE's MCP server to show_journey")
        pane.isEditable = false
        pane.border = JBUI.Borders.empty(8)
        pane.addHyperlinkListener { event ->
            // URL is null for custom schemes, the description is the href as written.
            val href = event.description ?: return@addHyperlinkListener
            when (event.eventType) {
                HyperlinkEvent.EventType.ACTIVATED -> follow(href)
                HyperlinkEvent.EventType.ENTERED -> pane.toolTipText = tooltip(href)
                else -> pane.toolTipText = null
            }
        }
        service.addListener(parent) { render(service.journey) }
        render(service.journey)
    }

    private fun render(journey: Journey?) {
        if (journey == null) return
        // Rendering the same journey again only updates link marks: keep the reading position.
        val position = if (journey === rendered) scrollPane.verticalScrollBar.value else null
        rendered = journey
        pane.toolTipText = null
        pane.text = JourneyHtml.render(journey.title, views(journey))
        if (position == null) {
            pane.caretPosition = 0
        } else {
            SwingUtilities.invokeLater { scrollPane.verticalScrollBar.value = position }
        }
        if (scrollPane.parent == null) add(scrollPane, BorderLayout.CENTER)
        revalidate()
        repaint()
    }

    private fun views(journey: Journey): List<StepView> = journey.steps.mapIndexed { index, step ->
        val links = journey.links[index].map {
            val outcome = it.outcome
            LinkView(it.link.file, it.link.label, outcome.line, outcome.status, outcome.message)
        }
        StepView(step.title, step.text, links)
    }

    private fun tooltip(href: String): String? = service.journey?.let { JourneyHtml.tooltip(href, views(it)) }

    private fun follow(href: String) {
        val position = JourneyHtml.parseHref(href)
        if (position != null) {
            val (step, link) = position
            service.journey?.links?.getOrNull(step)?.getOrNull(link)?.let(service::navigate)
        } else if (JourneyHtml.isDeadReference(href)) {
            tooltip(href)?.let(service::warn)
        } else if (href.startsWith("http://", ignoreCase = true) || href.startsWith("https://", ignoreCase = true)) {
            BrowserUtil.browse(href)
        }
    }
}
