package dev.vscodeembed.browser

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import dev.vscodeembed.bridge.IdeLink
import dev.vscodeembed.server.ClaudeCodeExtension
import dev.vscodeembed.server.Download
import dev.vscodeembed.server.VsCodeCli
import dev.vscodeembed.server.VsCodeServer
import java.awt.GridBagLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.ScrollPaneConstants

/** What VS Code Embed needs, as found on this machine. Checking reads files and settings only: call it off the EDT. */
internal data class Setup(val vsCode: Boolean, val mcpServer: Boolean, val claudeCode: Boolean) {

    /** How many of the three are in place. */
    val ready: Int
        get() = listOf(vsCode, mcpServer, claudeCode).count { it }

    /** Missing steps the user hasn't chosen to go on without. VS Code can't be skipped: nothing works without it. */
    val needsAttention: Boolean
        get() = !vsCode || (!mcpServer && MCP !in skipped()) || (!claudeCode && CLAUDE !in skipped())

    /** "Continue": don't stop at the steps missing now again (they still show if VS Code goes missing). */
    fun skipMissing() {
        val now = skipped() + listOfNotNull(MCP.takeIf { !mcpServer }, CLAUDE.takeIf { !claudeCode })
        PropertiesComponent.getInstance().setValue(SKIPPED_KEY, now.joinToString(","))
    }

    companion object {
        private const val MCP = "mcp"
        private const val CLAUDE = "claude"
        private const val SKIPPED_KEY = "dev.vscodeembed.setup.skipped"

        fun check() = Setup(
            vsCode = VsCodeCli.find() != null || VsCodeServer.getInstance().isRunning(),
            mcpServer = IdeLink.mcpServerEnabled(),
            claudeCode = ClaudeCodeExtension.isInstalled(),
        )

        private fun skipped(): Set<String> =
            PropertiesComponent.getInstance().getValue(SKIPPED_KEY).orEmpty().split(',').filter { it.isNotBlank() }.toSet()
    }
}

/** The pages the panel shows instead of VS Code: progress, errors, and the setup checklist. Theme colors throughout. */
internal object SetupPage {

    const val VS_CODE_DOWNLOAD = "https://code.visualstudio.com/download"

    /** A button on a page. */
    class Action(val text: String, val run: () -> Unit)

    /** A short message: with a spinner while something is under way ([busy]), else a warning icon; then [actions]. */
    fun message(text: String, busy: Boolean, actions: List<Action> = emptyList()): JComponent = centered(panel {
        row {
            icon(if (busy) AnimatedIcon.Default.INSTANCE else AllIcons.General.Warning)
            text(text, maxLineLength = LINE)
        }
        if (actions.isNotEmpty()) {
            row { for (action in actions) button(action.text) { action.run() } }
        }
    })

    /**
     * The page for VS Code web's first-time download, which can take five minutes with nothing else to see. It says
     * how far the download is ([show]), whose software it is and who downloads it (Microsoft's, VS Code itself: not
     * this plugin), that it happens once, how long it takes, and that there is nothing to do but wait.
     */
    class DownloadPage {
        private val bar = JProgressBar(0, 100).apply { isIndeterminate = true }
        private val status = JBLabel(downloadStatus(null))

        val component: JComponent = centered(panel {
            row { label("Downloading VS Code web").applyToComponent { font = JBFont.h3().asBold() } }
            row { cell(bar).align(AlignX.FILL) }
            row { cell(status) }
            row { text(DOWNLOAD_WHOSE, maxLineLength = LINE) }.topGap(TopGap.SMALL)
            row { text(DOWNLOAD_WAIT, maxLineLength = LINE) }
        })

        /** How far the download is now; null: VS Code hasn't said (yet, or at all: a server started without `--log trace`). */
        fun show(download: Download?) {
            val percent = download?.percent
            bar.isIndeterminate = download == null || percent == null || download.complete // unpacking has no measure
            if (percent != null) bar.value = percent
            status.text = downloadStatus(download)
        }
    }

    internal const val DOWNLOAD_WHOSE = "This is Visual Studio Code's own web version (VS Code Server), made by Microsoft. " +
        "Your VS Code is downloading it itself, from Microsoft's servers. It is not VS Code Embed's software: the " +
        "plugin only asked VS Code to start it, and downloads nothing of its own."
    internal const val DOWNLOAD_WAIT = "This happens once and takes a few minutes, often 3 to 5 depending on your " +
        "connection. There is nothing you need to do: Claude Code opens here by itself when it is done, and you can " +
        "go on working in the IDE meanwhile."

