package me.prodoelmit.codejourney.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.popup.IconButton
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.ui.ComponentUtil
import com.intellij.ui.InplaceButton
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.ShownQuestion
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionThread
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities

/** A thread not started yet: the place it is about and how its first message is saved. */
internal class NewThread(val place: String, val quote: String, val ask: suspend (String, QuestionIntent) -> Question)

/** What was typed into a popup and not sent: the text, the message it replies to and the quote of it. */
internal data class Draft(val text: String, val replyTarget: String?, val quote: String?)

/** The one open thread popup of a project, and what was typed but not sent; a message being sent is not in it. */
@Service(Service.Level.PROJECT)
internal class ThreadPopups {
    var current: ThreadPopup? = null
        private set

    /** By thread id; of a thread not started yet, by its place and quote. */
    val drafts = HashMap<String, Draft>()

    fun replace(popup: ThreadPopup) {
        current?.close()
        current = popup
    }

    fun closed(popup: ThreadPopup) {
        if (current === popup) current = null
    }
}

/**
 * A thread at the place it is about, with the input for the next message: the choice of what it is, "Ask"
 * (explain only) or "Request" (an action the agent is asked to carry out, such as marking a TODO). Enter sends,
 * Shift+Enter breaks the line, Escape or a click outside closes; unsent text is kept. A message being sent leaves
 * the input and comes back to it, with its quote, only if sending fails.
 *
 * @param anchor id of a message of the thread; null until [start] has been sent
 */
