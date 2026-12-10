package dev.vscodeembed.browser

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.ui.jcef.JBCefBrowser
import dev.vscodeembed.editor.IdeOpener
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLoadHandlerAdapter

/**
 * Opens Claude Code's file links in IntelliJ straight from its panel: a script in VS Code's webview frames catches a
 * click on a file link before Claude Code does, and the plugin opens it here. So VS Code opens nothing: no editor, no
 * flash. Links that aren't files here go back to Claude Code (see [replay]).
 *
 * Two kinds of link (see [script]): a link in Claude's text (`<a href="src/Foo.java#L12-20">`), and a file attached
 * to a message, which Claude Code shows as a chip with the file's name.
 */
internal class LinkInterceptor(private val project: Project, private val browser: JBCefBrowser) {

    /** On while files go to the IDE (the bridge says so: its setting, and the folder is trusted). */
    @Volatile
    private var enabled = true

    init {
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(browser: CefBrowser?, frame: CefFrame?, httpStatusCode: Int) {
                if (frame != null && isWebview(frame)) inject(frame)
            }
        }, browser.cefBrowser)
        browser.jbCefClient.addDisplayHandler(object : CefDisplayHandlerAdapter() {
            override fun onConsoleMessage(
                browser: CefBrowser?, level: CefSettings.LogSeverity?, message: String?, source: String?, line: Int,
            ): Boolean {
                if (message == null || !message.startsWith(MARK)) return false
                val href = message.removePrefix(MARK)
                IdeOpener.openLink(project, href) { opened ->
                    if (!opened) {
                        LOG.info("Claude Code GUI: not a file here, handing the link back to Claude Code: $href")
                        replay(source)
                    }
                }
                return true
            }
        }, browser.cefBrowser)
    }

    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
        webviews().forEach(::inject)
    }

    private fun inject(frame: CefFrame) = frame.executeJavaScript(script(enabled), frame.url, 0)

    /** Clicks the last caught link again, this time for Claude Code. */
    private fun replay(frameUrl: String?) {
        webviews()
            .filter { frameUrl == null || frameUrl == it.url }
            .forEach { it.executeJavaScript("window.__vscodeEmbedReplay && window.__vscodeEmbedReplay();", it.url, 0) }
    }

    private fun webviews(): List<CefFrame> {
        val cef = browser.cefBrowser
        return cef.frameIdentifiers.mapNotNull { cef.getFrameByIdentifier(it) }.filter(::isWebview)
    }

    internal companion object {
        private val LOG = logger<LinkInterceptor>()

        /** Console messages starting with this carry a caught link's href. */
        internal const val MARK = "__vscodeembed_open:"

        private fun isWebview(frame: CefFrame) = LocalOnly.isVsCodeWebviewHost(frame.url)

        /**
         * Installs the click listener once per frame; later calls only update the flag. What it takes for a file link:
         *  - `<a href="src/Foo.kt#L12-20">`: a link in Claude's text. Not web, command and other links with a scheme.
         *  - `<div role="button"><span title="src/Foo.kt">Foo.kt#12-20</span></div>`: a file attached to a message
         *    (Claude Code 2.1, late 2026). The label must be the name of the file in its tooltip, with or without
         *    lines: other buttons with a tooltip aren't taken. It is reported as `src/Foo.kt#L12-20`.
         * Whether it is a file here is the plugin's call; if not, the click goes back to Claude Code.
         */
        internal fun script(enabled: Boolean) = """
            (() => {
              window.__vscodeEmbedLinks = $enabled;
              if (window.__vscodeEmbedLinksInstalled) return;
              window.__vscodeEmbedLinksInstalled = true;
              let last = null, bypass = false;
              window.__vscodeEmbedReplay = () => { if (!last) return; bypass = true; try { last.click(); } finally { bypass = false; } };
              const textLink = (a) => {
                const href = a.getAttribute('href');
                if (!href || href.startsWith('#')) return null;
                if (/^(?!file:)[a-z][a-z0-9+.-]*:/i.test(href)) return null; // web, command and other links: Claude Code's
                return { element: a, href };
              };
              const fileChip = (target) => {
                const button = target.closest('[role="button"]');
                const label = button && button.querySelector('[title]');
                const path = label && label.getAttribute('title');
                const text = label && /^(.+?)(?:#(\d+)(?:-(\d+))?)?$/.exec(label.textContent.trim());
                if (!path || !text || path.split(/[\\/]/).pop() !== text[1]) return null;
                return { element: button, href: path + (text[2] ? '#L' + text[2] + (text[3] ? '-' + text[3] : '') : '') };
              };
              document.addEventListener('click', (e) => {
                if (bypass || !window.__vscodeEmbedLinks) return;
                if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
                if (!e.target || !e.target.closest) return;
                const a = e.target.closest('a[href]');
                const link = a ? textLink(a) : fileChip(e.target);
                if (!link) return;
                e.preventDefault();
                e.stopImmediatePropagation();
                last = link.element;
                console.log('$MARK' + link.href);
              }, true);
            })();
        """.trimIndent()
    }
}
