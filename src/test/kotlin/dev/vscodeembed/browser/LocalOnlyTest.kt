package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class LocalOnlyTest {

    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://localhost", "http://localhost:8080/hello", "https://LOCALHOST:8443/x?y=1#z",
            "http://127.0.0.1:3000", "http://127.1.2.3/", "http://[::1]:8080/", "http://app.localhost:5173",
            "ws://localhost:8080/socket", "wss://127.0.0.1/ws",
        ],
    )
    fun `allows loopback`(url: String) {
        assertTrue(LocalOnly.isLocalUrl(url), url)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "https://example.com", "http://localhost.evil.com", "http://evil.com/localhost",
            "http://127.0.0.1@evil.com", "http://localhost@evil.com", "http://user:pw@localhost/",
            "http://0.0.0.0:8080", "http://192.168.1.10", "http://10.0.0.1", "http://[::ffff:8.8.8.8]",
            "file:///etc/passwd", "ftp://localhost", "chrome://settings", "view-source:http://localhost",
            "javascript:alert(1)", "about:config", "data:text/html,hi", "localhost:8080", "", "not a url",
        ],
    )
    fun `blocks everything else`(url: String) {
        assertFalse(LocalOnly.isLocalUrl(url), url)
    }

    @Test
    fun `null is not local`() {
        assertFalse(LocalOnly.isLocalUrl(null))
        assertFalse(LocalOnly.isVsCodeWebviewHost(null))
        assertFalse(LocalOnly.isAllowedSubresource(null))
        assertFalse(LocalOnly.isAllowedNavigation(null))
    }

    @Test
    fun `subresources may use inline data and local blobs`() {
        assertTrue(LocalOnly.isAllowedSubresource("data:image/png;base64,AAAA"))
        assertTrue(LocalOnly.isAllowedSubresource("blob:http://localhost:8080/0b6c-uuid"))
        assertFalse(LocalOnly.isAllowedSubresource("blob:https://example.com/0b6c-uuid"))
        assertFalse(LocalOnly.isAllowedSubresource("https://cdn.jsdelivr.net/npm/x.js"))
    }

    @Test
    fun `navigation allows only local and blank`() {
        assertTrue(LocalOnly.isAllowedNavigation("about:blank"))
        assertTrue(LocalOnly.isAllowedNavigation("http://localhost:8080"))
        assertFalse(LocalOnly.isAllowedNavigation("data:text/html,<script>x</script>"))
        assertFalse(LocalOnly.isAllowedNavigation("https://example.com"))
    }

    @Test
    fun `VS Code webview frames only`() {
        assertTrue(LocalOnly.isAllowedSubresource("https://1a2b3c.vscode-cdn.net/stable-x/out/vs/workbench/contrib/webview/browser/pre/index.html"))
        assertFalse(LocalOnly.isAllowedSubresource("http://1a2b3c.vscode-cdn.net/x"))
        assertFalse(LocalOnly.isAllowedSubresource("https://vscode-cdn.net.evil.com/x"))
        assertFalse(LocalOnly.isAllowedSubresource("https://evilvscode-cdn.net/x"))
        assertFalse(LocalOnly.isAllowedSubresource("https://x.vscode-cdn.net@evil.com/x"))
        assertFalse(LocalOnly.isAllowedNavigation("https://1a2b3c.vscode-cdn.net/x")) // never as the main page
    }
}
