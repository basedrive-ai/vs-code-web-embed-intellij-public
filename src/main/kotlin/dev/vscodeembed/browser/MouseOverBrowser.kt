package dev.vscodeembed.browser

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import java.awt.AWTEvent
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ContainerAdapter
import java.awt.event.ContainerEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.util.IdentityHashMap
import javax.swing.JComponent
import javax.swing.JLayeredPane
import javax.swing.JWindow
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Lets the mouse reach what the IDE shows over the browser: its notifications and other balloons.
 *
 * In-process, the browser is a native view (see [InProcessMode]): it lies over everything Swing paints in the IDE's
 * window. For a balloon that would be under it, the IDE opens a window of its own with a picture of the balloon (its
 * `HwFacadeHelper`), so you see it; but that window lets the mouse through (`setIgnoreMouseEvents(true)`), and what
 * is under it at that spot in the IDE's window is the native view, not the balloon. So a notification in the corner
 * of the panel could be read and not clicked: the click went to VS Code.
 *
 * While such a balloon overlaps the browser, an invisible window lies over that part of it ([catcher]). What the
 * mouse does there is taken out of the IDE's event queue and put back as if it had happened in the IDE's window at
 * that spot ([forwarded]): Swing then finds the balloon there itself, with hovering, links, the close button and the
 * wheel working as anywhere else. The window takes no focus and has no shadow.
 *
 * Only for a native browser view; off-screen (out of process), Swing paints the browser and none of this is needed.
 */
internal class MouseOverBrowser(private val browser: JComponent, parent: Disposable) : Disposable {

    /** The windows over the balloons, by balloon. */
    private val catchers = IdentityHashMap<Component, JWindow>()

    /** The IDE window's layered pane: where balloons are added. */
    private var layered: JLayeredPane? = null

    /** This machine can't make a window that is all but transparent: then there is none, rather than a black one. */
    private var unsupported = false

    /** Balloons move and fade: while one is over the browser, its window follows it. */
    private val follow = Timer(FOLLOW_MS) { sync() }

    private val balloons = object : ContainerAdapter() {
        override fun componentAdded(e: ContainerEvent) = sync()
        override fun componentRemoved(e: ContainerEvent) = sync()
    }

    private val shown = HierarchyListener { e ->
        if (e.changeFlags and (HierarchyEvent.SHOWING_CHANGED or HierarchyEvent.PARENT_CHANGED).toLong() != 0L) attach()
    }

