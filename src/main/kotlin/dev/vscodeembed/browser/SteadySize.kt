package dev.vscodeembed.browser

import com.intellij.ui.JBColor
import com.intellij.ui.jcef.JBCefBrowser
import dev.vscodeembed.bridge.jsonString
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLoadHandlerAdapter
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Point
import java.awt.Window
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Holds the browser, and lets nothing of a resize reach it until the size has stopped changing for [settleMs]: while
 * you drag the tool window's edge (or the IDE's window), the page stays as it is and where it is, and is laid out
 * once, at the size you end with. However long the drag and however often it turns back, there is that one layout
 * and nothing before it: every new size starts the wait again, and none of the sizes in between is kept.
 *
 * Why: JCEF resizes Chromium for every new size it is given, and the native view takes that size at once, while
 * Chromium lays VS Code web and Claude Code's panel out again (some 10 ms each time, more with a long conversation)
 * and draws them anew. Given a size for every step of a drag, the drag stuttered, jumped back and forth, and showed
 * empty space that the page hadn't caught up with.
 *
 * Holding back the size alone isn't enough for a native view ([nativeView]: JCEF in-process). JCEF moves and clips
 * that view each time Swing paints its component (`CefBrowserWr.doUpdate`, from `paint`), with a call the Mac's main
 * thread carries out later: a drag paints it at every step, and after a quick drag back and forth the view went
 * through all those places again. So while a new size waits, the browser isn't painted at all, and JCEF tells the
 * view nothing: it stays where it was last painted, over what the IDE draws there when the panel has become
 * smaller, until the size settles. A browser Swing paints itself (off-screen rendering) is painted as ever, cut off
 * at the panel's edges.
 *
 * Either way the page stays where it was in the window (Swing's own browser by keeping its component at that place;
 * the native view's component isn't moved, since moving it asks for it to be painted), and where the panel is larger
 * than the page, the rest shows in VS Code's background colour ([setPageBackground]), so it doesn't look like a hole.
 *
 * The first size applies at once, and so does any size while the browser has none yet. A panel with no size (hidden)
 * changes nothing.
 */
internal class SteadySize(
    private val content: JComponent,
    private val nativeView: Boolean = false,
    settleMs: Int = SETTLE_MS,
) : JPanel(null) {

    /** The size the browser has, or null before it has one. */
    private var applied: Dimension? = null

    /** Where this panel was in its window when the browser was last painted with nothing waiting: where the page is. */
    private var paintedAt: Point? = null

    private val timer = Timer(settleMs) { settle() }.apply { isRepeats = false }

    init {
        isOpaque = true
        background = JBColor.PanelBackground
        add(content)
    }

    /** The colour of VS Code's editor area, for the part of the panel the page doesn't cover during a resize. */
    fun setPageBackground(color: Color) {
        if (color == background) return
        background = color
        repaint()
    }

    /** Whether a new size waits for the drag to stop. */
    internal val isSettling: Boolean get() = timer.isRunning

    // the sizes the browser asks for, as while it was in the panel itself: without a layout, a panel asks for none
    override fun getPreferredSize(): Dimension = content.preferredSize
    override fun getMinimumSize(): Dimension = content.minimumSize

    override fun doLayout() {
        val now = Dimension(width, height)
        val shown = applied
        when {
            now.width <= 0 || now.height <= 0 -> timer.stop() // hidden: nothing to lay out, nothing to wait for
            shown == null || shown.width <= 0 || shown.height <= 0 -> apply(now)
            shown == now -> {
                timer.stop() // back to the size the page has: nothing to do, now or later
                content.setBounds(0, 0, now.width, now.height)
                repaint() // and the view to where the panel is now
            }
            else -> {
                // another size: the wait starts again, and the page stays where it is in the window
                if (!nativeView) {
                    val here = placeInWindow()
                    val page = paintedAt ?: here
                    content.setLocation(page.x - here.x, page.y - here.y)
                }
                timer.restart()
            }
        }
    }

    /** While a new size waits, a native view isn't painted: painting is what makes JCEF move and clip it. */
    override fun paintChildren(g: Graphics) {
        if (isSettling) {
            if (nativeView) return
        } else {
            paintedAt = placeInWindow()
        }
        super.paintChildren(g)
    }

    /** The size has stopped changing: gives it to the browser. Called by the timer, on the EDT. */
    internal fun settle() {
        timer.stop()
        val now = Dimension(width, height)
        if (now.width <= 0 || now.height <= 0) return
        if (now != applied) apply(now) else content.setBounds(0, 0, now.width, now.height)
        content.validate()
        repaint()
    }

    private fun apply(size: Dimension) {
        applied = size
        content.setBounds(0, 0, size.width, size.height)
    }

    /** This panel's top left corner in its window (as JCEF works out where the native view goes). */
    private fun placeInWindow(): Point {
        val place = Point()
        var component: Component? = this
        while (component != null && component !is Window) {
            place.translate(component.x, component.y)
            component = component.parent
        }
        return place
    }

    override fun removeNotify() {
        timer.stop()
        super.removeNotify()
    }

    internal companion object {
        /** How long the size must stay the same before the page is laid out at it. */
        const val SETTLE_MS = 100
    }
}

