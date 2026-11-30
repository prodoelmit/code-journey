package me.prodoelmit.codejourney.ui

import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import me.prodoelmit.codejourney.model.LinkStatus
import java.awt.Rectangle
import java.awt.Shape
import java.awt.image.BufferedImage
import javax.swing.text.View
import javax.swing.text.html.CSS

/** Lays the page out in the tool window's pane and measures the space under every code block. */
class CodeSpacingTest : BasePlatformTestCase() {
    private class Box(val view: View, val bounds: Rectangle) {
        val name: String get() = view.element.name
        val text: String
            get() = view.document.getText(view.startOffset, view.endOffset - view.startOffset).trim()
    }

    fun testEveryCodeBlockIsSeparatedFromWhatFollows() {
        val excerpt = CodeView("a.cpp", null, 1, 2, StyledCode.plain("excerpt\nexcerpt"), emptyList())
        val diff = DiffView("a.cpp", null, "r", emptyList(), StyledCode.diff("+a\n-b", DiffPalette("#113311", "#331111")))
        val link = LinkView("a.cpp", null, 1, LinkStatus.OK, null)
        // A fence naming a language becomes a bare <pre>; one without, or indented code, a boxed one.
        val blocks = listOf("```cpp\nfenced\n```", "```\nunnamed\n```", "<pre>raw</pre>")
        val followers = listOf("prose", "- list", "```cpp\nfenced\n```", "```\nunnamed\n```", "| table |\n|---|\n| 1 |")
        val prose = blocks.flatMap { block -> followers.map { "$block\n\n$it" } } +
            blocks.map { "- item\n\n  ${it.replace("\n", "\n  ")}\n\n  in the item" } +
            blocks.map { "- item\n\n  ${it.replace("\n", "\n  ")}\n\nafter the list" } +
            "> ```cpp\n> quoted\n> ```\n\nafter the quote"
        val steps = listOf(
            StepView("Prose", prose.joinToString("\n\nbetween\n\n"), emptyList()),
            // Excerpt before excerpt, diff and link list; each kind last before a heading.
            StepView(null, "```cpp\nbefore excerpt\n```", listOf(link), listOf(excerpt, excerpt), listOf(diff, diff)),
            StepView(null, "text", listOf(link), listOf(excerpt)),
            StepView(null, "text", listOf(link), diffs = listOf(diff)),
            StepView(null, "text", emptyList(), listOf(excerpt)),
            StepView(null, "text", emptyList(), diffs = listOf(diff.copy(hunks = diff.hunks))),
            StepView(null, "```cpp\nlast fence\n```", emptyList()),
            StepView(null, "```\nlast box\n```", emptyList()),
            StepView(null, "end", emptyList()),
        )

        val boxes = layOut(JourneyHtml.render("Title", steps))

        val code = boxes.filter { it.name == "pre" || it.view.attribute("class") == "code-block" }
            // The <pre> inside a box is spaced by the box.
            .filterNot { pre -> boxes.any { it.view === pre.view.parent && it.view.attribute("class") == "code-block" } }
        // 28 in the first step's prose, 9 in the steps after it, 2 last fences.
        assertEquals(39, code.size)
        val gap = JBUI.scale(JourneyPane.CODE_GAP)
        for (block in code) {
            val where = "${block.name} '${block.text}' at y=${block.bounds.y}"
            assertEquals(where, "${gap}px", block.view.attributes.getAttribute(CSS.Attribute.MARGIN_BOTTOM)?.toString())
            val lastLine = boxes.last { it.name == "p-implied" && it.view.isWithin(block.view) }
            val next = boxes.filter { it.view.startOffset == block.view.endOffset }.minOfOrNull { it.bounds.y }
            assertNotNull("Nothing follows $where", next)
            val space = next!! - (lastLine.bounds.y + lastLine.bounds.height)
            assertTrue("$space px under $where", space >= gap)
        }
    }

    /** Every view of the page in document order, parents first. */
    private fun layOut(html: String): List<Box> {
        val pane = JourneyPane.create()
        try {
            pane.text = html
            pane.setSize(WIDTH, 100_000)
            val height = pane.preferredSize.height
            pane.setSize(WIDTH, height)
            val graphics = BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB).createGraphics()
            pane.paint(graphics)
            graphics.dispose()
            val boxes = mutableListOf<Box>()
            fun walk(view: View, shape: Shape) {
                boxes += Box(view, shape.bounds)
                for (i in 0 until view.viewCount) view.getChildAllocation(i, shape)?.let { walk(view.getView(i), it) }
            }
            walk(pane.ui.getRootView(pane), Rectangle(0, 0, WIDTH, height))
            return boxes
        } finally {
            Disposer.dispose(pane)
        }
    }

    private fun View.attribute(name: String): String? {
        val attributes = element.attributes
        return attributes.attributeNames.asSequence().firstOrNull { it.toString() == name }
            ?.let { attributes.getAttribute(it).toString() }
    }

    private fun View.isWithin(ancestor: View): Boolean = generateSequence(this) { it.parent }.any { it === ancestor }

    private companion object {
        const val WIDTH = 500
    }
}
