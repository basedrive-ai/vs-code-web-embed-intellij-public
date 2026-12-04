package dev.vscodeembed.browser

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.jcef.JBCefApp
import dev.vscodeembed.ActionIds
import javax.swing.SwingConstants

/** Creates the VS Code Embed tool window: the [BrowserPanel], its title-bar buttons and its ⚙ menu. */
class BrowserToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val contents = ContentFactory.getInstance()
        if (!JBCefApp.isSupported()) {
            val label = JBLabel("JCEF (embedded Chromium) is not available in this IDE runtime.", SwingConstants.CENTER)
            toolWindow.contentManager.addContent(contents.createContent(label, "", false))
            return
        }
        val panel = BrowserPanel(project)
        val content = contents.createContent(panel, "", false).apply {
            isCloseable = false
            setDisposer(panel)
        }
        toolWindow.contentManager.addContent(content)

        val actions = ActionManager.getInstance()
        fun actionsOf(vararg ids: String) = ids.mapNotNull(actions::getAction)
        val titleActions = actionsOf(ActionIds.SHOW_EDITOR, ActionIds.NEW_CLAUDE_TAB, ActionIds.RELOAD, ActionIds.RESTART)
        toolWindow.setTitleActions(titleActions)
        val more = actionsOf(ActionIds.OPEN_IN_BROWSER, ActionIds.SETUP, ActionIds.GUIDE, ActionIds.COPY_DIAGNOSTICS, ActionIds.KEEP_RUNNING, ActionIds.IN_PROCESS_MODE)
        toolWindow.setAdditionalGearActions(DefaultActionGroup(titleActions + Separator.getInstance() + more))
    }
}