/**
 * Reads the colour of VS Code web's editor area (`--vscode-editor-background`, which Claude Code's panel shows on) once
 * the page has loaded, again on [read] and whenever VS Code's theme changes, and hands it to [onColor] on the EDT.
 *
 * It also makes that colour the page's own background ([SCRIPT]). VS Code web's page has none: its `html` and `body`
 * are transparent, and only the workbench in them is painted. Chromium fills its view with the page's background
 * wherever the page isn't drawn yet, and a page without one counts as white: so each time the view grew, the part
 * that was new flashed white for a few frames, until the page was drawn at the new size. With [SteadySize] the view
 * grows once per resize, not at every step, and with this that one time shows the editor area's colour.
 */
internal class PageBackground(private val browser: JBCefBrowser, private val onColor: (Color) -> Unit) {

    init {
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(browser: CefBrowser?, frame: CefFrame?, httpStatusCode: Int) {
                if (frame?.isMain == true) read()
            }
        }, browser.cefBrowser)
        browser.jbCefClient.addDisplayHandler(object : CefDisplayHandlerAdapter() {
            override fun onConsoleMessage(
                browser: CefBrowser?, level: CefSettings.LogSeverity?, message: String?, source: String?, line: Int,
            ): Boolean {
                if (message == null || !message.startsWith(MARK)) return false
                parseColor(message.removePrefix(MARK))?.let { SwingUtilities.invokeLater { onColor(it) } }
                return true
            }
        }, browser.cefBrowser)
    }

    /**
     * Asks the page for the colour; it answers once VS Code's workbench is there (within [SCRIPT]'s tries), if the
     * colour is another than the one it last gave.
     */
    fun read() {
        val cef = browser.cefBrowser
        cef.executeJavaScript(SCRIPT, cef.url, 0)
    }

    internal companion object {
        private const val MARK = "__vscodeembed_background:"

        /**
         * Looks every half second, for up to 15 seconds, until the workbench is in the page with its theme. Then it
         * gives the page the colour as its background (on `html`, which VS Code web doesn't style), reports it if it
         * is new to this page, and from then on looks again whenever the workbench's classes change: VS Code names
         * the theme there, and sets the theme's colours just before or after.
         */
        internal val SCRIPT = """
            (function look(tries) {
              const workbench = document.querySelector('.monaco-workbench');
              const color = workbench && getComputedStyle(workbench).getPropertyValue('--vscode-editor-background').trim();
              if (!color) {
                if (tries > 0) setTimeout(() => look(tries - 1), 500);
                return;
              }
              document.documentElement.style.backgroundColor = color;
              if (window.__vscodeEmbedBackground !== color) {
                window.__vscodeEmbedBackground = color;
                console.log(${jsonString(MARK)} + color);
              }
              if (window.__vscodeEmbedBackgroundWatch !== workbench) {
                window.__vscodeEmbedBackgroundWatch = workbench;
                new MutationObserver(() => setTimeout(() => look(0), $THEME_SETTLE_MS))
                  .observe(workbench, { attributes: true, attributeFilter: ['class'] });
              }
            })(30);
        """.trimIndent()

        /** VS Code changes the workbench's classes and the theme's colours in one go: look once that is done. */
        private const val THEME_SETTLE_MS = 100

        private val HEX = Regex("#([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})")
        private val RGB = Regex("""rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*(?:,\s*[\d.]+\s*)?\)""")

        /** A CSS colour as VS Code writes its theme's: `#rgb`, `#rrggbb`, `#rrggbbaa` (alpha ignored), or `rgb()`. */
        internal fun parseColor(css: String): Color? {
            val text = css.trim()
            HEX.matchEntire(text)?.let { match ->
                val hex = match.groupValues[1]
                val full = if (hex.length == 3) hex.map { "$it$it" }.joinToString("") else hex.take(6)
                return Color(full.toInt(16))
            }
            RGB.matchEntire(text)?.let { match ->
                val (r, g, b) = match.destructured
                return Color(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
            }
            return null
        }
    }
}
