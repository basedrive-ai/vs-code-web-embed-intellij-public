package dev.vscodeembed.mcp

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.mcpFail
import com.intellij.openapi.application.EDT
import com.intellij.openapi.wm.ToolWindowManager
import dev.vscodeembed.VsCodeEmbed
import dev.vscodeembed.browser.FrameScripts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * Tools that let a test (or an assistant working on this plugin) drive and inspect the Claude Code GUI panel without
 * clicking: run a VS Code command in it, run JavaScript in its frames, save a picture of it. They exist only while the
 * IDE's registry key `vscodeembed.dev.tools` is on (off by default): otherwise they aren't listed and don't run.
 *
 * The method names are the tool names, as MCP clients see them: don't rename them.
 */
@Suppress("FunctionName")
class VsCodeEmbedDevToolset : McpToolset {

    override fun isEnabled(): Boolean = FrameScripts.enabled()

    @McpTool(name = "vscodeembed_vscode_command")
    @McpDescription(description = "Runs a VS Code command in this project's Claude Code GUI panel (VS Code web) and " +
        "returns its result as JSON. For development and tests. vscodeEmbed.dev.state describes editors and tabs.")
    suspend fun vscodeembed_vscode_command(
        @McpDescription(description = "VS Code command id") command: String,
        @McpDescription(description = "JSON array of arguments") argsJson: String = "[]",
        @McpDescription(description = "How long to wait for the result, 1-60 seconds") timeoutSeconds: Int = 15,
    ): String {
        requireDevTools()
        return events().runCommand(command, argsJson.ifBlank { "[]" }, timeoutSeconds.coerceIn(1, 60) * 1000L)
            ?: mcpFail("No answer from the bridge within ${timeoutSeconds}s (panel closed, or bridge not connected)")
    }

    @McpTool(name = "vscodeembed_screenshot")
    @McpDescription(description = "Saves a PNG of this project's Claude Code GUI panel as it is on screen and returns its " +
        "path. For development and tests.")
    suspend fun vscodeembed_screenshot(
        @McpDescription(description = "Where to save the PNG; empty = a temporary file") filePath: String = "",
    ): String {
        requireDevTools()
        val project = project()
        val out = if (filePath.isBlank()) Files.createTempFile("vscode-embed-", ".png") else Path.of(filePath)
        withContext(Dispatchers.EDT) {
            val window = ToolWindowManager.getInstance(project).getToolWindow(VsCodeEmbed.TOOL_WINDOW_ID)
                ?: mcpFail("No Claude Code GUI tool window")
            if (!window.isVisible) mcpFail("The Claude Code GUI panel is hidden")
            val component = window.component
            if (component.width <= 0 || component.height <= 0) mcpFail("The Claude Code GUI panel has no size")
            val image = BufferedImage(component.width, component.height, BufferedImage.TYPE_INT_RGB)
            val graphics = image.createGraphics()
            try {
                component.paint(graphics)
            } finally {
                graphics.dispose()
            }
            ImageIO.write(image, "png", out.toFile())
        }
        return out.toString()
    }

    @McpTool(name = "vscodeembed_eval_js")
    @McpDescription(description = "Dev tool: runs JavaScript (the body of an async function; return a JSON-able value) " +
        "in each frame of the Claude Code GUI panel whose URL contains frameUrlContains (VS Code web, or webviews " +
        "such as Claude Code's on vscode-cdn.net). Only while IntelliJ's registry key vscodeembed.dev.tools is on.")
    suspend fun vscodeembed_eval_js(
        @McpDescription(description = "Body of an async function, e.g. return document.title;") script: String,
        @McpDescription(description = "Only frames whose URL contains this; empty = all") frameUrlContains: String = "",
        @McpDescription(description = "1-30 seconds") timeoutSeconds: Int = 5,
    ): String {
        requireDevTools()
        val scripts = panel()?.frameScripts ?: mcpFail("No Claude Code GUI panel showing VS Code web")
        return withContext(Dispatchers.IO) { scripts.run(script, frameUrlContains, timeoutSeconds.coerceIn(1, 30) * 1000L) }
    }
}

private fun requireDevTools() {
    if (!FrameScripts.enabled()) mcpFail("Dev tools are off: Help → Find Action → Registry… → ${FrameScripts.REGISTRY_KEY}")
}
