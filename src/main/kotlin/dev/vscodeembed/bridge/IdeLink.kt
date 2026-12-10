package dev.vscodeembed.bridge

import com.intellij.mcpserver.impl.McpServerService
import com.intellij.mcpserver.settings.McpServerSettings
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import dev.vscodeembed.server.VsCodeServer
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeText

/**
 * How the bridge in VS Code web finds this IDE. For each project that has the plugin's panel, the plugin writes
 * `~/.vscode-embed/ide/<hash of the project path>.json` with the address of this IDE's MCP server (its port can differ
 * from the default, e.g. with two IDEs running), this IDE's name, and [key]. The bridge reads the file for the folder
 * it has open (`bridge/lib/ide-link.js`).
 *
 * [key] is what the bridge shows to use the plugin's internal MCP tool. Other MCP clients (Claude Code among them) see
 * that tool in the IDE's list too; without the key they can't take the bridge's events away from it by mistake. The
 * file is readable only by you, like the token. It keeps well-behaved clients out; it isn't a defense against programs
 * running as you, which could do everything the bridge does anyway.
 */
internal object IdeLink {

    private val LOG = logger<IdeLink>()

    /** New in every IDE run. */
    val key: String by lazy { HexFormat.of().formatHex(ByteArray(16).also(SecureRandom()::nextBytes)) }

    /** Writes the project's file (replacing an older one). Blocking: call off the EDT. */
    fun write(project: Project) {
        val projectPath = project.basePath ?: return
        try {
            val file = fileFor(VsCodeServer.DIR, projectPath)
            file.parent.createDirectories()
            file.deleteIfExists()
            Files.createFile(file, *VsCodeServer.ownerOnly("rw-------"))
            file.writeText(json(mcpUrl(), key, ApplicationNamesInfo.getInstance().fullProductName, projectPath))
        } catch (e: IOException) {
            LOG.warn("Couldn't write the bridge's link file for $projectPath: ${e.message}")
        }
    }

    /** The project closed: its file goes. */
    fun remove(project: Project) {
        val projectPath = project.basePath ?: return
        try {
            fileFor(VsCodeServer.DIR, projectPath).deleteIfExists()
        } catch (e: IOException) {
            LOG.info("Couldn't remove the bridge's link file for $projectPath: ${e.message}")
        }
    }

    /**
     * This IDE's MCP server, for a streamable-HTTP client: the address it really listens on while it runs, else the
     * one its settings say it will use once it's turned on.
     */
    fun mcpUrl(): String {
        val running = runCatching { McpServerService.getInstance().takeIf { it.isRunning }?.serverStreamUrl }.getOrNull()
        if (!running.isNullOrBlank()) return running
        val port = runCatching { McpServerSettings.getInstance().mcpServerPort }.getOrDefault(DEFAULT_MCP_PORT)
        return "http://127.0.0.1:$port/stream"
    }

    /** Whether this IDE's MCP server is turned on. */
    fun mcpServerEnabled(): Boolean = runCatching { McpServerSettings.getInstance().enableMcpServer }.getOrDefault(true)

    fun fileFor(dir: Path, projectPath: String): Path = dir.resolve("ide").resolve(fileName(projectPath))

    /** `<first 16 hex digits of SHA-256(project path)>.json`; `bridge/lib/ide-link.js` computes the same. */
    fun fileName(projectPath: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(projectPath.toByteArray(Charsets.UTF_8))
        return HexFormat.of().formatHex(digest).take(16) + ".json"
    }

    fun json(mcpUrl: String, key: String, ide: String, projectPath: String): String =
        """{"mcpUrl":${jsonString(mcpUrl)},"key":${jsonString(key)},"ide":${jsonString(ide)},"project":${jsonString(projectPath)}}"""

    private const val DEFAULT_MCP_PORT = 64342
}
