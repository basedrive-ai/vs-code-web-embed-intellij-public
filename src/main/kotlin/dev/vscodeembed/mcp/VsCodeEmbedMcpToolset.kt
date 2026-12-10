package dev.vscodeembed.mcp

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.mcpFail
import com.intellij.mcpserver.project
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import dev.vscodeembed.bridge.BridgeEvents
import dev.vscodeembed.bridge.IdeLink
import dev.vscodeembed.bridge.Mention
import dev.vscodeembed.bridge.mentionOf
import dev.vscodeembed.browser.BrowserPanel
import dev.vscodeembed.editor.ChangedOnDisk
import dev.vscodeembed.editor.IdeOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * The plugin's tools on IntelliJ's MCP server. VS Code Embed Bridge (the VS Code web extension) uses them to open files
 * in the IDE at a line (the built-in `open_file_in_editor` has no line parameter) and, through the one internal tool
 * `vscodeembed_bridge`, to long-poll the IDE's events (mentions, current editor, commands), to report its view and
 * to say which files changed on disk.
 * The first two tools are also useful to assistants; the internal one needs the bridge's key ([IdeLink]). Tools for
 * development and tests are in [VsCodeEmbedDevToolset].
 *
 * The method names are the tool names, as MCP clients see them: don't rename them.
 */
@Suppress("FunctionName")
class VsCodeEmbedMcpToolset : McpToolset {

    @McpTool(name = "vscodeembed_open_file_at_line")
    @McpDescription(description = "Opens a file in the IDE editor and puts the caret at a line and column (both 1-based). " +
        "With endLine past line, lines line..endLine are selected. With line 0 the file opens where it was last viewed.")
    suspend fun vscodeembed_open_file_at_line(
        @McpDescription(description = "Absolute path, or a path relative to the project root") filePath: String,
        @McpDescription(description = "1-based line; 0 keeps the file's last position") line: Int = 0,
        @McpDescription(description = "1-based column") column: Int = 1,
        @McpDescription(description = "1-based last line of a range to select; 0 = no range") endLine: Int = 0,
        @McpDescription(description = "Move keyboard focus to the editor (false for tests)") focus: Boolean = true,
    ): String {
        val project = project()
        val path = resolve(project, filePath)
        IdeOpener.open(project, filePath, line, column, endLine, focus) ?: mcpFail("File not found: $path")
        return when {
            line > 0 && endLine > line -> "Opened $path, lines $line-$endLine selected"
            line > 0 -> "Opened $path at $line:$column"
            else -> "Opened $path"
        }
    }

    @McpTool(name = "vscodeembed_add_to_claude_code")
    @McpDescription(description = "Adds a file, folder or line range to Claude Code's message box in the Claude Code GUI " +
        "panel, as an @-mention (same as the Add to Claude Code action). Without filePath, uses the current " +
        "editor: its selected lines, or the whole file.")
    suspend fun vscodeembed_add_to_claude_code(
        @McpDescription(description = "Absolute path, or relative to the project root; empty = the current editor") filePath: String = "",
        @McpDescription(description = "1-based first line; 0 = the whole file") startLine: Int = 0,
        @McpDescription(description = "1-based last line; 0 = same as startLine") endLine: Int = 0,
    ): String {
        val project = project()
        val mention = if (filePath.isBlank()) {
            withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).selectedTextEditor?.let(::mentionOf) }
                ?: mcpFail("No file is open in the editor")
        } else {
            val path = resolve(project, filePath)
            if (!path.exists()) mcpFail("Not found: $path")
            Mention(path.toString(), maxOf(startLine, 0), if (startLine > 0) maxOf(endLine, startLine) else 0)
        }
        project.service<BridgeEvents>().addMentions(listOf(mention))
        val lines = when {
            mention.startLine <= 0 -> ""
            mention.endLine > mention.startLine -> "#L${mention.startLine}-${mention.endLine}"
            else -> "#L${mention.startLine}"
        }
        return "Queued ${mention.path}$lines for Claude Code"
    }

    @McpTool(name = "vscodeembed_bridge")
    @McpDescription(description = "Internal to the plugin: its own VS Code extension talks to the IDE through this " +
        "tool. Not for assistants or other clients: calls without the extension's key fail.")
    suspend fun vscodeembed_bridge(
        @McpDescription(description = "The extension's key") key: String,
        @McpDescription(description = "events, result, links, view or changed") op: String,
        @McpDescription(description = "events: the editor version the caller already has; 0 = none") sinceEditor: Long = 0,
        @McpDescription(description = "events: how long to wait, 1-50 seconds") timeoutSeconds: Int = 15,
        @McpDescription(description = "result: the command's id") id: Int = 0,
        @McpDescription(description = "result: the command's result as JSON") resultJson: String = "",
        @McpDescription(description = "links: true = Claude Code's file links open in the IDE") toIde: Boolean = false,
        @McpDescription(description = "view: claude, split or editor") mode: String = "",
        @McpDescription(description = "changed: absolute paths, one per line; none = too many to list") paths: String = "",
    ): String {
        if (key != IdeLink.key) mcpFail("vscodeembed_bridge is internal to the plugin and can't be called directly")
        return when (op) {
            // {mentions: [{path, startLine, endLine}], commands: [{id, command, args}], editor: {...} or null}
            "events" -> events().take(sinceEditor, timeoutSeconds.coerceIn(1, 50) * 1000L)
            "result" -> {
                events().completeCommand(id, resultJson)
                "ok"
            }
            "links" -> {
                val panel = panel() ?: return "no panel"
                panel.setLinksToIde(toIde)
                "ok"
            }
            // how the bridge arranged VS Code's editor groups: in "claude" the panel covers all of VS Code but Claude Code
            "view" -> {
                if (mode !in BrowserPanel.VIEWS) mcpFail("Unknown view: $mode")
                val panel = panel() ?: mcpFail("No Claude Code GUI panel")
                panel.setView(mode)
                "ok"
            }
            // files that changed on disk in VS Code web's folder: the IDE reads them again now ([ChangedOnDisk])
            "changed" -> {
                val files = ChangedOnDisk.pathsOf(paths)
                if (files.isEmpty()) ChangedOnDisk.readAll() else withContext(Dispatchers.IO) { ChangedOnDisk.read(files) }
                "ok"
            }
            else -> mcpFail("Unknown op: $op")
        }
    }
}

// Helpers outside the class: the MCP server reflects over the toolset's methods.

/** The project the MCP call is for. */
internal suspend fun project(): Project = currentCoroutineContext().project

internal suspend fun events(): BridgeEvents = project().service<BridgeEvents>()

/** The project's panel, looked up on the EDT. */
internal suspend fun panel(): BrowserPanel? {
    val project = project()
    return withContext(Dispatchers.EDT) { BrowserPanel.of(project) }
}

private fun resolve(project: Project, filePath: String): Path =
    IdeOpener.resolve(project, filePath) ?: mcpFail("Relative path but the project has no base directory: $filePath")
