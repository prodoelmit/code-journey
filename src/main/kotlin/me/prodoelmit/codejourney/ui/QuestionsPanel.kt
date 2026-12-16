package me.prodoelmit.codejourney.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBPanelWithEmptyText
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.ShownQuestion
import java.awt.BorderLayout
import java.awt.event.HierarchyEvent
import javax.swing.JPanel

/**
 * All threads, of every journey and of the editor, the one with the newest message first. A reply opens the
 * thread's popup. Rendered only while showing; what changed meanwhile is rendered when it is shown.
 */
class QuestionsPanel(private val project: Project, parent: Disposable) : JPanel(BorderLayout()) {
    private val service = project.service<JourneyService>()
    internal val view = ThreadView(project, parent, followBottom = false, ::reply)
    private val page = JBPanelWithEmptyText(BorderLayout())
    private var stale = false

    /** For tests, which have nothing showing. */
    internal var visible: () -> Boolean = { isShowing }
        set(value) {
            field = value
            renderIfStale()
        }

    init {
        page.emptyText.text = "No threads yet"
        page.emptyText.appendLine("Select text in a journey or code in the editor and choose Ask About Selection")
        add(page, BorderLayout.CENTER)
        service.addListener(parent) {
            stale = true
            renderIfStale()
        }
        addHierarchyListener {
            if (it.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) renderIfStale()
        }
        stale = true
        renderIfStale()
    }

    private fun renderIfStale() {
        if (!stale || !visible()) return
        stale = false
        render()
    }

    private fun reply(message: ShownQuestion, quote: String?, at: RelativePoint?) {
        val popup = ThreadPopup.open(project, message.question.id)
        // The Reply link quotes nothing: it keeps the quote of an unsent draft.
        if (quote != null || popup.quote == null) popup.replyTo(message.question.id, quote)
        if (at == null) popup.popup.showInCenterOf(this) else popup.popup.show(at)
    }

    private fun heading(thread: List<ShownQuestion>): ThreadHeading {
        val head = thread.first()
        val journey = head.question.journeyId != null
        val selection = head.question.selection
        return ThreadHeading(
            place = placeOf(head),
            openable = journey || head.target != null,
            journey = journey,
            waiting = isWaiting(thread),
            touches = selection.touchesJourney?.let { id ->
                val title = service.entries.firstOrNull { it.id == id }?.title
                if (title == null) null else "touches \"$title\", step ${selection.touchesStep ?: 1}"
            },
        )
    }

    private fun render() {
        val threads = shownThreads(service.questions).sortedByDescending(::activity)
        if (threads.isEmpty()) page.remove(view)
        view.show(threads.map { it to heading(it) })
        if (threads.isNotEmpty() && view.parent == null) page.add(view, BorderLayout.CENTER)
        page.revalidate()
        page.repaint()
    }
}
