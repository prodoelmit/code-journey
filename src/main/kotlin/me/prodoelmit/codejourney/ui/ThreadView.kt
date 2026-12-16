package me.prodoelmit.codejourney.ui

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.PopupHandler
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.ExtendableHTMLViewFactory
import com.intellij.util.ui.JBUI
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.ShownQuestion
import me.prodoelmit.codejourney.history.JourneySummary
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionPrompt
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.QuestionStatus
import me.prodoelmit.codejourney.questions.QuestionThread
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.questions.effectiveParent
import me.prodoelmit.codejourney.questions.proposalState
import java.awt.BorderLayout
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseEvent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkEvent
import kotlin.random.Random

/** The messages of each thread of [questions], oldest first; the threads in the order they were started. */
internal fun shownThreads(questions: List<ShownQuestion>): List<List<ShownQuestion>> {
    val byId = questions.associateBy { it.question.id }
    return QuestionThread.of(questions.map { it.question }).map { thread -> thread.messages.map { byId.getValue(it.id) } }
}

/** When something was last asked or answered in the thread. */
internal fun activity(thread: List<ShownQuestion>): Long = QuestionThread("", thread.map { it.question }).activity

internal fun isWaiting(thread: List<ShownQuestion>): Boolean = thread.any { it.question.status == QuestionStatus.PENDING }

/** Where a thread is about: its journey and step, else the file and line. */
internal fun placeOf(head: ShownQuestion): String {
    val question = head.question
    if (question.journeyId != null) return "${head.journeyTitle ?: "Journey"}, step ${question.step}"
    if (question.selection.kind == SelectionKind.PROJECT) return "Project"
    val file = question.selection.file ?: return "Editor"
    val line = head.target?.outcome?.line ?: question.selection.startLine
    return file.substringAfterLast('/') + line?.let { ":$it" }.orEmpty()
}

internal fun headingOf(thread: List<ShownQuestion>, entries: List<JourneySummary>): ThreadHeading {
    val head = thread.first()
    val journey = head.question.journeyId != null
    val selection = head.question.selection
    return ThreadHeading(
        place = placeOf(head),
        openable = journey || head.target != null,
        journey = journey,
        waiting = isWaiting(thread),
        touches = selection.touchesJourney?.let { id ->
            val title = entries.firstOrNull { it.id == id }?.title
            if (title == null) null else "touches \"$title\", step ${selection.touchesStep ?: 1}"
        },
    )
}

private const val RE_WIDTH = 60

internal fun messageViews(thread: List<ShownQuestion>): List<QuestionView> = thread.mapIndexed { index, shown ->
    val messages = thread.map { it.question }
    val question = shown.question
    val parent = question.effectiveParent
    val re = if (parent == null || parent == thread.getOrNull(index - 1)?.question?.id) null
    else thread.firstOrNull { it.question.id == parent }?.question?.question?.let {
        if (it.length <= RE_WIDTH) it else it.take(RE_WIDTH) + "\u2026"
    }
    QuestionView(
        question = question.question,
        selected = question.selection.text,
        answered = question.status == QuestionStatus.ANSWERED,
        answer = shown.answer?.let { stepView(it.step, it.links, it.blocks, it.style) },
        replyTitle = shown.replyTitle,
        re = re,
        request = question.intent == QuestionIntent.REQUEST,
        proposal = question.answer?.takeIf { question.proposal }?.let { answer ->
            ProposalView(proposalState(question, messages), answer.diffs.orEmpty().map { it.file }.distinct())
        },
        approval = question.approves != null,
    )
}

/**
 * Threads as one page: the content of a thread popup. Selecting text of a message and
 * [replyWithQuote] quotes it.
 *
 * The view stays at the newest message while it is scrolled there.
 *
 * @param onReply replies to a message, quoting the text if not null
 */
