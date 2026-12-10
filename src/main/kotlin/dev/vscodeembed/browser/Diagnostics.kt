package dev.vscodeembed.browser

import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import dev.vscodeembed.bridge.BridgeEvents
import dev.vscodeembed.bridge.IdeLink
import dev.vscodeembed.server.ClaudeCodeExtension
import dev.vscodeembed.server.VsCodeBridge
import dev.vscodeembed.server.VsCodeCli
import dev.vscodeembed.server.VsCodeServer

/**
 * The state of everything the plugin depends on, as text to paste into a bug report (Copy Diagnostics in the
 * panel's ⚙ menu). Never contains the access token or the bridge's key; paths are shortened to `~`.
 */
internal object Diagnostics {

    /** One line per fact. */
    data class Facts(
        val plugin: String,
        val ide: String,
        val os: String,
        val chromium: String,
        val vsCodeCommand: String?,
        val vsCodeWeb: String?,
        val claudeCode: Boolean,
        val mcpServerOn: Boolean,
        val mcpUrl: String,
        val bridgeConnected: Boolean,
        val layout: String,
    )

    /**
     * The panel's layout in words. [showingVsCode]: the panel shows VS Code web (not a setup or error page). [view]:
     * what the bridge last reported ([BrowserPanel.setView]), null if nothing yet.
     */
    fun layoutOf(showingVsCode: Boolean, view: String?): String = when {
        !showingVsCode -> "VS Code not shown"
        view == BrowserPanel.CLAUDE -> "editor hidden"
        view == BrowserPanel.SPLIT -> "editor shown (it has something to show)"
        view == BrowserPanel.EDITOR -> "editor shown (Show Editor)"
        else -> "not reported by the bridge yet"
    }

    /** Reads files and settings: call it off the EDT. [layout]: see [layoutOf]. */
    fun collect(project: Project, layout: String): Facts {
        val app = ApplicationInfo.getInstance()
        return Facts(
            plugin = VsCodeBridge.pluginVersion,
            ide = "${ApplicationNamesInfo.getInstance().fullProductName} ${app.fullVersion} (${app.build.asString()})",
            os = "${SystemInfo.OS_NAME} ${SystemInfo.OS_VERSION} (${SystemInfo.OS_ARCH})",
            chromium = if (InProcessMode.isOutOfProcess()) "out-of-process" else "in-process",
            vsCodeCommand = VsCodeCli.find()?.toString(),
            vsCodeWeb = VsCodeServer.getInstance().address(),
            claudeCode = ClaudeCodeExtension.isInstalled(),
            mcpServerOn = IdeLink.mcpServerEnabled(),
            mcpUrl = IdeLink.mcpUrl(),
            bridgeConnected = project.service<BridgeEvents>().bridgeConnected(),
            layout = layout,
        )
    }

    fun format(facts: Facts, home: String = System.getProperty("user.home")): String = with(facts) {
        listOf(
            "Claude Code GUI: VS Code Embed $plugin",
            "IDE: $ide",
            "OS: $os",
            "Embedded Chromium: $chromium",
            "Visual Studio Code command: ${vsCodeCommand ?: "not found"}",
            "VS Code web: ${vsCodeWeb?.let { "running at $it" } ?: "not running"}",
            "Claude Code in VS Code web: ${if (claudeCode) "installed" else "not installed"}",
            "MCP server: ${if (mcpServerOn) "on" else "off"}, $mcpUrl",
            "Bridge (VS Code web to the IDE): ${if (bridgeConnected) "connected" else "not connected"}",
            "Layout: $layout",
            "Logs: ${VsCodeServer.LOG_FILE}, ${VsCodeBridge.INSTALL_LOG}; in VS Code web: Output | VS Code Embed",
        ).joinToString("\n") { it.replace(home, "~") }
    }
}
