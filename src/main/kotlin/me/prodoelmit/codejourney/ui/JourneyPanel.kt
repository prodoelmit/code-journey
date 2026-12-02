package me.prodoelmit.codejourney.ui

import com.intellij.ide.BrowserUtil
import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.PopupHandler
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.ExtendableHTMLViewFactory
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.JBUI
import me.prodoelmit.codejourney.Journey
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.ResolvedLink
import me.prodoelmit.codejourney.ShownStep
import me.prodoelmit.codejourney.StepStyle
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionPrompt
import me.prodoelmit.codejourney.questions.QuestionStatus
import java.awt.BorderLayout
import java.awt.Image
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.net.URL
import java.util.Collections
import java.util.Dictionary
import java.util.Enumeration
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkEvent

/** The history picker above one scrolling page with the shown journey. */
class JourneyPanel(private val project: Project, parent: Disposable) : JPanel(BorderLayout()), UiDataProvider {
    private val service = project.service<JourneyService>()
    internal val pane = JourneyPane.create {
        imageResolverFactory { JourneyImages { service.journey?.image(it) } }
        extensions(ExtendableHTMLViewFactory.Extensions.FIT_TO_WIDTH_IMAGES)
    }
    private val scrollPane = JBScrollPane(pane)
    private val page = JBPanelWithEmptyText(BorderLayout())
    private var rendered: Journey? = null

    init {
        Disposer.register(parent, pane)
        page.emptyText.text = "No journey yet"
        page.emptyText.appendLine("Ask an agent connected to the IDE's MCP server to show_journey")
        val historyBar = HistoryBar(project, service)
        add(historyBar, BorderLayout.NORTH)
        add(page, BorderLayout.CENTER)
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
        val bus = ApplicationManager.getApplication().messageBus.connect(parent)
        bus.subscribe(EditorColorsManager.TOPIC, EditorColorsListener { service.restyle() })
        bus.subscribe(LafManagerListener.TOPIC, LafManagerListener { service.restyle() })
        PopupHandler.installPopupMenu(pane, MENU_ID, "CodeJourneyPage")
        service.addListener(parent) {
            historyBar.update()
            render(service.journey)
        }
        historyBar.update()
        render(service.journey)
        service.restore()
    }

    private fun render(journey: Journey?) {
        if (journey == null) {
            if (rendered == null) return
            rendered = null
            page.remove(scrollPane)
            page.revalidate()
            page.repaint()
            return
        }
        // Rendering the same journey again only updates marks and colours: keep the reading position.
        val position = if (journey === rendered) scrollPane.verticalScrollBar.value else null
        rendered = journey
        pane.toolTipText = null
        pane.text = JourneyHtml.render(journey.title, views(journey), questionViews(journey), journey.parent?.title)
        if (position == null) {
            pane.caretPosition = 0
        } else {
            SwingUtilities.invokeLater { scrollPane.verticalScrollBar.value = position }
        }
        if (scrollPane.parent == null) page.add(scrollPane, BorderLayout.CENTER)
        page.revalidate()
        page.repaint()
    }

    private fun views(journey: Journey): List<StepView> = journey.steps.mapIndexed { index, step ->
        view(step, journey.links[index], journey.blocks[index], journey.styles[index])
    }

    private fun questionViews(journey: Journey): List<QuestionView> = journey.questions.map { shown ->
        val parent = shown.question.parentId?.let { id -> journey.questions.indexOfFirst { it.question.id == id } }
        val question = shown.question
        val selected = question.selection
        val location = selected.file?.let { file ->
            val first = shown.target?.outcome?.line ?: selected.startLine
            file.substringAfterLast('/') + first?.let { ":$it" }.orEmpty()
        }
        QuestionView(
            step = question.step - 1,
            question = question.question,
            selected = selected.text,
            answered = question.status == QuestionStatus.ANSWERED,
            location = location,
            locationStatus = shown.target?.outcome?.status,
            answer = shown.answer?.let { view(it.step, it.links, it.blocks, it.style) },
            replyTitle = shown.replyTitle,
            parent = parent?.takeIf { it >= 0 },
            request = question.intent == QuestionIntent.REQUEST,
        )
    }

    private fun view(step: JourneyStep, resolved: List<ResolvedLink>, blocks: ShownStep, style: StepStyle): StepView =
        stepView(step, resolved, blocks, style)

    private fun tooltip(href: String): String? =
        service.journey?.let { JourneyHtml.tooltip(href, views(it), questionViews(it)) }

