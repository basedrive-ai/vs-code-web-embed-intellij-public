package dev.vscodeembed.browser

import com.intellij.openapi.diagnostic.logger
import com.intellij.ui.jcef.JBCefBrowser
import dev.vscodeembed.bridge.jsonString
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLoadHandlerAdapter

/**
 * The plugin's one style in VS Code web's page ([STYLE]): while the editor is hidden, Claude Code's tabs and panel
 * fill VS Code's whole window, over everything else of VS Code.
 *
 * The bridge keeps two editor groups: Claude Code's tabs in the first, everything else ("the editor": the copy of the
 * IDE's file, files on their way to the IDE, diffs) in the second. While there is nothing to look at in the second,
 * the bridge stacks it below the first, as small as VS Code allows, and this style draws Claude Code over it and
 * over VS Code's bars (title, activity, side, status) and its bottom panel: VS Code still opens and closes editors
 * there, whatever you open with a shortcut opens there too, and nobody sees it. Nothing of VS Code is closed or
 * set for that, so with the editor showing again it is all as you left it, and one project's panel doesn't change
 * another's. VS Code's own menus, dialogs, notifications and command palette show over Claude Code as ever. Between
 * two Claude Code tabs, when for a frame or two neither panel is drawn, a plain background shows, not VS Code.
 *
 * Whether the style took effect on the real page is written to the IDE's log each time it is switched ([CHECK]).
 *
 * What is under Claude Code still counts for VS Code's own layout, and in a narrow window that can leave Claude Code
 * with nothing: [onNoRoom] is called when the page finds that ([ROOM_WATCH]).
 */
internal class CoverEditor(private val browser: JBCefBrowser, private val onNoRoom: () -> Unit = {}) {

    /** Covered until the bridge says otherwise: when the page loads, VS Code restores the groups as they were. */
    @Volatile
    private var cover = true