    /** The line under the progress bar. */
    internal fun downloadStatus(download: Download?): String {
        if (download == null) return "Starting the download …"
        val done = megabytes(download.done)
        val percent = download.percent ?: return "$done MB so far"
        if (download.complete) return "Downloaded ${megabytes(download.total)} MB. Unpacking …"
        return "$percent% · $done of ${megabytes(download.total)} MB"
    }

    private fun megabytes(bytes: Long): Long = bytes / (1024 * 1024)

    /**
     * The checklist: each step done or not, with what to do about it. The panel checks again by itself every couple
     * of seconds, so a step turns green as soon as it's done. [onInstallClaude], [onCheckAgain] and [onContinue]
     * (null: can't continue yet) come from the panel; [openMcpSettings] opens the IDE's MCP Server page; [onGuide]
     * opens the guide that comes with the plugin, in the IDE's editor.
     */
    fun checklist(
        setup: Setup,
        openMcpSettings: () -> Unit,
        onInstallClaude: () -> Unit,
        onCheckAgain: () -> Unit,
        onContinue: (() -> Unit)?,
        onGuide: () -> Unit,
    ): JComponent = centered(panel {
        val ide = ApplicationNamesInfo.getInstance().fullProductName
        row { label("Set up VS Code Embed").applyToComponent { font = JBFont.h2() } }
        row {
            text(
                if (setup.ready == 3) "Everything is in place." else "${setup.ready} of 3 ready. Each is needed once; this " +
                    "page updates by itself when a step is done.",
                maxLineLength = LINE,
            )
        }

        var number = 0
        fun step(done: Boolean, title: String, detail: String, action: Action?) {
            number++
            row {
                icon(if (done) AllIcons.General.InspectionsOK else AllIcons.General.Warning)
                label("$number. $title").bold()
            }.topGap(TopGap.SMALL)
            indent {
                row { text(detail, maxLineLength = LINE) }
                if (!done && action != null) row { button(action.text) { action.run() } }
            }
        }

        step(
            setup.vsCode, "Visual Studio Code",
            if (setup.vsCode) "Installed." else "Not found. VS Code Embed runs VS Code web from your Visual Studio Code " +
                "installation. Install it; this page notices when it's there.",
            Action("Download Visual Studio Code") { BrowserUtil.browse(VS_CODE_DOWNLOAD) },
        )
        step(
            setup.mcpServer, "$ide's MCP server",
            if (setup.mcpServer) "On." else "Off. Through it, Claude's file links open in $ide's editor and Claude " +
                "sees the file you're in. In the settings page that opens, tick <b>Enable MCP Server</b>, confirm, " +
                "and press OK.",
            Action("Open MCP Server Settings", openMcpSettings),
        )
        step(
            setup.claudeCode, "Claude Code in VS Code web",
            when {
                setup.claudeCode -> "Installed. You sign in once, in the panel."
                !setup.vsCode -> "After Visual Studio Code: VS Code web keeps its own extensions."
                else -> "VS Code web keeps its own extensions, apart from desktop VS Code's. This installs Anthropic's " +
                    "Claude Code extension into it (about a minute); then you sign in once, in the panel."
            },
            Action("Install Claude Code", onInstallClaude).takeIf { setup.vsCode },
        )

        row {
            if (onContinue != null) {
                button(if (setup.ready == 3) "Open VS Code Embed" else "Continue Anyway") { onContinue() }
            }
            button("Check Again") { onCheckAgain() }
            link("Step-by-step guide") { onGuide() }
        }.topGap(TopGap.MEDIUM)
    })

    /** [content] in the middle of the panel, scrolling when the panel is small. */
    private fun centered(content: JComponent): JComponent {
        content.border = JBUI.Borders.empty(16)
        val middle = JPanel(GridBagLayout()).apply { add(content) }
        return JBScrollPane(middle).apply {
            border = JBUI.Borders.empty()
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        }
    }

    /** Characters per line of text: fits a tool window of the usual width. */
    private const val LINE = 60
}
