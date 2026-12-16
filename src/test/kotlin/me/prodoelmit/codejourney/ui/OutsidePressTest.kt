package me.prodoelmit.codejourney.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Component
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.JPanel

class OutsidePressTest {
    // Panels stand for windows: the tests are headless.
    private val frame = JPanel()
    private val popup = JPanel().also { frame.add(it) }
    private val menu = JPanel().also { popup.add(it) }

    private val inside = Point(150, 150)
    private val outside = Point(20, 20)

    private fun press(
        window: Component?,
        point: Point,
        event: Int = MouseEvent.MOUSE_PRESSED,
        menuOpen: Boolean = false,
    ) = isOutsidePress(event, window, popup, point, Rectangle(100, 100, 200, 200), menuOpen)

    @Test
    fun pressElsewhereIsOutside() {
        assertTrue(press(frame, outside))
        assertTrue(press(null, outside))
    }

    @Test
    fun pressOnThePopupIsNot() {
        assertFalse(press(popup, inside))
    }

    @Test
    fun pressInAChildWindowIsNotEvenBeyondThePopup() {
        assertFalse(press(menu, outside))
    }

    @Test
    fun pressWhileAMenuIsOpenOnlyClosesTheMenu() {
        assertFalse(press(frame, outside, menuOpen = true))
    }

    @Test
    fun otherMouseEventsDoNotCount() {
        assertFalse(press(frame, outside, event = MouseEvent.MOUSE_RELEASED))
        assertFalse(press(frame, outside, event = MouseEvent.MOUSE_MOVED))
    }
}
