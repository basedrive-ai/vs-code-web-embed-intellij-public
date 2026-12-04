package dev.vscodeembed.browser

import com.intellij.openapi.util.registry.Registry
import com.intellij.ui.jcef.JBCefBrowser
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.handler.CefDisplayHandlerAdapter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Dev tool behind the MCP tool `vscodeembed_eval_js`: runs a script in the panel's frames (VS Code web and its webviews,
 * e.g. Claude Code's) and collects what each returns, through console messages. The dev tools exist only while the
 * IDE's registry key [REGISTRY_KEY] is on (off by default).
 */
class FrameScripts internal constructor(private val browser: JBCefBrowser) {

    /** Results of the runs in progress, by run id: one JSON object per frame. */
    private val pending = ConcurrentHashMap<String, LinkedBlockingQueue<String>>()

    init {
        browser.jbCefClient.addDisplayHandler(object : CefDisplayHandlerAdapter() {
            override fun onConsoleMessage(
                browser: CefBrowser?, level: CefSettings.LogSeverity?, message: String?, source: String?, line: Int,
            ): Boolean {
                if (message == null || !message.startsWith(MARK)) return false
                val rest = message.removePrefix(MARK)
                val colon = rest.indexOf(':')
                if (colon > 0) pending[rest.substring(0, colon)]?.add(rest.substring(colon + 1))
                return true
            }
        }, browser.cefBrowser)
    }

    /**
     * Runs [body] (the body of an async function) in each frame whose URL contains [frameUrlContains], and waits up to
     * [timeoutMs] for their results. Blocking: call off the EDT. Returns `{"frames": n, "results": [...]}`.
     */
    fun run(body: String, frameUrlContains: String, timeoutMs: Long): String {
        val id = UUID.randomUUID().toString()
        val results = LinkedBlockingQueue<String>()
        pending[id] = results
        try {
            val cef = browser.cefBrowser
            val frames = cef.frameIdentifiers
                .mapNotNull { cef.getFrameByIdentifier(it) }
                .filter { it.url?.contains(frameUrlContains) == true }
            frames.forEach { it.executeJavaScript(script(id, body), it.url, 0) }

            val out = mutableListOf<String>()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (out.size < frames.size) {
                val left = deadline - System.nanoTime()
                out += (if (left > 0) results.poll(left, TimeUnit.NANOSECONDS) else null) ?: break
            }
            return """{"frames":${frames.size},"results":[${out.joinToString(",")}]}"""
        } finally {
            pending.remove(id)
        }
    }

    companion object {
        /** Registry → `vscodeembed.dev.tools` (declared in `plugin.xml`). */
        const val REGISTRY_KEY = "vscodeembed.dev.tools"

        private const val MARK = "__vscodeembed_eval:"

        /** Whether the dev tools are on. */
        fun enabled(): Boolean = runCatching { Registry.`is`(REGISTRY_KEY, false) }.getOrDefault(false)

        /** Runs [body] and logs `MARK<id>:{"frame": ..., "result": ...}`, also when it throws or isn't JSON-able. */
        private fun script(id: String, body: String) =
            "(async () => { let r; try { r = await (async () => {" + body + "\n})(); }" +
                " catch (e) { r = { error: String(e && e.stack || e) }; }" +
                " let s; try { s = JSON.stringify({ frame: location.href.slice(0, 160), result: r }); }" +
                " catch (e) { s = JSON.stringify({ frame: location.href.slice(0, 160), result: String(r) }); }" +
                " console.log('" + MARK + id + ":' + s); })();"
    }
}