    private fun follow(href: String) {
        val target = JourneyHtml.parseHref(href)
        if (target != null) {
            val journey = service.journey ?: return
            val step = target.step
            val index = target.index
            val question = journey.questions.getOrNull(index)
            when (target.kind) {
                TargetKind.LINK -> journey.shownLinks(step)?.getOrNull(index)?.let(service::navigate)
                TargetKind.CODE ->
                    journey.shownBlocks(step)?.code?.getOrNull(index)?.let { service.navigate(it.target) }

                TargetKind.DIFF -> journey.shownBlocks(step)?.diffs?.getOrNull(index)?.let(service::openDiff)
                TargetKind.IMAGE -> journey.shownBlocks(step)?.images?.getOrNull(index)?.let(service::openImage)
                TargetKind.QUESTION -> question?.target?.let(service::navigate)
                TargetKind.PROMPT -> question?.let { copyPrompt(journey, it.question) }
                TargetKind.REPLY -> question?.question?.answerJourneyId?.let(service::select)
                TargetKind.PARENT -> journey.parent?.let { service.select(it.id) }
                TargetKind.TOUCHED -> Unit
            }
        } else if (JourneyHtml.isDeadReference(href)) {
            tooltip(href)?.let(service::warn)
        } else if (href.startsWith("http://", ignoreCase = true) || href.startsWith("https://", ignoreCase = true)) {
            BrowserUtil.browse(href)
        }
    }

    private fun copyPrompt(journey: Journey, question: Question) {
        val prompt = QuestionPrompt.of(question, journey.title, journey.root)
        CopyPasteManager.getInstance().setContents(StringSelection(prompt))
        ToolWindowManager.getInstance(project)
            .notifyByBalloon(JourneyService.TOOL_WINDOW_ID, MessageType.INFO, "Question copied as a prompt")
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink[KEY] = this
    }

    /** What a question about the selected text would be about; null if none can be asked. */
    fun selection(): PageSelection? {
        val journey = rendered ?: return null
        return PageSelection.of(journey, pane.document, pane.selectionStart, pane.selectionEnd)
    }

    fun hasSelection(): Boolean = pane.selectionEnd > pane.selectionStart

    fun copySelection() = pane.copy()

    fun askAboutSelection() {
        // Taken now: the page may be rendered anew while the question is typed.
        val selection = selection() ?: return
        val end = pane.modelToView2D(pane.selectionEnd)?.bounds
        val popup = AskPopup(project) { text, intent -> service.submit(selection, text, intent) }.popup
        if (end == null) popup.showInCenterOf(this)
        else popup.show(RelativePoint(pane, Point(end.x, end.y + end.height)))
    }

    companion object {
        val KEY: DataKey<JourneyPanel> = DataKey.create("CodeJourney.Panel")
        private const val MENU_ID = "CodeJourney.PageMenu"
    }
}

/** What the page shows of a step, or of an answer. */
internal fun stepView(step: JourneyStep, resolved: List<ResolvedLink>, blocks: ShownStep, style: StepStyle): StepView {
    val links = resolved.map {
        val outcome = it.outcome
        LinkView(it.link.file, it.link.label, outcome.line, outcome.status, outcome.message)
    }
    return StepView(
        title = step.title,
        text = step.text,
        links = links,
        code = blocks.code.mapIndexed { n, code ->
            CodeView(
                code.spec.file, code.spec.label, code.firstLine, code.lastLine, style.code[n], code.problems,
            )
        },
        diffs = blocks.diffs.mapIndexed { n, diff ->
            val styled = style.diffs[n]
            DiffView(
                diff.spec.file,
                diff.spec.label,
                "${diff.beforeTitle} → ${diff.afterTitle}",
                styled.problems,
                styled.hunks,
            )
        },
        images = blocks.images.map {
            val url = it.url.takeIf { _ -> it.loaded.image != null }
            ImageView(url, it.loaded.file != null, it.loaded.problem)
        },
        fences = style.fences,
    )
}

/**
 * Hands the pane the preloaded images. Anything else gets a blank one: a null would make Swing
 * load the URL itself.
 */
internal class JourneyImages(private val find: (String) -> Image?) : Dictionary<URL, Image>() {
    private val blank = ImageUtil.createImage(1, 1, BufferedImage.TYPE_INT_ARGB)

    // Keyed by the string: URL equality resolves host names.
    override fun get(key: Any?): Image = find(key.toString()) ?: blank

    override fun size(): Int = 0

    override fun isEmpty(): Boolean = false

    override fun keys(): Enumeration<URL> = Collections.emptyEnumeration()

    override fun elements(): Enumeration<Image> = Collections.emptyEnumeration()

    override fun put(key: URL?, value: Image?): Image? = null

    override fun remove(key: Any?): Image? = null
}
