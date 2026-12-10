package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What Copy Diagnostics puts on the clipboard: people paste it into public bug reports. */
class DiagnosticsTest {

    private val home = System.getProperty("user.home")

    private val facts = Diagnostics.Facts(
        plugin = "1.0.0",
        ide = "IntelliJ IDEA 2026.3 (IU-263.1)",
        os = "Mac OS X 27.2 (aarch64)",
        chromium = "in-process",
        vsCodeCommand = "$home/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code",
        vsCodeWeb = "http://127.0.0.1:49231",
        claudeCode = true,
        mcpServerOn = true,
        mcpUrl = "http://127.0.0.1:64342/stream",
        bridgeConnected = false,
        layout = Diagnostics.layoutOf(showingVsCode = true, view = "claude"),
    )

    @Test
    fun `every fact is on a line of its own`() {
        val lines = Diagnostics.format(facts).lines()
        assertEquals("Claude Code GUI: VS Code Embed 1.0.0", lines.first())
        assertTrue("VS Code web: running at http://127.0.0.1:49231" in lines)
        assertTrue("Claude Code in VS Code web: installed" in lines)
        assertTrue("MCP server: on, http://127.0.0.1:64342/stream" in lines)
        assertTrue("Bridge (VS Code web to the IDE): not connected" in lines)
        assertTrue("Layout: editor hidden" in lines)
    }

    @Test
    fun `the layout in words`() {
        assertEquals("VS Code not shown", Diagnostics.layoutOf(showingVsCode = false, view = "editor"))
        assertEquals("not reported by the bridge yet", Diagnostics.layoutOf(showingVsCode = true, view = null))
        assertEquals("editor shown (it has something to show)", Diagnostics.layoutOf(showingVsCode = true, view = "split"))
        assertEquals("editor shown (Show Editor)", Diagnostics.layoutOf(showingVsCode = true, view = "editor"))
    }

    @Test
    fun `what is missing is said plainly`() {
        val text = Diagnostics.format(facts.copy(vsCodeCommand = null, vsCodeWeb = null, claudeCode = false, mcpServerOn = false))
        assertTrue("Visual Studio Code command: not found" in text)
        assertTrue("VS Code web: not running" in text)
        assertTrue("Claude Code in VS Code web: not installed" in text)
        assertTrue("MCP server: off" in text)
    }

    @Test
    fun `the home folder, and with it the user name, is shortened away`() {
        val text = Diagnostics.format(facts)
        assertFalse(home in text, text)
        assertTrue("~/Applications/Visual Studio Code.app" in text)
        assertTrue("~/.vscode-embed/serve-web.log" in text.replace('\\', '/'))
    }

    @Test
    fun `how many setup steps are ready`() {
        assertEquals(0, Setup(vsCode = false, mcpServer = false, claudeCode = false).ready)
        assertEquals(2, Setup(vsCode = true, mcpServer = false, claudeCode = true).ready)
        assertEquals(3, Setup(vsCode = true, mcpServer = true, claudeCode = true).ready)
    }
}
