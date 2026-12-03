package me.prodoelmit.codejourney.ui

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.ui.PopupHandler
import com.intellij.ui.awt.RelativePoint
import me.prodoelmit.codejourney.questions.QuestionSelection
import java.awt.Point
import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.ExtendableHTMLViewFactory
import com.intellij.util.ui.JBUI
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.ShownQuestion
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionPrompt
import me.prodoelmit.codejourney.questions.QuestionStatus
import java.awt.BorderLayout
import java.awt.datatransfer.StringSelection
import javax.swing.JPanel
import javax.swing.event.HyperlinkEvent

/**
 * The questions asked about code in the editor, newest first, with their state and answers. They belong to no
 * journey, so this page is the same whichever journey is shown.
 */
class QuestionsPanel(private val project: Project, parent: Disposable) : JPanel(BorderLayout()), UiDataProvider {
    private val service = project.service<JourneyService>()
    internal val pane = JourneyPane.create {
        imageResolverFactory { JourneyImages(service::editorImage) }
        extensions(ExtendableHTMLViewFactory.Extensions.FIT_TO_WIDTH_IMAGES)
    }
    private val scrollPane = JBScrollPane(pane)
    private val page = JBPanelWithEmptyText(BorderLayout())

    /** The shown questions, newest first; the index of a question is its number in the page. */
    private var shown: List<ShownQuestion> = emptyList()

    init {
        Disposer.register(parent, pane)
        page.emptyText.text = "No questions from the editor yet"
        page.emptyText.appendLine("Select code, right-click and choose Ask About Selection")
        add(page, BorderLayout.CENTER)
        pane.isEditable = false
        pane.border = JBUI.Borders.empty(8)
        pane.addHyperlinkListener { event ->
            val href = event.description ?: return@addHyperlinkListener
            when (event.eventType) {
                HyperlinkEvent.EventType.ACTIVATED -> follow(href)
                HyperlinkEvent.EventType.ENTERED -> pane.toolTipText = tooltip(href)
                else -> pane.toolTipText = null
            }
        }
        PopupHandler.installPopupMenu(pane, "CodeJourney.PageMenu", "CodeJourneyQuestions")
        service.addListener(parent) { render() }
        render()
    }

    /** What a follow-up to the selected text would be about; null if none can be asked. */
    fun selection(): QuestionSelection? =
        PageSelection.ofQuestions(shown.map { it.question }, pane.document, pane.selectionStart, pane.selectionEnd)

    fun hasSelection(): Boolean = pane.selectionEnd > pane.selectionStart

    fun copySelection() = pane.copy()

    fun askAboutSelection() {
        // Taken now: the page may be rendered anew while the question is typed.
        val selection = selection() ?: return
        val end = pane.modelToView2D(pane.selectionEnd)?.bounds
        val popup = AskPopup(project) { text, intent -> service.submitEditor(selection, null, text, intent, selection.inReplyTo) }.popup
        if (end == null) popup.showInCenterOf(this) else popup.show(RelativePoint(pane, Point(end.x, end.y + end.height)))
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink[KEY] = this
    }

    companion object {
        val KEY: DataKey<QuestionsPanel> = DataKey.create("CodeJourney.QuestionsPanel")
    }

    private fun views() = shown.map { question ->
        val saved = question.question
        val parent = saved.parentId?.let { id -> shown.indexOfFirst { it.question.id == id } }
        val selected = saved.selection
        val location = selected.file?.let { file ->
            val first = question.target?.outcome?.line ?: selected.startLine
            file.substringAfterLast('/') + first?.let { ":$it" }.orEmpty()
        }
        QuestionView(
            step = 0,
            question = saved.question,
            selected = selected.text,
            answered = saved.status == QuestionStatus.ANSWERED,
            location = location,
            locationStatus = question.target?.outcome?.status,
            answer = question.answer?.let { stepView(it.step, it.links, it.blocks, it.style) },
            replyTitle = question.replyTitle,
            parent = parent?.takeIf { it >= 0 },
            request = saved.intent == QuestionIntent.REQUEST,
            touches = selected.touchesJourney?.let { id ->
                val title = service.entries.firstOrNull { it.id == id }?.title
                if (title == null) null else "touches \"$title\", step ${selected.touchesStep ?: 1}"
            },
        )
    }

    private fun render() {
        shown = service.editorQuestions.asReversed()
        if (shown.isEmpty()) {
            page.remove(scrollPane)
            page.revalidate()
            page.repaint()
            pane.text = ""
            return
        }
        val position = scrollPane.verticalScrollBar.value.takeIf { scrollPane.parent != null }
        pane.toolTipText = null
        pane.text = JourneyHtml.renderQuestions(views())
        if (position == null) pane.caretPosition = 0
        else javax.swing.SwingUtilities.invokeLater { scrollPane.verticalScrollBar.value = position }
        if (scrollPane.parent == null) page.add(scrollPane, BorderLayout.CENTER)
        page.revalidate()
        page.repaint()
    }

    private fun tooltip(href: String): String? = JourneyHtml.tooltip(href, emptyList(), views())

    private fun follow(href: String) {
        val target = JourneyHtml.parseHref(href)
        if (target != null) {
            val question = shown.getOrNull(target.index.takeIf { target.kind.perQuestion() } ?: target.step)
            val answer = question?.answer
            when (target.kind) {
                TargetKind.LINK -> answer?.links?.getOrNull(target.index)?.let { service.navigate(it, editor = true) }
                TargetKind.CODE -> answer?.blocks?.code?.getOrNull(target.index)?.let { service.navigate(it.target, editor = true) }
                TargetKind.DIFF -> answer?.blocks?.diffs?.getOrNull(target.index)?.let(service::openDiff)
                TargetKind.IMAGE -> answer?.blocks?.images?.getOrNull(target.index)?.let(service::openImage)
                TargetKind.QUESTION -> question?.target?.let { service.navigate(it, editor = true) }
                TargetKind.PROMPT -> question?.let { copyPrompt(it) }
                TargetKind.REPLY -> question?.question?.answerJourneyId?.let(service::select)
                TargetKind.TOUCHED -> question?.question?.selection?.touchesJourney?.let(service::select)
                TargetKind.PARENT -> Unit
            }
        } else if (JourneyHtml.isDeadReference(href)) {
            tooltip(href)?.let(service::warn)
        } else if (href.startsWith("http://", ignoreCase = true) || href.startsWith("https://", ignoreCase = true)) {
            BrowserUtil.browse(href)
        }
    }

    /** Targets of these kinds count questions in their index; the others number the answer's own targets. */
    private fun TargetKind.perQuestion() = this in setOf(
        TargetKind.QUESTION, TargetKind.PROMPT, TargetKind.REPLY, TargetKind.TOUCHED, TargetKind.PARENT,
    )

    private fun copyPrompt(question: ShownQuestion) {
        val prompt = QuestionPrompt.of(question.question, null, null)
        CopyPasteManager.getInstance().setContents(StringSelection(prompt))
        ToolWindowManager.getInstance(project)
            .notifyByBalloon(JourneyService.TOOL_WINDOW_ID, MessageType.INFO, "Question copied as a prompt")
    }
}
