package me.prodoelmit.codejourney.ui

import com.intellij.openapi.util.Disposer
import java.awt.Rectangle
import java.awt.Shape
import java.awt.image.BufferedImage
import javax.swing.text.View

/** A page laid out and painted by the tool window's pane. */
internal class PageLayout(val boxes: List<Box>, val image: BufferedImage) {
    class Box(val view: View, val bounds: Rectangle) {
        val name: String get() = view.element.name
        val text: String
            get() = view.document.getText(view.startOffset, view.endOffset - view.startOffset).trim()
    }

    companion object {
        /** [boxes] are every view of the page in document order, parents first. */
        fun of(html: String, width: Int): PageLayout {
            val pane = JourneyPane.create()
            try {
                pane.text = html
                pane.setSize(width, 100_000)
                val height = pane.preferredSize.height
                pane.setSize(width, height)
                val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
                val graphics = image.createGraphics()
                pane.paint(graphics)
                graphics.dispose()
                val boxes = mutableListOf<Box>()
                fun walk(view: View, shape: Shape) {
                    boxes += Box(view, shape.bounds)
                    for (i in 0 until view.viewCount) view.getChildAllocation(i, shape)?.let { walk(view.getView(i), it) }
                }
                walk(pane.ui.getRootView(pane), Rectangle(0, 0, width, height))
                return PageLayout(boxes, image)
            } finally {
                Disposer.dispose(pane)
            }
        }
    }
}
