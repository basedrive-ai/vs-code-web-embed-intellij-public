package dev.vscodeembed.browser

import com.intellij.ide.BrowserUtil
import com.intellij.ide.IdeEventQueue
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.util.Alarm
import com.intellij.util.ui.JBUI
import dev.vscodeembed.BridgeCommands
import dev.vscodeembed.Guide
import dev.vscodeembed.VsCodeEmbed
import dev.vscodeembed.bridge.BridgeEvents
import dev.vscodeembed.bridge.IdeLink
import dev.vscodeembed.server.ClaudeCodeExtension
import dev.vscodeembed.server.VsCodeServer
import dev.vscodeembed.server.vsCodeFolder
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyEvent
import java.io.IOException
import java.net.URLEncoder
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.SwingUtilities

/**
 * The content of the plugin's tool window: VS Code web in the IDE's embedded Chromium, or, while that can't be shown,
 * a page saying why ([SetupPage]): starting, the setup checklist, an error. Starts the server first if needed.
 */
class BrowserPanel(private val project: Project) : JPanel(CardLayout()), Disposable {

    /** What shows instead of VS Code: progress, errors, the setup checklist ([SetupPage]). */
    private val page = JPanel(BorderLayout())
    private var browser: JBCefBrowser? = null
    private var coverEditor: CoverEditor? = null
    private var links: LinkInterceptor? = null

    /** Reads VS Code's background colour for [SteadySize], which holds the browser. */
    private var pageBackground: PageBackground? = null

    /** Dev tool (see [FrameScripts]); null until the page is shown. */
    var frameScripts: FrameScripts? = null
        private set

    /**
     * The view as the bridge last reported it (see [setView]): `claude`, `split` or `editor`; null before its first
     * report.
     */
    @Volatile
    var view: String? = null
        private set

    /** Whether the Show Editor button shows pressed: you asked for the editor. */
    @Volatile
    var isEditorShown = false
        private set

    /** Whether the panel shows VS Code web now (not a progress, setup or error page). */
    @Volatile
    var isShowingVsCode = false
        private set

    /** Set by the bridge, possibly before the browser exists: whether Claude Code's file links open in the IDE. */
    @Volatile
    private var linksToIde: Boolean? = null

    /** The same, for [CoverEditor]. */
    @Volatile
    private var coverWanted: Boolean? = null

    /** VS Code web's address for this project, token included, once it runs. Never logged or shown. */
    @Volatile
    private var pageUrl: String? = null

    /** The checklist on screen, if one is; [watchSetup] compares the machine's state with it. */
    @Volatile
    private var shownSetup: Setup? = null

    @Volatile
    private var disposed = false

