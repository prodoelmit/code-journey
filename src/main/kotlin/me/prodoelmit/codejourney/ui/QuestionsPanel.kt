package me.prodoelmit.codejourney.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.ShownQuestion
import me.prodoelmit.codejourney.questions.ProposalState
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.questions.proposalState
import java.awt.BorderLayout
import java.awt.event.HierarchyEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/** What a thread is waiting for. */
internal enum class ThreadState { WAITING, PROPOSAL, ANSWERED }

/** One thread in the list: the message that started it, on one line. */
internal data class ThreadRow(val id: String, val text: String, val state: ThreadState)

private const val ROW_TEXT = 300

internal fun threadRow(thread: List<ShownQuestion>): ThreadRow {
    val messages = thread.map { it.question }
    val state = when {
        isWaiting(thread) -> ThreadState.WAITING
        messages.any { it.proposal && it.answer != null && proposalState(it, messages) == ProposalState.OPEN } ->
            ThreadState.PROPOSAL

        else -> ThreadState.ANSWERED
    }
    val head = messages.first()
    return ThreadRow(head.id, head.question.trim().replace(Regex("\\s+"), " ").take(ROW_TEXT), state)
}

/**
 * A field that asks a question about the project, above the list of all threads, the one with the newest message
 * first. A row shows the first message only; a click or Enter opens the thread's popup. Rendered only while
 * showing; what changed meanwhile is rendered when it is shown.
 */
class QuestionsPanel(private val project: Project, parent: Disposable) : JPanel(BorderLayout()) {
    private val service = project.service<JourneyService>()
    internal val input = JBTextField().apply { emptyText.text = "Ask about the project, Enter to send" }
    private val model = CollectionListModel<ThreadRow>()
    internal val list = JBList(model)
    internal val scrollPane = JBScrollPane(list)
    private var stale = false

    /** For tests, which have nothing showing. */
    internal var visible: () -> Boolean = { isShowing }
        set(value) {
            field = value
            renderIfStale()
        }

    init {
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.emptyText.text = "No questions yet"
        list.cellRenderer = RowRenderer()
        // A fixed size spares measuring every row, and a row is then as wide as the list, its text cut off.
        list.fixedCellWidth = JBUI.scale(50)
        list.fixedCellHeight = JBUI.scale(26)
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(event)) return
                val index = list.locationToIndex(event.point)
                if (index >= 0 && list.getCellBounds(index, index)?.contains(event.point) == true) openSelected()
            }
        })
        val enter = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0)
        DumbAwareAction.create { openSelected() }.registerCustomShortcutSet(CustomShortcutSet(enter), list, parent)
        DumbAwareAction.create { send() }.registerCustomShortcutSet(CustomShortcutSet(enter), input, parent)
        val down = CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0))
        DumbAwareAction.create { enterList() }.registerCustomShortcutSet(down, input, parent)

        add(JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4)
            add(input, BorderLayout.CENTER)
        }, BorderLayout.NORTH)
        add(scrollPane, BorderLayout.CENTER)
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

    /** Asks what the input holds, as a question about the project. What cannot be sent comes back to the input. */
    internal fun send() {
        val typed = input.text
        val text = typed.trim()
        if (text.isEmpty()) return
        // Out of the input at once, so that Enter pressed again does not ask twice.
        input.text = ""
        val selection = QuestionSelection(SelectionKind.PROJECT, "")
        service.send({ service.askEditor(selection, text, intent = QuestionIntent.ASK) }) { question, problem ->
            if (question != null) return@send
            input.text = if (input.text.isBlank()) typed else "$typed ${input.text}"
            service.warn("Cannot ask: $problem")
        }
    }

    private fun enterList() {
        if (model.isEmpty) return
        if (list.selectedIndex < 0) list.selectedIndex = 0
        list.ensureIndexIsVisible(list.selectedIndex)
        list.requestFocusInWindow()
    }

    private fun openSelected() {
        val row = list.selectedValue ?: return
        ThreadPopup.open(project, row.id, headed = true).popup.showCenteredInCurrentWindow(project)
    }

    private fun renderIfStale() {
        if (!stale || !visible()) return
        stale = false
        render()
    }

    /** Keeps the selected thread selected, wherever it moves to, and the list scrolled where it is. */
    private fun render() {
        val rows = shownThreads(service.questions).sortedByDescending(::activity).map(::threadRow)
        if (rows == model.items) return
        val selected = list.selectedValue?.id
        val position = scrollPane.viewport.viewPosition
        model.replaceAll(rows)
        val index = rows.indexOfFirst { it.id == selected }
        if (index >= 0) list.selectedIndex = index
        scrollPane.validate()
        scrollPane.viewport.viewPosition = position
    }

    private class RowRenderer : ColoredListCellRenderer<ThreadRow>() {
        override fun customizeCellRenderer(
            list: JList<out ThreadRow>,
            value: ThreadRow,
            index: Int,
            selected: Boolean,
            hasFocus: Boolean,
        ) {
            icon = when (value.state) {
                ThreadState.WAITING -> AllIcons.Vcs.History
                ThreadState.PROPOSAL -> AllIcons.General.BalloonWarning
                ThreadState.ANSWERED -> AllIcons.General.InspectionsOK
            }
            toolTipText = when (value.state) {
                ThreadState.WAITING -> "Waiting for the agent"
                ThreadState.PROPOSAL -> "Proposal to approve"
                ThreadState.ANSWERED -> "Answered"
            }
            append(value.text)
        }
    }
}
