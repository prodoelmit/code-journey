package me.prodoelmit.codejourney.ui

import java.awt.Component
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities

/**
 * Whether a mouse event is a press outside a popup, as the platform tells it for popups it closes itself.
 *
 * @param window the window the event is in
 * @param popupWindow the window of the popup; its child windows (menus, lists, tooltips) belong to the popup
 * @param bounds where the content of the popup is on the screen
 * @param menuOpen a menu or a combo box list is open: the press only closes that
 */
internal fun isOutsidePress(
    event: Int,
    window: Component?,
    popupWindow: Component,
    point: Point,
    bounds: Rectangle,
    menuOpen: Boolean,
): Boolean {
    if (event != MouseEvent.MOUSE_PRESSED || menuOpen) return false
    if (window != null && window !== popupWindow && SwingUtilities.isDescendingFrom(window, popupWindow)) return false
    return !bounds.contains(point)
}
