package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.image.BufferedImage
import javax.swing.JPanel
import javax.swing.SwingUtilities

class SteadySizeTest {

    /**
     * A holder with a browser stand-in, laid out the way its parent lays it out. [nativeView]: the browser is a
     * native view, which JCEF moves when its component is painted; otherwise Swing paints the browser itself.
     */
    private class Setup(nativeView: Boolean = false) {
        var pagePaints = 0
        val page = object : JPanel() {
            override fun paintComponent(g: Graphics) {
                pagePaints++
            }
        }
        val holder = SteadySize(page, nativeView, settleMs = 60_000) // the tests settle by hand

        fun resize(width: Int, height: Int) = place(0, 0, width, height)

        /** The panel at [x], [y] in its window. */
        fun place(x: Int, y: Int, width: Int, height: Int) {
            holder.setBounds(x, y, width, height)
            holder.doLayout()
        }

        /** Swing paints the panel, as after each step of a drag. */
        fun paint() {
            val graphics = BufferedImage(holder.width, holder.height, BufferedImage.TYPE_INT_RGB).createGraphics()
            try {
                holder.paint(graphics)
            } finally {
                graphics.dispose()
            }
        }
    }

    private fun onEdt(block: () -> Unit) = SwingUtilities.invokeAndWait(block)

    @Test
    fun `the first size applies at once`() = onEdt {
        val s = Setup()
        s.resize(800, 600)
        assertEquals(Rectangle(0, 0, 800, 600), s.page.bounds)
        assertFalse(s.holder.isSettling)
    }

    @Test
    fun `during a resize the page keeps its size, and takes the last one when it settles`() = onEdt {
        val s = Setup()
        s.resize(800, 600)
        for (width in listOf(780, 750, 700, 720, 650)) {
            s.resize(width, 600)
            assertEquals(Dimension(800, 600), s.page.size, "while dragging to $width")
            assertTrue(s.holder.isSettling)
        }
        s.holder.settle()
        assertEquals(Rectangle(0, 0, 650, 600), s.page.bounds)
        assertFalse(s.holder.isSettling)
    }

    @Test
    fun `growing keeps the page's size too, at the top left`() = onEdt {
        val s = Setup()
        s.resize(600, 500)
        s.resize(900, 700)
        assertEquals(Rectangle(0, 0, 600, 500), s.page.bounds)
        s.holder.settle()
        assertEquals(Rectangle(0, 0, 900, 700), s.page.bounds)
    }

    @Test
    fun `a native view is told nothing while the size changes - its component is neither painted nor moved`() = onEdt {
        val s = Setup(nativeView = true)
        s.place(100, 0, 700, 600)
        s.paint()
        assertEquals(1, s.pagePaints)
        // a quick drag of the panel's left edge, back and forth
        for (x in listOf(140, 260, 180, 90, 300, 240)) {
            s.place(x, 0, 800 - x, 600)
            s.paint()
            assertEquals(1, s.pagePaints, "painted while dragging to $x")
            assertEquals(Rectangle(0, 0, 700, 600), s.page.bounds, "while dragging to $x")
        }
        s.holder.settle()
        s.paint()
        assertEquals(2, s.pagePaints)
        assertEquals(Rectangle(0, 0, 560, 600), s.page.bounds)
    }

    @Test
    fun `a browser Swing paints stays where it was in the window, cut off or with room beside it, and is painted`() = onEdt {
        val s = Setup()
        s.place(100, 0, 700, 600)
        s.paint()
        s.place(300, 0, 500, 600) // the left edge moved right: the page's left part is cut off
        assertEquals(Rectangle(-200, 0, 700, 600), s.page.bounds)
        s.paint()
        assertEquals(2, s.pagePaints)
        s.place(40, 0, 760, 600) // and left, past where it was: room on the left
        assertEquals(Rectangle(60, 0, 700, 600), s.page.bounds)
        s.holder.settle()
        assertEquals(Rectangle(0, 0, 760, 600), s.page.bounds)
    }

    @Test
    fun `however often the size changes, only the last one reaches the page, once`() = onEdt {
        val s = Setup(nativeView = true)
        s.resize(800, 600)
        val sizes = mutableListOf(s.page.size)
        for (width in listOf(700, 600, 500, 650, 780, 520, 610, 640)) {
            s.resize(width, 600)
            sizes += s.page.size
        }
        s.holder.settle()
        sizes += s.page.size
        assertEquals(List(9) { Dimension(800, 600) } + Dimension(640, 600), sizes)
        assertFalse(s.holder.isSettling)
    }

    @Test
    fun `back to the page's own size, nothing waits`() = onEdt {
        val s = Setup()
        s.resize(800, 600)
        s.resize(700, 600)
        assertTrue(s.holder.isSettling)
        s.resize(800, 600)
        assertFalse(s.holder.isSettling)
        assertEquals(Dimension(800, 600), s.page.size)
    }

    @Test
    fun `a hidden panel changes nothing`() = onEdt {
        val s = Setup()
        s.resize(800, 600)
        s.resize(0, 0)
        assertEquals(Dimension(800, 600), s.page.size)
        assertFalse(s.holder.isSettling)
        s.holder.settle()
        assertEquals(Dimension(800, 600), s.page.size)
    }

    @Test
    fun `a page without a size yet gets one at once`() = onEdt {
        val s = Setup()
        s.resize(0, 0)
        s.resize(800, 600)
        assertEquals(Dimension(800, 600), s.page.size)
        assertFalse(s.holder.isSettling)
    }

    @Test
    fun `the holder asks for the sizes the page asks for`() = onEdt {
        val s = Setup()
        s.page.preferredSize = Dimension(800, 600)
        s.page.minimumSize = Dimension(40, 30)
        s.resize(500, 400)
        assertEquals(Dimension(800, 600), s.holder.preferredSize)
        assertEquals(Dimension(40, 30), s.holder.minimumSize)
    }

    @Test
    fun `VS Code's background colours`() {
        assertEquals(Color(0x1f, 0x1f, 0x1f), PageBackground.parseColor("#1f1f1f"))
        assertEquals(Color(0xff, 0xff, 0xff), PageBackground.parseColor(" #fff "))
        assertEquals(Color(0x1e, 0x1e, 0x1e), PageBackground.parseColor("#1e1e1ecc"))
        assertEquals(Color(30, 31, 34), PageBackground.parseColor("rgb(30, 31, 34)"))
        assertEquals(Color(30, 31, 34), PageBackground.parseColor("rgba(30,31,34,0.5)"))
        assertNull(PageBackground.parseColor(""))
        assertNull(PageBackground.parseColor("var(--x)"))
        assertNull(PageBackground.parseColor("#12345"))
    }
}
