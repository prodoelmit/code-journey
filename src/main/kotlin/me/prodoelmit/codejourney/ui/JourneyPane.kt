package me.prodoelmit.codejourney.ui

import com.intellij.ui.ColorUtil
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StyleSheetUtil
import com.intellij.util.ui.UIUtil

/** The tool window's HTML view: the platform's styles plus a gap under every code block and ruled tables. */
internal object JourneyPane {
    /** Unscaled bottom margin of a code block. */
    const val CODE_GAP = 8

    fun create(configure: JBHtmlPaneConfiguration.Builder.() -> Unit = {}): JBHtmlPane = JBHtmlPane(
        JBHtmlPaneStyleConfiguration.builder().build(),
        JBHtmlPaneConfiguration.builder()
            .apply(configure)
            // JBHtmlPane spaces only `<pre><code>`, which it wraps in `div.code-block`; the bare `<pre>`
            // of [StyledCode] gets no margin at all.
            .customStyleSheetProvider { StyleSheetUtil.loadStyleSheet(styles()) }
            .build(),
    )

    /** Evaluated anew whenever the pane reloads its styles, so the colours follow the theme. */
    private fun styles(): String {
        val gap = JBUI.scale(CODE_GAP)
        val line = JBUI.scale(1)
        val vertical = JBUI.scale(4)
        val horizontal = JBUI.scale(8)
        // Mixed from the theme's own background and text: `Borders.color` all but vanishes on some dark themes.
        fun tint(share: Double) = ColorUtil.toHtmlColor(
            ColorUtil.mix(UIUtil.getPanelBackground(), UIUtil.getLabelForeground(), share),
        )
        return """
            pre, div.code-block { margin-bottom: ${gap}px; }
            table { margin-top: ${gap}px; margin-bottom: ${gap}px; border-spacing: 0; }
            th, td { padding: ${vertical}px ${horizontal}px; border-style: solid; border-width: 0 0 ${line}px 0;
                     border-color: ${tint(RULE_TINT)}; }
            th { text-align: left; font-weight: bold; background-color: ${tint(HEADER_TINT)}; }
            td.approve { border-width: ${line}px; border-color: ${tint(BUTTON_TINT)}; background-color: ${tint(HEADER_TINT)}; }
        """.trimIndent()
    }

    private const val RULE_TINT = 0.22
    private const val HEADER_TINT = 0.07
    private const val BUTTON_TINT = 0.45
}
