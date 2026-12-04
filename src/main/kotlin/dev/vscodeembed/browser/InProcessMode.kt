package dev.vscodeembed.browser

import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.Notification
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
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.registry.Registry
import dev.vscodeembed.VsCodeEmbed
import java.util.concurrent.CopyOnWriteArrayList

/**
 * IntelliJ runs its embedded Chromium (JCEF) in a separate process by default. Every scroll event and every frame then
 * crosses a process boundary, and the panel scrolls sluggishly; it also can't have a native view. In-process mode
 * (IntelliJ's registry key [REGISTRY_KEY], needs a restart) scrolls smoothly; the TamaCat Web Browser plugin recommends
 * it for the same reason. It's an IDE-wide setting, so the plugin only offers it.
 */
object InProcessMode {

    private const val REGISTRY_KEY = "ide.browser.jcef.out-of-process.enabled"
    private const val SYSTEM_PROPERTY = "jcef.remote.enabled"
    private const val DONT_ASK = "dev.vscodeembed.inProcessMode.dontAsk"

    private val LOG = logger<InProcessMode>()

    /** Set on each project window that got the offer, so each window asks once. */
    private val OFFERED = Key.create<Boolean>("dev.vscodeembed.inProcessMode.offered")

    /** Offers on screen; answering one closes them all. */
    private val openOffers = CopyOnWriteArrayList<Notification>()

    @Volatile
    private var answered = false

    /** As IntelliJ decided at start-up: the system property `jcef.remote.enabled` if set, else the registry key. */
    internal fun isOutOfProcess(): Boolean = System.getProperty(SYSTEM_PROPERTY)?.toBoolean() ?: outOfProcessNextStart()

    /** The registry key (IntelliJ's default: true): what the next start uses. */
    private fun outOfProcessNextStart(): Boolean = runCatching { Registry.`is`(REGISTRY_KEY, true) }.getOrDefault(true)

    private fun registryValue(): String =
        runCatching { Registry.get(REGISTRY_KEY).asString() }.getOrElse { "unavailable (${it.javaClass.simpleName})" }

    /** When the panel opens: suggests in-process mode, unless it's on already or the user said no. */
    fun offer(project: Project) {
        val outOfProcess = isOutOfProcess()
        val dontAsk = PropertiesComponent.getInstance().getBoolean(DONT_ASK)
        LOG.info(
            "VS Code Embed: JCEF ${if (outOfProcess) "out-of-process" else "in-process"} " +
                "($REGISTRY_KEY=${registryValue()}, $SYSTEM_PROPERTY=${System.getProperty(SYSTEM_PROPERTY)})" +
                if (dontAsk) ", in-process offer turned off" else "",
        )
        if (!outOfProcess || dontAsk || answered || !outOfProcessNextStart() || project.getUserData(OFFERED) == true) return
        project.putUserData(OFFERED, true)

        val offer = NotificationGroupManager.getInstance()
            .getNotificationGroup(VsCodeEmbed.TIPS_NOTIFICATION_GROUP)
            .createNotification(
                "Smoother scrolling in VS Code Embed",
                "The IDE runs its embedded Chromium in a separate process, so the panel can't use a native view " +
                    "and scrolls slowly. In-process mode gives it a native view with smooth scrolling. " +
                    "It's an IDE-wide setting and takes effect after a restart.",
                NotificationType.INFORMATION,
            )
        offer.addAction(NotificationAction.createSimpleExpiring("Switch to in-process mode") {
            closeOffers()
            set(project, outOfProcess = false)
        })
        offer.addAction(NotificationAction.createSimpleExpiring("Don't show again") {
            closeOffers()
            PropertiesComponent.getInstance().setValue(DONT_ASK, true)
        })
        offer.whenExpired { openOffers.remove(offer) }
        openOffers += offer
        offer.notify(project)
    }

    private fun closeOffers() {
        answered = true
        openOffers.forEach(Notification::expire)
        openOffers.clear()
    }

    /** Sets IntelliJ's registry key and offers the restart it needs. */
    private fun set(project: Project?, outOfProcess: Boolean) {
        try {
            Registry.get(REGISTRY_KEY).setValue(outOfProcess)
        } catch (e: RuntimeException) {
            LOG.warn("VS Code Embed: couldn't change $REGISTRY_KEY", e)
            return
        }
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
