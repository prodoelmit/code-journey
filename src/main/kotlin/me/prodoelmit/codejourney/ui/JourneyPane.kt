package me.prodoelmit.codejourney.ui

import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StyleSheetUtil

/** The tool window's HTML view: the platform's styles plus a gap under every code block. */
internal object JourneyPane {
    /** Unscaled bottom margin of a code block. */
    const val CODE_GAP = 8

    fun create(configure: JBHtmlPaneConfiguration.Builder.() -> Unit = {}): JBHtmlPane = JBHtmlPane(
        JBHtmlPaneStyleConfiguration.builder().build(),
        JBHtmlPaneConfiguration.builder()
            .apply(configure)
            // JBHtmlPane spaces only `<pre><code>`, which it wraps in `div.code-block`; the bare `<pre>`
            // of [StyledCode] gets no margin at all.
            .customStyleSheetProvider {
                StyleSheetUtil.loadStyleSheet("pre, div.code-block { margin-bottom: ${JBUI.scale(CODE_GAP)}px; }")
            }
            .build(),
    )
}
