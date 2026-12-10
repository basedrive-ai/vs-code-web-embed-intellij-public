package dev.vscodeembed.browser

import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import dev.vscodeembed.VsCodeEmbed

/** Balloons: addresses the localhost-only browser refuses to load, and VS Code web not being connected to the IDE. */
internal object Notices {

    private val WEB_URL = Regex("^https?://.*", RegexOption.IGNORE_CASE)

    /** Says that [what] isn't on this machine; for a web address, offers to open it in the system browser. */
    fun notLocal(project: Project?, what: String?) {
        val shown = StringUtil.escapeXmlEntities(StringUtil.shortenTextWithEllipsis(what.toString(), 80, 20))
        val notification = NotificationGroupManager.getInstance()
            .getNotificationGroup(VsCodeEmbed.NOTIFICATION_GROUP)
            .createNotification(
                "Claude Code GUI only opens local pages",
                "$shown is not on this machine (localhost / 127.0.0.1).",
                NotificationType.WARNING,
            )
        if (what != null && WEB_URL.matches(what)) {
            notification.addAction(NotificationAction.createSimpleExpiring("Open in system browser") { BrowserUtil.browse(what) })
        }
        notification.notify(project)
    }

    /** Add to Claude Code didn't arrive: VS Code web isn't connected to this IDE. Offers the setup checklist. */
    fun notConnected(project: Project) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(VsCodeEmbed.NOTIFICATION_GROUP)
            .createNotification(
                "Claude Code hasn't received it",
                "VS Code web isn't connected to the IDE. Check that the IDE's MCP server is on (Setup), or reload the panel.",
                NotificationType.WARNING,
            )
            .addAction(NotificationAction.createSimpleExpiring("Show Setup") { BrowserPanel.of(project)?.showSetup() })
            .addAction(NotificationAction.createSimpleExpiring("Reload") { BrowserPanel.of(project)?.reload() })
            .notify(project)
    }
}
