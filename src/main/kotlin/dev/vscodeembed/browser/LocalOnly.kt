package dev.vscodeembed.browser

import com.intellij.openapi.diagnostic.logger
import com.intellij.ui.jcef.JBCefBrowser
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.misc.StringRef
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import java.net.URI

/**
 * Locks the embedded Chromium to this machine: only http(s)/ws(s) on loopback hosts (`localhost`, `*.localhost`,
 * `127.0.0.0/8`, `[::1]`) may load, plus VS Code's webview frames (HTTPS on subdomains of `vscode-cdn.net`, see
 * [isVsCodeWebviewHost]). Everything else is cancelled inside Chromium's request pipeline before any network access:
 * page loads, redirects, iframes, scripts, styles, images, fetch/XHR. Untrusted remote content never reaches the engine.
 */
object LocalOnly {

    private val LOG = logger<LocalOnly>()
    private val IPV4_LOOPBACK = Regex("""127\.\d{1,3}\.\d{1,3}\.\d{1,3}""")
    private val LOCAL_SCHEMES = setOf("http", "https", "ws", "wss")

    /** Where a cancelled redirect goes instead: port 0 fails at once, without leaving the machine. */
    private const val BLOCKED_REDIRECT = "http://127.0.0.1:0/blocked-non-local-redirect"

    /** True for http/https/ws/wss URLs, without user info, whose host is a loopback address. */
    fun isLocalUrl(url: String?): Boolean {
        val uri = parse(url) ?: return false
        return uri.scheme?.lowercase() in LOCAL_SCHEMES && uri.rawUserInfo == null && isLoopbackHost(uri.host)
    }

    internal fun isLoopbackHost(host: String?): Boolean {
        val h = host?.lowercase()?.removeSurrounding("[", "]") ?: return false
        return h == "localhost" ||
            h.endsWith(".localhost") || // Chromium always resolves *.localhost to loopback
            h == "::1" ||
            IPV4_LOOPBACK.matches(h)
    }

    /**
     * VS Code web loads every webview (extension panels such as Claude Code's) from `https://<random>.vscode-cdn.net`;
     * without it those panels are blank. HTTPS only, that domain only.
     */
    fun isVsCodeWebviewHost(url: String?): Boolean {
        val uri = parse(url) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.rawUserInfo == null &&
            uri.host.orEmpty().lowercase().endsWith(".vscode-cdn.net")
    }

    /** What a page may load besides local URLs: inline data, blobs created by a local page, VS Code webviews. */
    fun isAllowedSubresource(url: String?): Boolean {
        if (isLocalUrl(url) || isVsCodeWebviewHost(url)) return true
        val lower = url.orEmpty().lowercase()
        return lower.startsWith("data:") || (lower.startsWith("blob:") && isLocalUrl(url!!.substring("blob:".length)))
    }

    /** What the panel itself (its main frame) may show. */
    fun isAllowedNavigation(url: String?): Boolean = isLocalUrl(url) || "about:blank".equals(url, ignoreCase = true)

    /**
     * Installs the guard on [browser]. [onBlockedNavigation] is called (on a CEF thread) with the URL of each blocked
     * page load, so the UI can offer to open it elsewhere.
     */
    fun install(browser: JBCefBrowser, onBlockedNavigation: (String?) -> Unit) {
        val resourceGuard = object : CefResourceRequestHandlerAdapter() {
            override fun onBeforeResourceLoad(browser: CefBrowser?, frame: CefFrame?, request: CefRequest): Boolean {
                val url = request.url
                if (isAllowedSubresource(url) || isAllowedNavigation(url)) return false
                LOG.info("Claude Code GUI blocked non-local request: $url")
                return true // cancel
            }

            override fun onResourceRedirect(
                browser: CefBrowser?, frame: CefFrame?, request: CefRequest?, response: CefResponse?, newUrl: StringRef,
            ) {
                if (!isAllowedSubresource(newUrl.get())) {
                    LOG.info("Claude Code GUI blocked redirect to: ${newUrl.get()}")
                    newUrl.set(BLOCKED_REDIRECT)
                }
            }
        }

        browser.jbCefClient.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(
                browser: CefBrowser?, frame: CefFrame?, request: CefRequest, userGesture: Boolean, isRedirect: Boolean,
            ): Boolean {
                val url = request.url
                val mainFrame = frame == null || frame.isMain
                if (isAllowedNavigation(url) || (!mainFrame && isVsCodeWebviewHost(url))) return false
                LOG.info("Claude Code GUI blocked navigation: $url")
                if (mainFrame) onBlockedNavigation(url)
                return true // cancel
            }

            override fun getResourceRequestHandler(
                browser: CefBrowser?, frame: CefFrame?, request: CefRequest?, isNavigation: Boolean, isDownload: Boolean,
                requestInitiator: String?, disableDefaultHandling: BoolRef?,
            ): CefResourceRequestHandler = resourceGuard
        }, browser.cefBrowser)
    }

    private fun parse(url: String?): URI? = url?.let { runCatching { URI(it.trim()) }.getOrNull() }
}