    init {
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(browser: CefBrowser?, frame: CefFrame?, httpStatusCode: Int) {
                if (frame?.isMain == true) apply()
            }
        }, browser.cefBrowser)
        browser.jbCefClient.addDisplayHandler(object : CefDisplayHandlerAdapter() {
            override fun onConsoleMessage(
                browser: CefBrowser?, level: CefSettings.LogSeverity?, message: String?, source: String?, line: Int,
            ): Boolean {
                if (message == null) return false
                if (message.startsWith(ROOM_MARK)) {
                    LOG.info("Claude Code GUI: ${message.removePrefix(ROOM_MARK)}")
                    onNoRoom()
                    return true
                }
                if (!message.startsWith(MARK)) return false
                val result = message.removePrefix(MARK)
                if (isFailure(result)) LOG.warn("Claude Code GUI: $result (has VS Code web changed its page?)") else LOG.info("Claude Code GUI: $result")
                return true
            }
        }, browser.cefBrowser)
    }

    /** From the bridge (`vscodeembed_bridge`, op `view`): true while the editor is hidden. */
    fun setCover(cover: Boolean) {
        this.cover = cover
        apply()
    }

    private fun apply() {
        val cef = browser.cefBrowser
        cef.executeJavaScript(script(cover), cef.url, 0)
    }

    internal companion object {
        private val LOG = logger<CoverEditor>()

        /** Console messages starting with this carry the result of [CHECK]. */
        private const val MARK = "__vscodeembed_cover:"

        /** The cover is on, there is a Claude Code panel, and it doesn't fill the window. */
        internal fun isFailure(result: String) = result.startsWith("cover on") && "does not fill" in result

        /**
         * How VS Code web draws a webview tab such as Claude Code's (its `OverlayWebview`, late 2026): not inside its
         * editor group, but in two elements of its own on top of the workbench, which VS Code places with inline
         * styles (CSS anchor positioning):
         * ```
         * <div style="position:absolute; clip-path:content-box; position-anchor:(the editor area); top:anchor(top); …">
         *   <div class="webview-overlay-content" style="position:fixed; position-anchor:(its group); top:anchor(top);
         *        left:anchor(left); width:anchor-size(width); height:anchor-size(height); …">
         *     <iframe src="…/index.html?…&extensionId=Anthropic.claude-code&…">
         * ```
         * A style sheet's `!important` wins over inline styles: the rules below put the inner element's left, right
         * and bottom edges on the window's, and its top edge under Claude Code's tabs.
         *
         * Those tabs (the first editor group's title, `.title`) are inside the editor area, beside VS Code's bars and
         * under its title bar. The rules take them out of there, to the top of the window and as wide as it (`position:
         * fixed`: nothing around them in VS Code's page makes a box of its own for that), and hide the title bar under
         * them: parts of it are drawn over everything else in the window (its menu, z-index 2500), and its menu is
         * visible whatever its parent is, hence the rule for all that is in it. The panel's top is anchored to the
         * tabs' bottom edge.
         *
         * All of it only while a Claude Code webview is in the page (`:has`): until it loads, and should it not, VS
         * Code shows as it is.
         *
         * If a VS Code update changes any of this, the rules match nothing or fall back to VS Code's own edges: VS
         * Code's bars then show around Claude Code, or the editor group below it, and nothing else changes.
         */
        private const val CLAUDE_FRAME = """iframe[src*="extensionId=anthropic.claude-code" i]"""

        /** A webview's positioned element in an editor group (not in a modal editor, which floats over the window). */
        private const val PANEL = ".webview-overlay-content:not(.webview-overlay-modal)"

        // Selectors can't nest :has(), so no rule below has one inside another.

        /** VS Code web's editor area (not the one of a modal editor). */
        private const val EDITOR_AREA = ".part.editor:not(.modal-editor-part)"

        /** The tabs of the first editor group, Claude Code's: the bridge keeps its tabs there. */
        private const val CLAUDE_TABS = "$EDITOR_AREA .split-view-view:first-child > .editor-group-container > .title"

        /** The page while the editor is hidden and a Claude Code webview is in it. */
        private const val COVERED = "body.vscodeembed-cover:has($CLAUDE_FRAME)"

        /**
         * What shows while no Claude Code panel does. VS Code hides the panel of the tab you leave before it has
         * drawn the one of the tab you go to: with a tab that is new, its element is there a frame or two before its
         * frame is, so the rule for the panel doesn't match it yet, and for that moment (some 20 ms) VS Code's
         * activity bar and editor area showed between the two. This is drawn over them instead, in the colour of
         * VS Code's editor area: an element of VS Code's workbench (`::after`, which VS Code doesn't use there), under
         * the panel and the tabs.
         *
         * Only where the rules above have something to work with: a Claude Code panel of the kind they move (hidden
         * or not) and the tabs they take to the top. Without either, VS Code shows as it is, and the tabs with it.
         */
        private const val BACKDROP =
            "body.vscodeembed-cover:has($PANEL $CLAUDE_FRAME):has($CLAUDE_TABS) .monaco-workbench::after"

        internal val STYLE = """
            /* Claude Code's tabs: across the top of the window, over VS Code's title bar */
            $COVERED $CLAUDE_TABS {
              position: fixed !important;
              top: 0 !important;
              left: 0 !important;
              right: 0 !important;
              width: auto !important;
              z-index: 41 !important;
              anchor-name: --vscodeembed-tabs;
            }
            $COVERED .part.titlebar,
            $COVERED .part.titlebar * {
              visibility: hidden !important;
            }
            /* Claude Code's panel: the rest of the window */
            body.vscodeembed-cover $PANEL:has($CLAUDE_FRAME) {
              top: anchor(--vscodeembed-tabs bottom, anchor(top)) !important;
              left: 0 !important;
              right: 0 !important;
              bottom: 0 !important;
              width: auto !important;
              height: auto !important;
              z-index: 40 !important; /* over VS Code's parts and the borders between them (35); under menus, dialogs */
            }
            /* the element around it clips to the editor area, which also keeps the panel's z-index to itself */
            body.vscodeembed-cover div:has(> $PANEL $CLAUDE_FRAME) {
              clip-path: none !important;
            }
            /* under the panel and the tabs, a plain background over all of VS Code: see BACKDROP */
            $BACKDROP {
              content: '';
              position: fixed;
              inset: 0;
              z-index: 39;
              background: var(--vscode-editor-background);
            }
        """.trimIndent()

        /**
         * JavaScript, a function that says in a sentence whether Claude Code's tabs and panel fill the window (VS
         * Code's workbench): read from the page as it is, so it also tells when VS Code web has changed and [STYLE]
         * no longer applies.
         */
        internal val CHECK = """
            () => {
              const state = 'cover ' + (document.body.classList.contains('vscodeembed-cover') ? 'on' : 'off');
              const panel = [...document.querySelectorAll('.webview-overlay-content')].find((e) =>
                e.querySelector(${jsonString(CLAUDE_FRAME)}) && getComputedStyle(e).visibility !== 'hidden' && e.getClientRects().length);
              if (!panel) return state + ': no Claude Code tab shows';
              const workbench = document.querySelector('.monaco-workbench');
              const p = panel.getBoundingClientRect(), tabs = document.querySelector(${jsonString(CLAUDE_TABS)});
              const w = workbench ? workbench.getBoundingClientRect() : new DOMRect(0, 0, innerWidth, innerHeight);
              const box = (r) => [r.left, r.top, r.width, r.height].map(Math.round).join(' ');
              const near = (x, y) => Math.abs(x - y) <= 1;
              const t = tabs && tabs.getBoundingClientRect();
              const onTop = !!t && near(t.top, w.top) && near(t.left, w.left) && near(t.right, w.right) && near(t.bottom, p.top);
              const fills = onTop && near(p.left, w.left) && near(p.right, w.right) && near(p.bottom, w.bottom);
              return state + ': Claude Code\'s panel (' + box(p) + ') under its tabs (' + (t ? box(t) : 'not found') + ') '
                + (fills ? 'fills' : 'does not fill') + ' the window (' + box(w) + ')';
            }
        """.trimIndent()

        /** Console messages starting with this say that Claude Code's panel has no room ([ROOM_WATCH]). */
        private const val ROOM_MARK = "__vscodeembed_room:"

        /**
         * JavaScript, a function that says whether Claude Code has no room: the cover is on, Claude Code is in the
         * page, VS Code draws none of its panels, and VS Code's editor area is a sliver.
         *
         * What is under the cover still takes its place in VS Code's own layout. In a window too narrow for all of
         * it, VS Code gives its side bars their smallest width (170 px and 162 px, late 2026) and the editor area what
         * remains: with both side bars open, nothing in a panel of 390 px or less. VS Code then hides the webviews
         * of the editor area (`visibility: hidden` on their elements, as for a tab that isn't the active one), and
         * the cover showed its plain background and nothing on it. The style can't undo that: it can't tell this
         * panel from the hidden panels of Claude Code's other tabs.
         *
         * The editor area's size is asked too, so that a moment without a panel for another reason (between two
         * tabs) is never taken for this; if VS Code renames the area, the missing panel alone counts.
         */
        internal val STARVED = """
            () => {
              if (!document.body.classList.contains('vscodeembed-cover')) return false;
              const panels = [...document.querySelectorAll(${jsonString(PANEL)})].filter((e) => e.querySelector(${jsonString(CLAUDE_FRAME)}));
              if (!panels.length || panels.some((e) => getComputedStyle(e).visibility !== 'hidden')) return false;
              const area = document.querySelector(${jsonString(EDITOR_AREA)});
              if (!area) return true;
              const box = area.getBoundingClientRect();
              return box.width < $SLIVER_PX || box.height < $SLIVER_PX;
            }
        """.trimIndent()

        /**
         * JavaScript, run once per page: looks whether Claude Code has no room ([STARVED]) each time the window or
         * VS Code's editor area changes size (the window: you resize the tool window; the area alone: a side bar
         * opens under the cover, with a shortcut say) and when the cover goes on. If it has none, and still has none
         * a moment later, it says so ([ROOM_MARK]): the plugin has the bridge close VS Code's side bars and bottom
         * panel. Should that not help, it says so again, [ROOM_ASKS] times at most until Claude Code has shown again.
         *
         * `window.__vscodeEmbedRoomLook()` is called on each switch of the cover: it also starts watching the editor
         * area, which isn't in the page yet when the page has just loaded.
         */
        internal val ROOM_WATCH = """
            (() => {
              let timer = 0, asked = 0, watched = null;
              const look = (confirming) => {
                clearTimeout(timer);
                timer = setTimeout(() => {
                  if (!window.__vscodeEmbedStarved()) { asked = 0; return; }
                  if (!confirming) { look(true); return; }
                  if (asked >= $ROOM_ASKS) return;
                  asked++;
                  console.log(${jsonString(ROOM_MARK)} + "Claude Code's panel has no room in VS Code's window ("
                    + innerWidth + ' x ' + innerHeight + '): asking the bridge to close VS Code\'s side bars and bottom panel');
                  timer = setTimeout(() => look(false), $ROOM_RETRY_MS);
                }, $ROOM_SETTLE_MS);
              };
              window.__vscodeEmbedRoomLook = () => {
                const area = document.querySelector(${jsonString(EDITOR_AREA)});
                if (area && area !== watched && window.ResizeObserver) {
                  watched = area;
                  new ResizeObserver(() => look(false)).observe(area);
                }
                look(false);
              };
              addEventListener('resize', () => look(false));
            })();
        """.trimIndent()

        /** VS Code's editor area with no room for an editor: its border and nothing else is 2 px. */
        private const val SLIVER_PX = 40

        /** VS Code lays itself out a frame or two after its window's size changed; a tab on its way in takes 20 ms. */
        private const val ROOM_SETTLE_MS = 400

        /** The bridge collects the plugin's request at once, and VS Code closes its bars in a frame or two. */
        private const val ROOM_RETRY_MS = 2000
        private const val ROOM_ASKS = 3

        /** Installs the style once per page; later calls only switch it on or off. Reports [CHECK] a moment later. */
        internal fun script(cover: Boolean) = """
            (() => {
              if (!window.__vscodeEmbedStyle) {
                const style = document.createElement('style');
                style.textContent = ${jsonString(STYLE)};
                document.head.appendChild(style);
                window.__vscodeEmbedStyle = true;
                window.__vscodeEmbedCoverCheck = $CHECK;
                window.__vscodeEmbedStarved = $STARVED;
                $ROOM_WATCH
              }
              document.body.classList.toggle('vscodeembed-cover', $cover);
              window.__vscodeEmbedRoomLook();
              clearTimeout(window.__vscodeEmbedCoverTimer);
              window.__vscodeEmbedCoverTimer = setTimeout(() => console.log('$MARK' + window.__vscodeEmbedCoverCheck()), $CHECK_DELAY_MS);
            })();
        """.trimIndent()

        /** The bridge moves the editor groups just after it reports the view: look once that has settled. */
        private const val CHECK_DELAY_MS = 1500
    }
}
