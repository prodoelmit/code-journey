package me.prodoelmit.codejourney.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import java.awt.Color
import javax.swing.UIManager
import javax.swing.plaf.ColorUIResource
import javax.swing.text.StyleConstants
import kotlin.math.abs

/** Lays GFM tables out in the tool window's pane and checks what the pane actually draws. */
class TableRenderingTest : BasePlatformTestCase() {
    private val page = JourneyHtml.render(
        "Title",
        listOf(
            StepView(
                null,
                """
                |before
                |
                || plain | centre | right | left |
                ||---|:---:|---:|:---|
                || a much longer cell | b | c | d |
                |
                || next | table |
                ||---|---|
                || 1 | 2 |
                |
                |after
                """.trimMargin(),
                emptyList(),
            ),
        ),
    )

    fun testColumnsFollowTheAlignmentMarkersAndDefaultToLeft() {
        val cells = PageLayout.of(page, WIDTH).boxes.filter { it.name == "th" || it.name == "td" }.take(8)
        val left = StyleConstants.ALIGN_LEFT
        val expected = listOf(left, StyleConstants.ALIGN_CENTER, StyleConstants.ALIGN_RIGHT, left)

        assertEquals(expected + expected, cells.map { StyleConstants.getAlignment(it.view.attributes) })
    }

    fun testCellsArePaddedAndTouchEachOther() {
        val boxes = PageLayout.of(page, WIDTH).boxes
        val padding = JBUI.scale(8)
        for (row in boxes.filter { it.name == "tr" }) {
            val cells = boxes.filter { it.view.parent === row.view }
            // No spacing between cells, so that the rules and the header background are unbroken.
            cells.zipWithNext { a, b -> assertEquals(a.bounds.x + a.bounds.width, b.bounds.x) }
            for (cell in cells) {
                val content = boxes.first { it.view.parent === cell.view }
                assertTrue(cell.text, content.bounds.x >= cell.bounds.x + padding)
                assertTrue(cell.text, content.bounds.x + content.bounds.width <= cell.bounds.x + cell.bounds.width - padding)
                assertTrue(cell.text, content.bounds.y > cell.bounds.y)
            }
        }
    }

    fun testTablesAreOnlyAsWideAsTheirContentAndStandApart() {
        val boxes = PageLayout.of(page, WIDTH).boxes
        val cells = boxes.filter { it.name == "th" || it.name == "td" }
        val right = cells.maxOf { it.bounds.x + it.bounds.width }
        assertTrue("A table is stretched to $right", right < WIDTH / 2)

        val rows = boxes.filter { it.name == "tr" }.map { it.bounds }
        assertEquals(4, rows.size)
        val gap = JBUI.scale(JourneyPane.CODE_GAP)
        val text = boxes.filter { it.name == "p" }
        val before = text.first { it.text == "before" }.bounds
        val after = text.first { it.text == "after" }.bounds
        assertTrue(rows[0].y - (before.y + before.height) >= gap)
        assertTrue(rows[2].y - (rows[1].y + rows[1].height) >= 2 * gap)
        assertTrue(after.y - (rows[3].y + rows[3].height) >= gap)
    }

    fun testHeaderAndRowRulesAreVisibleInLightAndDarkColours() {
        assertHeaderAndRules(background = Color(0xF7F8FA), foreground = Color(0x1E1F22))
        assertHeaderAndRules(background = Color(0x2B2D30), foreground = Color(0xDFE1E5))
    }

    private fun assertHeaderAndRules(background: Color, foreground: Color) {
        val colors = mapOf("Panel.background" to background, "Label.foreground" to foreground)
        val old = colors.keys.associateWith { UIManager.get(it) }
        try {
            colors.forEach { (key, color) -> UIManager.put(key, ColorUIResource(color)) }
            val layout = PageLayout.of(page, WIDTH)
            val (header, body) = layout.boxes.filter { it.name == "tr" }.map { it.bounds }
            // Inside the padding of the first cell, where there is no text.
            val x = header.x + 2
            val headerFill = Color(layout.image.getRGB(x, header.y + 1))
            val bodyFill = Color(layout.image.getRGB(x, body.y + 1))
            val rule = Color(layout.image.getRGB(x, body.y + body.height - 1))

            assertTrue("header $headerFill on $bodyFill", distance(headerFill, bodyFill) >= 8)
            assertTrue("rule $rule on $bodyFill", distance(rule, bodyFill) >= 24)
            assertTrue("header follows the theme", distance(headerFill, background) < distance(headerFill, foreground))
        } finally {
            old.forEach { (key, value) -> UIManager.put(key, value) }
        }
    }

    private fun distance(a: Color, b: Color): Int =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    private companion object {
        const val WIDTH = 800
    }
}
