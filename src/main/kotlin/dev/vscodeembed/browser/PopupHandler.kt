package dev.vscodeembed.browser

import com.intellij.openapi.application.ApplicationManager
import com.intellij.ui.jcef.JBCefBrowser
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefLifeSpanHandlerAdapter

/** Links that would open a new window (`target=_blank`, `window.open`) go to a callback instead of a native popup. */
internal object PopupHandler {

    /** [openInNewTab] gets each popup's URL, on the EDT. */
    fun install(browser: JBCefBrowser, openInNewTab: (String) -> Unit) {
        browser.jbCefClient.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
            override fun onBeforePopup(browser: CefBrowser?, frame: CefFrame?, targetUrl: String?, targetFrameName: String?): Boolean {
                if (!targetUrl.isNullOrBlank()) {
                    ApplicationManager.getApplication().invokeLater { openInNewTab(targetUrl) }
                }
                return true // cancel the native popup window
            }
        }, browser.cefBrowser)
    }
}
