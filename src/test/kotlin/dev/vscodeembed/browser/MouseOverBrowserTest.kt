package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JPanel

class MouseOverBrowserTest {

    /** The IDE's own classes, loaded without running them: they need a running IDE. */
    private fun ideClass(name: String): Class<*> = Class.forName(name, false, javaClass.classLoader)

    @Test
    fun `the IDE still has the classes it draws over a native browser view with`() {
        for (name in MouseOverBrowser.DRAWN_OVER_BROWSER) ideClass(name)
    }

    @Test
    fun `a balloon and its buttons are found - a plain panel is not`() {
        assertTrue(MouseOverBrowser.isDrawnOverBrowser(ideClass("com.intellij.ui.BalloonImpl\$MyComponent")))
        assertTrue(MouseOverBrowser.isDrawnOverBrowser(ideClass("com.intellij.ui.BalloonImpl\$ActionButton")))
        assertFalse(MouseOverBrowser.isDrawnOverBrowser(JPanel()))
    }

    @Test
    fun `the window covers a balloon where it is over the browser, and only there`() {
        val browser = Rectangle(1000, 100, 500, 800)
        assertEquals(Rectangle(1100, 780, 380, 100), MouseOverBrowser.overlap(Rectangle(1100, 780, 380, 100), browser), "all of it")
        assertEquals(Rectangle(1000, 780, 250, 100), MouseOverBrowser.overlap(Rectangle(870, 780, 380, 100), browser), "its right part")
        assertEquals(Rectangle(1100, 850, 380, 50), MouseOverBrowser.overlap(Rectangle(1100, 850, 380, 100), browser), "its upper part")
        assertNull(MouseOverBrowser.overlap(Rectangle(500, 780, 380, 100), browser), "beside the browser")
        assertNull(MouseOverBrowser.overlap(Rectangle(620, 780, 380, 100), browser), "touching its edge")
    }

    @Test
    fun `a click is handed on as it was, at the spot in the IDE's window`() {
        val catcher = JPanel()
        val ideWindow = JPanel()
        val click = MouseEvent(
            catcher, MouseEvent.MOUSE_PRESSED, 1234L, InputEvent.BUTTON1_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK,
            12, 7, 1512, 807, 2, false, MouseEvent.BUTTON1,
        )
        val handed = MouseOverBrowser.forwarded(click, ideWindow, Point(1412, 707))
        assertTrue(handed.source === ideWindow)
        assertEquals(MouseEvent.MOUSE_PRESSED, handed.id)
        assertEquals(1234L, handed.`when`)
        assertEquals(click.modifiersEx, handed.modifiersEx)
        assertEquals(Point(1412, 707), handed.point)
        assertEquals(Point(1512, 807), handed.locationOnScreen)
        assertEquals(2, handed.clickCount)
        assertEquals(MouseEvent.BUTTON1, handed.button)
        assertFalse(handed.isPopupTrigger)
    }

    @Test
    fun `a right click stays one that opens a menu`() {
        val menu = MouseEvent(JPanel(), MouseEvent.MOUSE_PRESSED, 1L, InputEvent.BUTTON3_DOWN_MASK, 1, 1, 5, 5, 1, true, MouseEvent.BUTTON3)
        val handed = MouseOverBrowser.forwarded(menu, JPanel(), Point(3, 3))
        assertTrue(handed.isPopupTrigger)
        assertEquals(MouseEvent.BUTTON3, handed.button)
    }

    @Test
    fun `the wheel is handed on as a wheel, with its fine steps`() {
        val wheel = MouseWheelEvent(
            JPanel(), MouseEvent.MOUSE_WHEEL, 99L, 0, 4, 4, 40, 40, 0, false,
            MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 1, 0.35,
        )
        val handed = MouseOverBrowser.forwarded(wheel, JPanel(), Point(20, 30)) as MouseWheelEvent
        assertEquals(MouseEvent.MOUSE_WHEEL, handed.id)
        assertEquals(Point(20, 30), handed.point)
        assertEquals(MouseWheelEvent.WHEEL_UNIT_SCROLL, handed.scrollType)
        assertEquals(3, handed.scrollAmount)
        assertEquals(1, handed.wheelRotation)
        assertEquals(0.35, handed.preciseWheelRotation)
    }
}