    init {
        Disposer.register(parent, this)
        browser.addHierarchyListener(shown)
        // before anything else sees it: what the mouse does over a catcher belongs to the IDE's window
        IdeEventQueue.getInstance().addDispatcher(object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean {
                val mouse = e as? MouseEvent ?: return false
                val window = windowOf(mouse.component) as? JWindow ?: return false
                if (!catchers.containsValue(window)) return false
                forward(mouse, window)
                return true
            }
        }, this)
        attach()
    }

    /** The browser was shown, hidden or moved to another window: look in that window's layered pane. */
    private fun attach() {
        val now = if (browser.isShowing) SwingUtilities.getRootPane(browser)?.layeredPane else null
        if (now !== layered) {
            layered?.removeContainerListener(balloons)
            closeAll()
            layered = now
            now?.addContainerListener(balloons)
        }
        sync()
    }

    /** One window over each balloon that overlaps the browser, where it does; none over the others. */
    private fun sync() {
        val pane = layered
        val areas = IdentityHashMap<Component, Rectangle>()
        if (pane != null && browser.isShowing && !unsupported) {
            val browserArea = Rectangle(browser.locationOnScreen, browser.size)
            for (child in pane.components) {
                if (!child.isShowing || !isDrawnOverBrowser(child)) continue
                overlap(Rectangle(child.locationOnScreen, child.size), browserArea)?.let { areas[child] = it }
            }
        }
        val gone = catchers.keys.filter { it !in areas }
        for (balloon in gone) catchers.remove(balloon)?.dispose()
        val owner = pane?.let(SwingUtilities::getWindowAncestor)
        if (owner != null) {
            for ((balloon, area) in areas) {
                val window = catchers[balloon] ?: try {
                    catcher(owner).also { catchers[balloon] = it }
                } catch (e: RuntimeException) {
                    LOG.info("Claude Code GUI: no window for the mouse over the IDE's balloons ($e)")
                    unsupported = true
                    closeAll()
                    return
                }
                if (window.bounds != area) window.bounds = area
                if (!window.isVisible) window.isVisible = true
            }
        }
        if (catchers.isEmpty()) follow.stop() else if (!follow.isRunning) follow.start()
    }

    /** What the mouse did over [window], as if it had done it in the IDE's window at that spot. */
    private fun forward(e: MouseEvent, window: JWindow) {
        val owner = window.owner ?: return
        if (!owner.isShowing) return
        val at = Point(e.locationOnScreen).also { SwingUtilities.convertPointFromScreen(it, owner) }
        Toolkit.getDefaultToolkit().systemEventQueue.postEvent(forwarded(e, owner, at))
        if (e.id == MouseEvent.MOUSE_MOVED || e.id == MouseEvent.MOUSE_ENTERED) {
            // after the IDE has seen it: a link under the mouse has asked for the hand by then
            SwingUtilities.invokeLater {
                if (window.isDisplayable && owner.isShowing) {
                    window.cursor = SwingUtilities.getDeepestComponentAt(owner, at.x, at.y)?.cursor ?: Cursor.getDefaultCursor()
                }
            }
        }
    }

    private fun closeAll() {
        catchers.values.forEach(Window::dispose)
        catchers.clear()
        follow.stop()
    }

    override fun dispose() {
        browser.removeHierarchyListener(shown)
        layered?.removeContainerListener(balloons)
        layered = null
        closeAll()
    }

    internal companion object {
        private val LOG = logger<MouseOverBrowser>()

        private const val FOLLOW_MS = 100

        /**
         * The IDE's components that it shows over a native browser view through a window of their own: balloons and
         * their buttons. Internal classes of the IDE, hence by name: under another name, balloons over the browser
         * can't be clicked, as before, and nothing else changes.
         */
        internal val DRAWN_OVER_BROWSER = setOf("com.intellij.ui.HwFacadeJPanel", "com.intellij.ui.HwFacadeNonOpaquePanel")

        internal fun isDrawnOverBrowser(component: Component): Boolean = isDrawnOverBrowser(component.javaClass)

        internal fun isDrawnOverBrowser(type: Class<*>): Boolean =
            generateSequence(type) { it.superclass }.any { it.name in DRAWN_OVER_BROWSER }

        /** Where a balloon covers the browser, on screen; null where it doesn't. */
        internal fun overlap(balloon: Rectangle, browser: Rectangle): Rectangle? =
            balloon.intersection(browser).takeUnless { it.isEmpty }

        /** [e] as an event of [target] at [at] (in [target]'s coordinates): all else as it was. */
        internal fun forwarded(e: MouseEvent, target: Component, at: Point): MouseEvent =
            if (e is MouseWheelEvent) {
                MouseWheelEvent(
                    target, e.id, e.`when`, e.modifiersEx, at.x, at.y, e.xOnScreen, e.yOnScreen, e.clickCount,
                    e.isPopupTrigger, e.scrollType, e.scrollAmount, e.wheelRotation, e.preciseWheelRotation,
                )
            } else {
                MouseEvent(
                    target, e.id, e.`when`, e.modifiersEx, at.x, at.y, e.xOnScreen, e.yOnScreen, e.clickCount,
                    e.isPopupTrigger, e.button,
                )
            }

        private fun windowOf(component: Component?): Window? =
            component as? Window ?: component?.let(SwingUtilities::getWindowAncestor)

        /**
         * A window that can't be seen and gets the mouse. Opaque and all but transparent as a whole: a window that is
         * transparent pixel by pixel lets the mouse through where nothing is painted, which is the fault this is for.
         */
        private fun catcher(owner: Window): JWindow = JWindow(owner).apply {
            type = Window.Type.POPUP
            focusableWindowState = false
            isAutoRequestFocus = false
            rootPane.putClientProperty("Window.shadow", false)
            background = Color.BLACK
            contentPane.background = Color.BLACK
            try {
                opacity = OPACITY
            } catch (e: RuntimeException) {
                dispose()
                throw e
            }
            // AWT reports the mouse to a component that listens for it
            val listening = object : MouseAdapter() {}
            contentPane.addMouseListener(listening)
            contentPane.addMouseMotionListener(listening)
            contentPane.addMouseWheelListener(listening)
        }

        /** A hundredth: black at that is two and a half steps of 255, darker than nothing by less than the eye sees. */
        private const val OPACITY = 0.01f
    }
}
