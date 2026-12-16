package me.prodoelmit.codejourney.ui

import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Shape
import javax.swing.text.DefaultHighlighter
import javax.swing.text.JTextComponent
import javax.swing.text.Position
import javax.swing.text.View

/** Marks the text of a thread: waiting amber and dashed, answered in the link colour with a solid underline. */
internal class ThreadPainter(private val waiting: Boolean) : DefaultHighlighter.DefaultHighlightPainter(null) {
    override fun paintLayer(g: Graphics, offs0: Int, offs1: Int, bounds: Shape, c: JTextComponent, view: View): Shape? {
        val shape = view.modelToView(offs0, Position.Bias.Forward, offs1, Position.Bias.Backward, bounds) ?: return null
        val area = shape.bounds
        val color = if (waiting) WAITING else JBUI.CurrentTheme.Link.Foreground.ENABLED
        val graphics = g.create() as Graphics2D
        try {
            graphics.color = ColorUtil.withAlpha(color, TINT)
            graphics.fillRect(area.x, area.y, area.width, area.height)
            graphics.color = color
            if (waiting) {
                val dash = JBUI.scale(3).toFloat()
                graphics.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(dash, dash), 0f)
            }
            val y = area.y + area.height - 1
            graphics.drawLine(area.x, y, area.x + area.width, y)
        } finally {
            graphics.dispose()
        }
        return area
    }

    private companion object {
        val WAITING = JBColor(0xC4841D, 0xD9A343)
        const val TINT = 0.16
    }
}
