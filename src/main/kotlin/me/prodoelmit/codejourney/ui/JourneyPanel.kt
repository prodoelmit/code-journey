package me.prodoelmit.codejourney.ui

import com.intellij.ide.BrowserUtil
import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.ExtendableHTMLViewFactory
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.JBUI
import me.prodoelmit.codejourney.Journey
import me.prodoelmit.codejourney.JourneyService
import java.awt.BorderLayout
import java.awt.Image
import java.awt.image.BufferedImage
import java.net.URL
import java.util.Collections
import java.util.Dictionary
import java.util.Enumeration
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkEvent

/** One scrolling page with the project's current journey. */
class JourneyPanel(project: Project, parent: Disposable) : JBPanelWithEmptyText(BorderLayout()) {
    private val service = project.service<JourneyService>()
    private val pane = JBHtmlPane(
        JBHtmlPaneStyleConfiguration.builder().build(),
        JBHtmlPaneConfiguration.builder()
            .imageResolverFactory { JourneyImages(service) }
            .extensions(ExtendableHTMLViewFactory.Extensions.FIT_TO_WIDTH_IMAGES)
            .build(),
    )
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
        val bus = ApplicationManager.getApplication().messageBus.connect(parent)
        bus.subscribe(EditorColorsManager.TOPIC, EditorColorsListener { service.restyle() })
        bus.subscribe(LafManagerListener.TOPIC, LafManagerListener { service.restyle() })
        service.addListener(parent) { render(service.journey) }
        render(service.journey)
    }

    private fun render(journey: Journey?) {
        if (journey == null) return
        // Rendering the same journey again only updates marks and colours: keep the reading position.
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
        val blocks = journey.blocks[index]
        val style = journey.styles[index]
        StepView(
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

    private fun tooltip(href: String): String? = service.journey?.let { JourneyHtml.tooltip(href, views(it)) }

    private fun follow(href: String) {
        val target = JourneyHtml.parseHref(href)
        if (target != null) {
            val journey = service.journey ?: return
            val step = target.step
            val index = target.index
            when (target.kind) {
                TargetKind.LINK -> journey.links.getOrNull(step)?.getOrNull(index)?.let(service::navigate)
                TargetKind.CODE ->
                    journey.blocks.getOrNull(step)?.code?.getOrNull(index)?.let { service.navigate(it.target) }

                TargetKind.DIFF -> journey.blocks.getOrNull(step)?.diffs?.getOrNull(index)?.let(service::openDiff)
                TargetKind.IMAGE -> journey.blocks.getOrNull(step)?.images?.getOrNull(index)?.let(service::openImage)
            }
        } else if (JourneyHtml.isDeadReference(href)) {
            tooltip(href)?.let(service::warn)
        } else if (href.startsWith("http://", ignoreCase = true) || href.startsWith("https://", ignoreCase = true)) {
            BrowserUtil.browse(href)
        }
    }
}

/**
 * Hands the pane the preloaded images. Anything else gets a blank one: a null would make Swing
 * load the URL itself.
 */
internal class JourneyImages(private val service: JourneyService) : Dictionary<URL, Image>() {
    private val blank = ImageUtil.createImage(1, 1, BufferedImage.TYPE_INT_ARGB)

    // Keyed by the string: URL equality resolves host names.
    override fun get(key: Any?): Image = service.journey?.image(key.toString()) ?: blank

    override fun size(): Int = 0

    override fun isEmpty(): Boolean = false

    override fun keys(): Enumeration<URL> = Collections.emptyEnumeration()

    override fun elements(): Enumeration<Image> = Collections.emptyEnumeration()

    override fun put(key: URL?, value: Image?): Image? = null

    override fun remove(key: Any?): Image? = null
}