internal class ThreadPopup private constructor(
    private val project: Project,
    private var anchor: String?,
    private val start: NewThread?,
    /** Whether the thread has a heading with links to its place and journey, as when opened from the list. */
    private val headed: Boolean = false,
) {
    private val service = project.service<JourneyService>()
    private val popups = project.service<ThreadPopups>()
    private val disposable = Disposer.newDisposable("CodeJourney.Thread")
    /** A new thread's draft is kept by its place, then as any other by the thread, whichever message opened it. */
    private var draftKey: String = anchor?.let(::threadId) ?: start?.let { "${it.place}\n${it.quote}" }.orEmpty()

    val view = ThreadView(project, disposable) { message, quote ->
        replyTo(message.question.id, quote)
    }

    val input = JBTextArea(4, 40).apply {
        lineWrap = true
        wrapStyleWord = true
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "insert-break")
        text = popups.drafts[draftKey]?.text.orEmpty()
    }

    /** What the typed text is. */
    val intent = ComboBox(arrayOf(ASK, REQUEST)).apply {
        toolTipText = "Ask: the agent only explains. Request: the agent may carry out the action you ask for."
        addActionListener { updatePrompt() }
    }

    /** The message the next one replies to; null for the last of the thread. */
    private var replyTarget: String? = null

    /** The text the next message quotes, if any. */
    var quote: String? = null
        private set

    private var sending = false
    private var gone = false

    private val header = JBLabel().apply { border = JBUI.Borders.empty(2, 8) }
    private val quoteLabel = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }
    private val chip = JPanel(BorderLayout()).apply {
        add(quoteLabel, BorderLayout.CENTER)
        add(InplaceButton("Remove the quote", AllIcons.Actions.Close) { clearQuote() }, BorderLayout.EAST)
        border = JBUI.Borders.empty(2, 4)
        isVisible = false
    }
    private val status = JBLabel().apply {
        foreground = UIUtil.getErrorForeground()
        isVisible = false
    }

    private val content = object : JPanel(BorderLayout()), UiDataProvider {
        override fun uiDataSnapshot(sink: DataSink) {
            sink[ThreadView.KEY] = view
        }
    }

    val popup: JBPopup

    init {
        val composer = JPanel(BorderLayout()).apply {
            add(chip, BorderLayout.NORTH)
            add(JBScrollPane(input), BorderLayout.CENTER)
            add(JPanel(BorderLayout()).apply {
                add(intent, BorderLayout.WEST)
                add(status, BorderLayout.CENTER)
            }, BorderLayout.SOUTH)
        }
        content.add(header, BorderLayout.NORTH)
        content.add(view, BorderLayout.CENTER)
        content.add(composer, BorderLayout.SOUTH)
        content.preferredSize = JBUI.size(560, 420)
        view.isVisible = false
        header.text = start?.let { headerText(it.place, it.quote) }.orEmpty()
        updatePrompt()
        popups.drafts[draftKey]?.let { setTarget(it.replyTarget, it.quote) }

        popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(content, input)
            .setProject(project)
            .setTitle(if (anchor == null) "Ask About Selection" else "Thread")
            .setAdText("Enter to send, Shift+Enter for a new line")
            .setRequestFocus(true)
            .setFocusable(true)
            .setMovable(true)
            .setResizable(true)
            .setDimensionServiceKey(project, "CodeJourney.Thread", false)
            .setCancelButton(IconButton("Close", AllIcons.Actions.Close, AllIcons.Actions.CloseHovered))
            // Done by [closeOnOutsidePress] instead.
            .setCancelOnClickOutside(false)
            .setCancelOnOtherWindowOpen(false)
            .setCancelOnWindowDeactivation(false)
            .createPopup()
        Disposer.register(popup, disposable)
        Disposer.register(disposable) {
            if (input.text.isBlank()) popups.drafts.remove(draftKey)
            else popups.drafts[draftKey] = Draft(input.text, replyTarget, quote)
            popups.closed(this)
        }

        val enter = CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))
        DumbAwareAction.create { send() }.registerCustomShortcutSet(enter, input, disposable)
        ActionManager.getInstance().getAction("CodeJourney.AskAboutSelection")
            ?.let { it.registerCustomShortcutSet(it.shortcutSet, content, disposable) }
        service.addListener(disposable) { refresh() }
        closeOnOutsidePress()
        refresh()
    }

    /**
     * Not the platform's cancel on click outside: it also swallows the release and the click that follow, so a
     * click on another marker would only close this popup and not open that thread.
     */
    private fun closeOnOutsidePress() {
        val listener = AWTEventListener { event ->
            if (event !is MouseEvent || !content.isShowing) return@AWTEventListener
            val popupWindow = SwingUtilities.getWindowAncestor(content) ?: return@AWTEventListener
            val outside = isOutsidePress(
                event.id,
                ComponentUtil.getWindow(event.component),
                popupWindow,
                event.locationOnScreen,
                Rectangle(popup.content.locationOnScreen, popup.content.size),
                MenuSelectionManager.defaultManager().selectedPath.isNotEmpty(),
            )
            if (outside && popup.canClose()) popup.cancel()
        }
        Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.MOUSE_EVENT_MASK)
        Disposer.register(disposable) { Toolkit.getDefaultToolkit().removeAWTEventListener(listener) }
    }

    fun close() {
        popup.cancel()
        // A popup that was never shown has nothing to cancel.
        Disposer.dispose(popup)
    }

    /** Makes the next message a reply to the message [id], quoting [text] of it if not null. */
    fun replyTo(id: String, text: String?) {
        setTarget(id, text)
        input.requestFocusInWindow()
    }

    private fun setTarget(id: String?, text: String?) {
        replyTarget = id
        quote = text
        quoteLabel.text = text?.let { "Quote: \u00ab${shortened(it)}\u00bb" }.orEmpty()
        chip.isVisible = text != null
        content.revalidate()
    }

    private fun threadId(id: String): String =
        QuestionThread.of(service.questions.map { it.question })
            .firstOrNull { thread -> thread.messages.any { it.id == id } }?.id ?: id

    private fun clearQuote() = setTarget(null, null)

    fun send() {
        val text = input.text.trim()
        if (text.isEmpty() || sending || gone) return
        val chosen = if (intent.selectedItem == REQUEST) QuestionIntent.REQUEST else QuestionIntent.ASK
        val id = anchor
        val ask: suspend () -> Question = if (id == null) {
            val first = start ?: return
            suspend { first.ask(text, chosen) }
        } else {
            val to = replyTarget ?: view.messages.lastOrNull()?.question?.id ?: return
            val quoted = quote
            suspend { service.reply(to, text, chosen, quoted) }
        }
        val message = Draft(input.text, replyTarget, quote)
        sending = true
        status.isVisible = false
        // Out of the popup at once: closed and reopened meanwhile, it must not offer the message to be sent again.
        input.text = ""
        clearQuote()
        service.send(ask) { question, problem ->
            sending = false
            if (question == null) {
                giveBack(message, "$problem")
            } else if (anchor == null) {
                anchor = question.id
                draftKey = question.threadId ?: question.id
                if (!Disposer.isDisposed(disposable)) refresh()
            }
        }
    }

    /**
     * Puts the [message] that was not sent back as the draft: into the popup open for it now, this one or a later
     * one, else where the next one takes it from. What was typed since stays, after it.
     */
    private fun giveBack(message: Draft, problem: String) {
        val open = popups.current?.takeIf { it.draftKey == draftKey }
        if (open == null) {
            popups.drafts[draftKey] = message.followedBy(popups.drafts[draftKey])
            service.warn("Cannot ask \"${message.text.trim()}\": $problem")
            return
        }
        val draft = message.followedBy(Draft(open.input.text, open.replyTarget, open.quote))
        open.input.text = draft.text
        open.setTarget(draft.replyTarget, draft.quote)
        open.showStatus("Not sent: $problem")
    }

    /** One draft of two; the quote and what it replies to are those of [later], if it chose any. */
    private fun Draft.followedBy(later: Draft?): Draft {
        if (later == null) return this
        val joined = if (later.text.isBlank()) text else "$text\n${later.text}"
        return if (later.replyTarget == null) copy(text = joined) else later.copy(text = joined)
    }

    private fun refresh() {
        val id = anchor ?: return
        val thread: List<ShownQuestion>? =
            shownThreads(service.questions).firstOrNull { messages -> messages.any { it.question.id == id } }
        gone = thread == null
        if (thread == null) {
            showStatus("This thread is not in the history any more")
        } else {
            val head = thread.first()
            header.text = headerText(placeOf(head), head.question.selection.text)
            view.isVisible = true
            view.show(listOf(thread to if (headed) headingOf(thread, service.entries) else null))
        }
        content.revalidate()
    }

    private fun showStatus(text: String) {
        status.text = text
        status.toolTipText = text
        status.isVisible = true
    }

    private fun updatePrompt() {
        input.emptyText.text = when {
            intent.selectedItem == REQUEST -> "What should be done?"
            anchor != null -> "Your reply"
            else -> "Your question"
        }
    }

    private fun headerText(place: String, selected: String): String =
        if (selected.isBlank()) place else "$place \u2014 \u00ab${shortened(selected)}\u00bb"

    private fun shortened(text: String): String {
        val line = text.trim().replace(Regex("\\s+"), " ")
        return if (line.length <= QUOTE_WIDTH) line else line.take(QUOTE_WIDTH) + "\u2026"
    }

    companion object {
        private const val ASK = "Ask"
        private const val REQUEST = "Request"
        private const val QUOTE_WIDTH = 70

        /** A popup for a new thread; the caller shows it. */
        fun ask(project: Project, start: NewThread): ThreadPopup {
            val popups = project.service<ThreadPopups>()
            // Closed first, so that its draft is there for the new one.
            popups.current?.close()
            return ThreadPopup(project, null, start).also(popups::replace)
        }

        /** A popup for the thread of the message [id]; the caller shows it. */
        fun open(project: Project, id: String, headed: Boolean = false): ThreadPopup {
            val popups = project.service<ThreadPopups>()
            // Closed first, so that its draft is there for the new one.
            popups.current?.close()
            return ThreadPopup(project, id, null, headed).also(popups::replace)
        }
    }
}
