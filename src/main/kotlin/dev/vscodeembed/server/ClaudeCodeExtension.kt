package dev.vscodeembed.server

import com.intellij.openapi.diagnostic.logger
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

/**
 * Anthropic's Claude Code extension in VS Code web. VS Code web keeps its own extensions, apart from desktop VS Code's,
 * and its Extensions view can't reach the marketplace from inside the panel (only local pages load there), so the setup
 * page installs it with VS Code's server command line instead.
 */
internal object ClaudeCodeExtension {

    private const val ID = "anthropic.claude-code"
    private const val INSTALL_TIMEOUT_S = 180L
    private val LOG = logger<ClaudeCodeExtension>()

    /** Whether VS Code web has it: a `~/.vscode-server/extensions/anthropic.claude-code-<version>[-<platform>]` folder. */
    fun isInstalled(): Boolean = runCatching {
        VsCodeBridge.EXTENSIONS_DIR.listDirectoryEntries("$ID-*").any { it.isDirectory() }
    }.getOrDefault(false)

    /**
     * Installs it from the marketplace into VS Code web. Needs VS Code web to have run once (its server command line
     * comes with the first start). Blocking: call off the EDT.
     *
     * @throws IOException with a message for the user if it didn't work
     */
    fun install() {
        val cli = VsCodeBridge.serverCli() ?: throw IOException("Start VS Code web once first.")
        val log = VsCodeServer.DIR.resolve("claude-code-install.log")
        val process = VsCodeServer.commandLine(cli, "--install-extension", ID)
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start()
        try {
            if (!process.waitFor(INSTALL_TIMEOUT_S, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw IOException("Installing Claude Code took too long. Details: $log")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while installing Claude Code", e)
        }
        if (process.exitValue() != 0 || !isInstalled()) {
            throw IOException("Couldn't install Claude Code (exit code ${process.exitValue()}). Details: $log")
        }
        LOG.info("Installed Claude Code into VS Code web")
    }
}