    /** Checks, while the checklist shows, whether a step has been done meanwhile. */
    private val setupWatch = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)

    /** When Chromium may be loaded into the IDE's process; [QuietStart.Stage.READY] from the start where that's safe. */
    private val quietStart = QuietStart(wait = QuietStart.applies())

    /** Samples the IDE for [quietStart] and looks whether it's time, while [startWanted]. */
    private val startWatch = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)

    /** VS Code web's page, ready to show as soon as Chromium may be loaded; null while none is. On the EDT. */
    private var awaited: String? = null

    /** The panel is on its way to showing VS Code web (not at a checklist or an error). On the EDT. */
    private var startWanted = false

    /** [startWatch] has a request under way. On the EDT. */
    private var startWatched = false

    init {
        // a margin all round, so VS Code doesn't touch the tool window's edges
        border = JBUI.Borders.empty(MARGIN)
        add(page, PAGE_CARD)
        startServerThenShow()
    }

    /** Reload button: starts the server again if it has gone away, then reloads the page. */
    fun reload() {
        val browser = browser
        if (browser != null && isShowingVsCode && VsCodeServer.getInstance().isRunning()) {
            browser.cefBrowser.reload()
        } else {
            startServerThenShow()
        }
    }

    /** ⚙ | Setup: the checklist, also when nothing is missing or the missing steps were skipped earlier. */
    fun showSetup() = startServerThenShow(alwaysChecklist = true)

    /**
     * ⚙ | Open in Browser: this project's VS Code web in the system browser, e.g. to sign in, or to install an
     * extension from the marketplace (neither can load inside the panel, which only shows local pages).
     */
    fun openInBrowser() {
        val url = pageUrl
        if (url != null && VsCodeServer.getInstance().isRunning()) BrowserUtil.browse(url) else notify("VS Code web isn't running yet.")
    }

    /** ⚙ | Copy Diagnostics: what a bug report needs, on the clipboard. */
    fun copyDiagnostics() {
        val layout = Diagnostics.layoutOf(isShowingVsCode, view)
        ApplicationManager.getApplication().executeOnPooledThread {
            val text = Diagnostics.format(Diagnostics.collect(project, layout))
            ui {
                CopyPasteManager.getInstance().setContents(StringSelection(text))
                notify("Diagnostics copied to the clipboard.")
            }
        }
    }

    /**
     * From the bridge: how it arranged VS Code's editor groups (bridge/lib/layout.js).
     * - `claude`: the editor group is a strip below Claude Code's, and [CoverEditor] draws Claude Code over it and
     *   over all else of VS Code.
     * - `split`: the editor shows beside Claude Code because it has something to look at (a diff, a preview).
     * - `editor`: the same, because you asked for it (Show Editor).
     */
    fun setView(mode: String) {
        view = mode
        isEditorShown = mode == EDITOR
        val cover = mode == CLAUDE
        coverWanted = cover
        ApplicationManager.getApplication().invokeLater({
            coverEditor?.setCover(cover)
            pageBackground?.read() // VS Code's theme may have changed meanwhile
        }, ModalityState.any())
    }

    /** The view buttons: asks the bridge to put the editor beside Claude Code (Show Editor), or back under it (Claude Code Only). */
    fun showEditor(show: Boolean) {
        isEditorShown = show // shown at once; the bridge confirms through [setView]
        val both = setOf(BridgeCommands.SHOW_EDITOR, BridgeCommands.HIDE_EDITOR)
        project.service<BridgeEvents>().post(if (show) BridgeCommands.SHOW_EDITOR else BridgeCommands.HIDE_EDITOR, both)
    }

    /** From the bridge: whether Claude Code's file links open in the IDE, straight from the panel ([LinkInterceptor]). */
    fun setLinksToIde(toIde: Boolean) {
        linksToIde = toIde
        ApplicationManager.getApplication().invokeLater({ links?.setEnabled(toIde) }, ModalityState.any())
    }

    /** Stops VS Code web and starts it again, then reloads the page. */
    fun restartServer() {
        showPage(SetupPage.message("Restarting VS Code web …", busy = true))
        val app = ApplicationManager.getApplication()
        app.executeOnPooledThread {
            VsCodeServer.getInstance().stop()
            ui { startServerThenShow() }
        }
    }

    /**
     * Checks the setup, starts VS Code web if needed (the first time, it downloads its server), and shows it; or shows
     * what's missing ([SetupPage.checklist]; always, with [alwaysChecklist]), or what went wrong.
     */
    private fun startServerThenShow(alwaysChecklist: Boolean = false) {
        showPage(SetupPage.message("Starting VS Code web …", busy = true))
        watchStart() // meanwhile: by the time VS Code web runs, it's mostly known whether the IDE is quiet
        ApplicationManager.getApplication().executeOnPooledThread {
            val before = Setup.check()
            if (!before.vsCode) {
                ui { showChecklist(before, url = null) }
                return@executeOnPooledThread
            }
            IdeLink.write(project) // where the bridge finds this IDE: before VS Code web loads
            val url = try {
                var downloadPage: SetupPage.DownloadPage? = null // the EDT's
                val base = VsCodeServer.getInstance().ensureRunning { download ->
                    ui {
                        val shown = downloadPage ?: SetupPage.DownloadPage().also { downloadPage = it; showPage(it.component) }
                        shown.show(download)
                    }
                }
                "$base/?${folderParam()}tkn=${encode(VsCodeServer.token())}"
            } catch (e: IOException) {
                ui { showError("Couldn't start VS Code web. ${e.message.orEmpty()}") }
                return@executeOnPooledThread
            }
            pageUrl = url
            val setup = Setup.check()
            ui { if (alwaysChecklist || setup.needsAttention) showChecklist(setup, url) else show(url) }
        }
    }

    /** The setup checklist; [url] null while VS Code web can't run yet. */
    private fun showChecklist(setup: Setup, url: String?) {
        startWanted = false
        showPage(SetupPage.checklist(
            setup,
            openMcpSettings = {
                openMcpSettings()
                startServerThenShow() // the dialog is modal: once it's closed, go on if that was the last step
            },
            onInstallClaude = ::installClaudeCode,
            onCheckAgain = { startServerThenShow(alwaysChecklist = true) },
            onContinue = url?.let { { setup.skipMissing(); show(it) } },
            onGuide = { Guide.open(project) },
        ))
        shownSetup = setup
        watchSetup(setup)
    }

    /**
     * While the checklist [shown] is on screen: looks every [SETUP_WATCH_MS] whether the machine's state still matches
     * it, and if not (Visual Studio Code got installed, the MCP server turned on, …) goes on from there, so nobody has
     * to find and press Check Again.
     */
    private fun watchSetup(shown: Setup) {
        setupWatch.cancelAllRequests()
        setupWatch.addRequest({
            if (disposed || shownSetup !== shown) return@addRequest
            if (Setup.check() == shown) watchSetup(shown) else ui { if (shownSetup === shown) startServerThenShow() }
        }, SETUP_WATCH_MS)
    }

    /** The IDE's MCP Server settings page, found by its id (its name is translated in localized IDEs). */
    private fun openMcpSettings() {
        ShowSettingsUtil.getInstance().showSettingsDialog(
            project,
            { configurable -> (configurable as? SearchableConfigurable)?.id == MCP_SETTINGS_ID },
            null,
        )
    }

    private fun installClaudeCode() {
        showPage(SetupPage.message("Installing Claude Code into VS Code web (about a minute) …", busy = true))
        ApplicationManager.getApplication().executeOnPooledThread {
            val error = try {
                ClaudeCodeExtension.install()
                null
            } catch (e: IOException) {
                e.message.orEmpty()
            }
            ui { if (error == null) startServerThenShow() else showError(error) }
        }
    }

    private fun showError(message: String) {
        startWanted = false
        showPage(SetupPage.message(message, busy = false, listOf(
            SetupPage.Action("Try Again") { startServerThenShow() },
            SetupPage.Action("Show Setup", ::showSetup),
            SetupPage.Action("Copy Diagnostics", ::copyDiagnostics),
            SetupPage.Action("Guide") { Guide.open(project) },
        )))
    }

    /** On the EDT: shows [content] in place of VS Code (which keeps running, hidden). */
    private fun showPage(content: JComponent) {
        awaited = null
        shownSetup = null
        isShowingVsCode = false
        page.removeAll()
        page.add(content)
        (layout as CardLayout).show(this, PAGE_CARD)
        revalidate()
        repaint()
    }

    /** VS Code web opens this project's folder, so Claude Code works in the same project. */
    private fun folderParam(): String = project.basePath?.let { "folder=${encode(vsCodeFolder(it))}&" }.orEmpty()

    /**
     * On the EDT: creates the browser the first time, then only loads [url]. The first time in a run of the IDE, with
     * Chromium to be loaded into the IDE's own process, not before the IDE is quiet ([QuietStart]).
     */
    private fun show(url: String) {
        if (disposed) return
        if (browser == null && quietStart.stage != QuietStart.Stage.READY) {
            showWaiting(url)
            startChromiumIfTime()
            return
        }
        awaited = null
        shownSetup = null
        isShowingVsCode = true
        this.browser?.let {
            it.loadURL(url)
            (layout as CardLayout).show(this, BROWSER_CARD)
            return
        }
        val browser = JBCefBrowser.createBuilder()
            .setUrl(url) // the native browser is created when shown: after the guard below is installed
            .setEnableOpenDevToolsMenuItem(false)
            // A native view: Chromium gets the Mac's scroll gestures itself. The IDE allows it only with JCEF
            // in-process (see InProcessMode); out of process it falls back to off-screen rendering by itself.
            .setOffScreenRendering(false)
            .build()
        this.browser = browser
        Disposer.register(this, browser)
        InProcessMode.applyDefault(project)

        // no room for Claude Code's panel under the cover: the bridge closes what takes it (VS Code's side bars)
        val coverEditor = CoverEditor(browser) { project.service<BridgeEvents>().post(BridgeCommands.MAKE_ROOM) }
            .also { this.coverEditor = it }
        val links = LinkInterceptor(project, browser).also { this.links = it }
        frameScripts = FrameScripts(browser) // idle unless the dev tools are on (FrameScripts.enabled)
        coverWanted?.let(coverEditor::setCover)
        linksToIde?.let(links::setEnabled)
        LocalOnly.install(browser) { blocked ->
            ApplicationManager.getApplication().invokeLater { Notices.notLocal(project, blocked) }
        }
        PopupHandler.install(browser) { target ->
            // no tabs: links that open a new window open here; others (e.g. a sign-in page) offer the system browser
            if (LocalOnly.isAllowedNavigation(target)) browser.loadURL(target) else Notices.notLocal(project, target)
        }
        sendKeysToPage(browser)
        // a native view takes the mouse from the IDE's notifications over it
        if (!browser.isOffScreenRendering) MouseOverBrowser(browser.component, this)

        // a new size only once a resize has stopped: Chromium lays the page out once, not for every step of a drag
        val steadySize = SteadySize(browser.component, nativeView = !browser.isOffScreenRendering)
        pageBackground = PageBackground(browser, steadySize::setPageBackground)
        add(steadySize, BROWSER_CARD)
        (layout as CardLayout).show(this, BROWSER_CARD)
        revalidate()
        repaint()
    }

    /** On the EDT: says what [url] waits for, and keeps it for [startChromiumIfTime]. */
    private fun showWaiting(url: String) {
        showPage(
            if (quietStart.stage == QuietStart.Stage.WAITING) {
                SetupPage.message("Waiting for the IDE to finish starting …", busy = true, listOf(
                    SetupPage.Action("Show Now") { startChromiumIfTime(asked = true) },
                ))
            } else {
                SetupPage.message("Starting Chromium …", busy = true)
            },
        )
        awaited = url
        watchStart()
    }

    /**
     * On the EDT: starts Chromium if a page waits for it and the IDE is quiet (or it has waited long enough, or was
     * [asked]), and shows the page once Chromium is in. See [QuietStart].
     */
    private fun startChromiumIfTime(asked: Boolean = false) {
        if (disposed) return
        val before = quietStart.stage
        val start = quietStart.advance(
            System.nanoTime() / 1_000_000, wanted = awaited != null,
            started = QuietStart.isStarted(), loaded = QuietStart.isLoaded(), asked = asked,
        )
        if (start) {
            LOG.info(
                "Claude Code GUI: loading Chromium into the IDE's process: ${quietStart.reason}, " +
                    "${quietStart.waitedMs} ms after VS Code web was ready (${quietStart.latest})",
            )
            QuietStart.start()
        }
        val url = awaited ?: return
        when (quietStart.stage) {
            QuietStart.Stage.READY -> show(url)
            QuietStart.Stage.LOADING -> if (before != QuietStart.Stage.LOADING) showWaiting(url)
            QuietStart.Stage.WAITING -> Unit
        }
    }

    /** On the EDT: keeps [quietStart] sampled and looked at, until the browser can be created or nothing wants it. */
    private fun watchStart() {
        startWanted = true
        if (startWatched || quietStart.stage == QuietStart.Stage.READY) return
        startWatched = true
        quietStart.forget()
        project.service<ProjectSetup>().watch()
        watchStartAgain()
    }

    private fun watchStartAgain() {
        val waiting = quietStart.stage == QuietStart.Stage.WAITING
        startWatch.addRequest({
            if (disposed) return@addRequest
            if (waiting) quietStart.add(QuietStart.sample(project))
            ui {
                startChromiumIfTime()
                if (startWanted && quietStart.stage != QuietStart.Stage.READY) watchStartAgain() else startWatched = false
            }
        }, if (waiting) QuietStart.SAMPLE_MS else QuietStart.LOADING_POLL_MS)
    }

    /**
     * While the page has focus, keys go to it (Cmd/Ctrl+P, Cmd/Ctrl+Shift+P, Esc, …) instead of the IDE's keymap, except
     * [IDE_ACTIONS_KEPT].
     */
    private fun sendKeysToPage(browser: JBCefBrowser) {
        // Non-locked: handing a key to the browser needs no read or write access to the IDE's model.
        IdeEventQueue.getInstance().addDispatcher(object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean {
                val key = e as? KeyEvent ?: return false
                val target = key.source as? Component ?: return false
                if (!SwingUtilities.isDescendingFrom(target, browser.component) || keptForIde(key)) return false
                KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(target, key)
                return true
            }
        }, this)
    }

    /** Runs [block] on the EDT, unless the panel is gone by then. */
    private fun ui(block: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({ if (!disposed) block() }, ModalityState.any())
    }

    private fun notify(text: String) {
        NotificationGroupManager.getInstance().getNotificationGroup(VsCodeEmbed.NOTIFICATION_GROUP)
            .createNotification(text, NotificationType.INFORMATION)
            .notify(project)
    }

    /** The browser, the alarms and the key dispatcher are child disposables, released with this panel. */
    override fun dispose() {
        disposed = true
        ApplicationManager.getApplication().executeOnPooledThread { IdeLink.remove(project) }
    }

    companion object {
        private val LOG = logger<BrowserPanel>()

        /** The views the bridge reports (bridge/lib/layout.js). */
        const val CLAUDE = "claude"
        const val SPLIT = "split"
        const val EDITOR = "editor"
        val VIEWS = setOf(CLAUDE, SPLIT, EDITOR)

        /** Space between VS Code and the tool window's edges, on every side (scaled with the IDE's zoom). */
        private const val MARGIN = 8

        private const val SETUP_WATCH_MS = 2000

        private const val PAGE_CARD = "page"
        private const val BROWSER_CARD = "browser"

        /** The id of the IDE's Settings | Tools | MCP Server page (from the MCP Server plugin's plugin.xml). */
        private const val MCP_SETTINGS_ID = "com.intellij.mcpserver.settings"

        /** IDE actions whose shortcuts still work while the browser has focus, so you can get back to the IDE. */
        private val IDE_ACTIONS_KEPT = setOf("HideActiveWindow", "JumpToLastWindow")

        /** The panel in the plugin's tool window in [project], if it shows one. Call on the EDT. */
        fun of(project: Project?): BrowserPanel? {
            if (project == null) return null
            val window = ToolWindowManager.getInstance(project).getToolWindow(VsCodeEmbed.TOOL_WINDOW_ID) ?: return null
            return window.contentManager.contents.firstNotNullOfOrNull { it.component as? BrowserPanel }
        }

        private fun encode(s: String): String = URLEncoder.encode(s, Charsets.UTF_8)

        private fun keptForIde(e: KeyEvent): Boolean =
            e.id == KeyEvent.KEY_PRESSED &&
                KeymapManager.getInstance().activeKeymap
                    .getActionIds(KeyStroke.getKeyStrokeForEvent(e))
                    .any { it in IDE_ACTIONS_KEPT }
    }
}
