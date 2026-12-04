package dev.vscodeembed.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.concurrency.AppExecutorUtil
import dev.vscodeembed.VsCodeEmbed
import dev.vscodeembed.bridge.BridgeEvents
import dev.vscodeembed.bridge.Mention
import dev.vscodeembed.bridge.mentionOf
import dev.vscodeembed.browser.BrowserPanel
import dev.vscodeembed.browser.Notices
import java.util.concurrent.TimeUnit

/**
 * Add to Claude Code: in an editor, the selected lines (or the whole file); in the Project view, the selected files and
 * folders. Shows the VS Code Embed tool window, where the bridge puts them in Claude Code's message box as @-mentions.
 */
class AddToClaudeCodeAction : DumbAwareAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val files = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)
        e.presentation.isEnabledAndVisible = e.project != null &&
            (e.getData(CommonDataKeys.EDITOR) != null || !files.isNullOrEmpty())
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val items = mentionsFor(e).ifEmpty { return }
        val events = project.service<BridgeEvents>()
        events.addMentions(items)
        ToolWindowManager.getInstance(project).getToolWindow(VsCodeEmbed.TOOL_WINDOW_ID)?.activate(null)
        // Normally VS Code web collects it within a second. If it's on screen and still hasn't after a while, it isn't
        // connected to this IDE: say so, instead of leaving the user waiting for something that won't come.
        AppExecutorUtil.getAppScheduledExecutorService().schedule({
            ApplicationManager.getApplication().invokeLater({
                if (events.hasWaitingMentions() && BrowserPanel.of(project)?.isShowingVsCode == true) Notices.notConnected(project)
            }, project.disposed)
        }, NOT_COLLECTED_MS, TimeUnit.MILLISECONDS)
    }

    private companion object {
        const val NOT_COLLECTED_MS = 8_000L
    }

    private fun mentionsFor(e: AnActionEvent): List<Mention> {
        e.getData(CommonDataKeys.EDITOR)?.let(::mentionOf)?.let { return listOf(it) }
        return e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY).orEmpty()
            .filter { it.isInLocalFileSystem }
            .map { Mention(it.path) }
    }
}
