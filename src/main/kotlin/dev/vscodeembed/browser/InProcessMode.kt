package dev.vscodeembed.browser

import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import dev.vscodeembed.VsCodeEmbed

/**
 * IntelliJ runs its embedded Chromium (JCEF) in a separate process by default. Every scroll event and every frame then
 * crosses a process boundary, and the panel scrolls sluggishly; it also can't have a native view. In-process mode
 * (IntelliJ's registry key [REGISTRY_KEY], needs a restart) scrolls smoothly; the TamaCat Web Browser plugin recommends
 * it for the same reason.
 *
 * In-process mode is what the plugin starts with: the first time its panel opens in an IDE that runs Chromium out
 * of process, the plugin turns the key and says so ([applyDefault]), with **Restart IDE** and **Keep Out-of-Process
 * Mode** on the notification. It is an IDE-wide setting, so that happens once per IDE: whatever the key is set to
 * afterwards, by the notification, the ⚙ toggle ([Toggle]) or in the IDE's Registry, is left alone.
 */
object InProcessMode {

    private const val REGISTRY_KEY = "ide.browser.jcef.out-of-process.enabled"
    private const val SYSTEM_PROPERTY = "jcef.remote.enabled"

    /** Set once the plugin has turned the key by itself, or found nothing to turn: it doesn't do so a second time. */
    private const val DEFAULT_APPLIED = "dev.vscodeembed.inProcessMode.defaultApplied"

    /**
     * Set by "Don't show again" on the offer that 1.0.0-beta.1 showed in place of switching by itself: whoever
     * pressed it chose to stay out of process.
     */
    private const val DECLINED = "dev.vscodeembed.inProcessMode.dontAsk"

    private val LOG = logger<InProcessMode>()

    /** As IntelliJ decided at start-up: the system property `jcef.remote.enabled` if set, else the registry key. */
    internal fun isOutOfProcess(): Boolean = System.getProperty(SYSTEM_PROPERTY)?.toBoolean() ?: outOfProcessNextStart()

    /** The registry key (IntelliJ's default: true): what the next start uses. */
    private fun outOfProcessNextStart(): Boolean = runCatching { Registry.`is`(REGISTRY_KEY, true) }.getOrDefault(true)

    private fun registryValue(): String =
        runCatching { Registry.get(REGISTRY_KEY).asString() }.getOrElse { "unavailable (${it.javaClass.simpleName})" }

    /**
     * Whether the plugin turns the key by itself now. Not a second time ([appliedBefore]), not for someone who said no
     * to the earlier offer ([declined]), not where the key is off already, and not where the system property decides
     * ([propertySet]): the key would change nothing there.
     */
    internal fun defaultApplies(appliedBefore: Boolean, declined: Boolean, outOfProcessNextStart: Boolean, propertySet: Boolean): Boolean =
        !appliedBefore && !declined && outOfProcessNextStart && !propertySet

    /** When the panel opens: in an IDE that never had the plugin's default, turns in-process mode on and says so. */
    fun applyDefault(project: Project) {
        val properties = PropertiesComponent.getInstance()
        val appliedBefore = properties.getBoolean(DEFAULT_APPLIED)
        val declined = properties.getBoolean(DECLINED)
        val property = System.getProperty(SYSTEM_PROPERTY)
        LOG.info(
            "Claude Code GUI: JCEF ${if (isOutOfProcess()) "out-of-process" else "in-process"} " +
                "($REGISTRY_KEY=${registryValue()}, $SYSTEM_PROPERTY=$property)" +
                if (declined) ", in-process mode declined earlier" else "",
        )
        if (appliedBefore) return
        properties.setValue(DEFAULT_APPLIED, true)
        if (!defaultApplies(appliedBefore, declined, outOfProcessNextStart(), propertySet = property != null)) return
        if (!setKey(outOfProcess = false)) return
        LOG.info("Claude Code GUI: turned on in-process mode ($REGISTRY_KEY=false), its default; it takes effect after a restart")
        NotificationGroupManager.getInstance()
            .getNotificationGroup(VsCodeEmbed.TIPS_NOTIFICATION_GROUP)
            .createNotification(
                "Claude Code GUI: Chromium in-process mode",
                "Claude Code GUI has turned on in-process mode for the IDE's embedded Chromium: its panel then has a " +
                    "native view and scrolls smoothly. It's an IDE-wide setting and takes effect after a restart.",
                NotificationType.INFORMATION,
            )
            .addAction(NotificationAction.createSimpleExpiring("Restart IDE") { ApplicationManager.getApplication().restart() })
            .addAction(NotificationAction.createSimpleExpiring("Keep Out-of-Process Mode") { setKey(outOfProcess = true) })
            .notify(project)
    }

    /** Sets IntelliJ's registry key. False if the IDE doesn't let it. */
    private fun setKey(outOfProcess: Boolean): Boolean = try {
        Registry.get(REGISTRY_KEY).setValue(outOfProcess)
        true
    } catch (e: RuntimeException) {
        LOG.warn("Claude Code GUI: couldn't change $REGISTRY_KEY", e)
        false
    }

    /** Sets IntelliJ's registry key and offers the restart it needs. */
    private fun set(project: Project?, outOfProcess: Boolean) {
        PropertiesComponent.getInstance().setValue(DEFAULT_APPLIED, true) // a choice of your own: the default is done with
        if (!setKey(outOfProcess)) return
        NotificationGroupManager.getInstance()
            .getNotificationGroup(VsCodeEmbed.NOTIFICATION_GROUP)
            .createNotification(
                if (outOfProcess) "Chromium: out-of-process mode" else "Chromium: in-process mode",
                "Takes effect after the IDE restarts.",
                NotificationType.INFORMATION,
            )
            .addAction(NotificationAction.createSimpleExpiring("Restart IDE") { ApplicationManager.getApplication().restart() })
            .notify(project)
    }

    /** Gear menu: Chromium in-process mode on/off. */
    class Toggle : ToggleAction(), DumbAware {
        override fun getActionUpdateThread() = ActionUpdateThread.BGT

        override fun isSelected(e: AnActionEvent) = !outOfProcessNextStart()

        override fun setSelected(e: AnActionEvent, state: Boolean) = set(e.project, outOfProcess = !state)
    }
}
