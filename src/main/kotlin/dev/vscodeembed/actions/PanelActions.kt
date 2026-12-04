package dev.vscodeembed.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import dev.vscodeembed.Guide
import dev.vscodeembed.browser.BrowserPanel
import dev.vscodeembed.server.VsCodeServer

// The VS Code Embed panel's actions: in its title bar, its ⚙ menu, and Find Action. Their text, description and icon
// come from plugin.xml.

/** An action on the project's [BrowserPanel]; disabled while there is none. */
abstract class PanelAction : DumbAwareAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = BrowserPanel.of(e.project) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        BrowserPanel.of(e.project)?.let(::perform)
    }

    protected abstract fun perform(panel: BrowserPanel)
}

/** Reloads the page (and starts VS Code web if it isn't running). */
class ReloadAction : PanelAction() {
    override fun perform(panel: BrowserPanel) = panel.reload()
}

/** Stops VS Code web and starts it again, for when it hangs. Ends terminals and Claude tasks running in it. */
class RestartAction : PanelAction() {
    override fun perform(panel: BrowserPanel) = panel.restartServer()
}

/** The setup checklist, also when nothing is missing: what VS Code Embed needs and whether it's there. */
class SetupAction : PanelAction() {
    override fun perform(panel: BrowserPanel) = panel.showSetup()
}

/** This project's VS Code web in the system browser: for sign-in pages and the extension marketplace. */
class OpenInBrowserAction : PanelAction() {
    override fun perform(panel: BrowserPanel) = panel.openInBrowser()
}

/** Copies what a bug report needs: versions, what is installed and running, where the logs are. */
class CopyDiagnosticsAction : PanelAction() {
    override fun perform(panel: BrowserPanel) = panel.copyDiagnostics()
}

/** Another Claude Code conversation, in a tab of its own beside the ones that are open. */
class NewClaudeTabAction : PanelAction() {

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = BrowserPanel.of(e.project)?.isShowingVsCode == true
    }

    override fun perform(panel: BrowserPanel) = panel.newClaudeTab()
}

/**
 * VS Code's editor beside Claude Code's tabs: pressed, it stays there; not pressed, it is out of sight, and shows by
 * itself while it has something to look at (an edit Claude proposes, a preview). The bridge arranges VS Code and
 * reports the view back through [BrowserPanel.setView].
 */
class ShowEditorAction : ToggleAction(), DumbAware {

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun isSelected(e: AnActionEvent) = BrowserPanel.of(e.project)?.isEditorShown == true

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        BrowserPanel.of(e.project)?.showEditor(state)
    }

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabled = BrowserPanel.of(e.project)?.isShowingVsCode == true
    }
}

/**
 * ⚙ menu: leave VS Code web running when the IDE quits, so terminals and Claude tasks in it survive an IDE restart.
 * Restart VS Code Web still stops it.
 */
class KeepRunningAction : ToggleAction(), DumbAware {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun isSelected(e: AnActionEvent) = VsCodeServer.getInstance().keepRunning

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        VsCodeServer.getInstance().keepRunning = state
    }
}

/**
 * ⚙ menu and Find Action: the [Guide] (setting up, everyday use, troubleshooting) in an editor tab. It needs no
 * panel: it is also for when the panel doesn't come up.
 */
class GuideAction : DumbAwareAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let(Guide::open)
    }
}