internal class ThreadView(
    private val project: Project,
    parent: Disposable,
    private val onReply: (ShownQuestion, String?) -> Unit,
) : JPanel(BorderLayout()), UiDataProvider {
    private val service = project.service<JourneyService>()
    val pane = JourneyPane.create {
        imageResolverFactory { JourneyImages(service::answerImage) }
        extensions(ExtendableHTMLViewFactory.Extensions.FIT_TO_WIDTH_IMAGES)
    }
    val scrollPane = JBScrollPane(pane)

    /** The messages of the page; the index of one is its number there. */
    var messages: List<ShownQuestion> = emptyList()
        private set
    private var threads: List<List<ShownQuestion>> = emptyList()
    private var views: List<QuestionView> = emptyList()
    private var html: String? = null

    /** Marks the Approve links of this view; an answer's markdown cannot know it. */
    private val nonce = Random.nextInt(1, Int.MAX_VALUE)

    init {
        Disposer.register(parent, pane)
        add(scrollPane, BorderLayout.CENTER)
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
        PopupHandler.installPopupMenu(pane, "CodeJourney.PageMenu", "CodeJourneyThread")
    }

    /** @param shown the messages of each thread with its heading */
    fun show(shown: List<Pair<List<ShownQuestion>, ThreadHeading?>>) {
        threads = shown.map { it.first }
        messages = threads.flatten()
        val models = shown.map { (thread, heading) -> ThreadModel(messageViews(thread), heading) }
        views = models.flatMap { it.messages }
        val rendered = JourneyHtml.renderThreads(models, nonce)
        // Setting the same page again would only lose the selection.
        if (rendered == html) return
        val bar = scrollPane.verticalScrollBar
        val first = html == null
        val atBottom = first || bar.value + bar.visibleAmount >= bar.maximum - JBUI.scale(4)
        val position = bar.value
        html = rendered
        pane.toolTipText = null
        pane.text = rendered
        SwingUtilities.invokeLater { bar.value = if (atBottom) bar.maximum else position }
    }

    /** What the selected text quotes; null if it is not text of a message. */
    fun quote(): QuestionSelection? =
        PageSelection.ofQuestions(messages.map { it.question }, pane.document, pane.selectionStart, pane.selectionEnd)

    fun hasSelection(): Boolean = pane.selectionEnd > pane.selectionStart

    fun copySelection() = pane.copy()

    fun replyWithQuote() {
        val quote = quote() ?: return
        val message = messages.firstOrNull { it.question.id == quote.inReplyTo } ?: return
        onReply(message, quote.text)
    }

    private fun tooltip(href: String): String? = JourneyHtml.tooltip(href, emptyList(), views)

    private fun follow(href: String) {
        val target = JourneyHtml.parseHref(href)
        if (target != null) {
            val perMessage = target.kind !in ANSWER_TARGETS
            val message = messages.getOrNull(if (perMessage) target.index else target.step) ?: return
            val answer = message.answer
            val question = message.question
            when (target.kind) {
                TargetKind.LINK -> answer?.links?.getOrNull(target.index)?.let { service.navigate(it, message) }
                TargetKind.CODE ->
                    answer?.blocks?.code?.getOrNull(target.index)?.let { service.navigate(it.target, message) }

                TargetKind.DIFF -> answer?.blocks?.diffs?.getOrNull(target.index)?.let(service::openDiff)
                TargetKind.IMAGE -> answer?.blocks?.images?.getOrNull(target.index)?.let(service::openImage)
                TargetKind.QUESTION -> message.target?.let { service.navigate(it, message) }
                TargetKind.PROMPT -> copyPrompt(message)
                TargetKind.REPLY -> openJourney(question.answerJourneyId)
                TargetKind.TOUCHED -> openJourney(question.selection.touchesJourney)
                TargetKind.JOURNEY -> openJourney(question.journeyId)
                TargetKind.RESPOND -> onReply(message, null)
                TargetKind.APPROVE -> if (target.step == nonce) approve(question.id)
                TargetKind.PARENT, TargetKind.THREAD -> Unit
            }
        } else if (JourneyHtml.isDeadReference(href)) {
            tooltip(href)?.let(service::warn)
        } else if (href.startsWith("http://", ignoreCase = true) || href.startsWith("https://", ignoreCase = true)) {
            BrowserUtil.browse(href)
        }
    }

    private fun approve(id: String) {
        service.send({ service.approve(id) }) { _, problem -> if (problem != null) service.warn(problem) }
    }

    private fun openJourney(id: String?) {
        if (id == null) return
        service.select(id)
        service.showJourneyTab()
    }

    private fun copyPrompt(message: ShownQuestion) {
        val thread = threads.firstOrNull { message in it }.orEmpty().map { it.question }
        val prompt = QuestionPrompt.of(message.question, message.journeyTitle, message.root, thread)
        CopyPasteManager.getInstance().setContents(StringSelection(prompt))
        ToolWindowManager.getInstance(project)
            .notifyByBalloon(JourneyService.TOOL_WINDOW_ID, MessageType.INFO, "Question copied as a prompt")
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink[KEY] = this
    }

    companion object {
        val KEY: DataKey<ThreadView> = DataKey.create("CodeJourney.ThreadView")

        /** Targets of these kinds are of an answer: the step of the target names the message. */
        private val ANSWER_TARGETS = setOf(TargetKind.LINK, TargetKind.CODE, TargetKind.DIFF, TargetKind.IMAGE)
    }
}
