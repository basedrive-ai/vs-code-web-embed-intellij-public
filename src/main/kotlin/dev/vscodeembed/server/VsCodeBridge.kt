package dev.vscodeembed.server

import com.intellij.openapi.diagnostic.logger
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes

/**
 * Installs VS Code Embed Bridge (the VS Code extension in `bridge/`, shipped inside this plugin as a .vsix) into VS Code
 * web, through VS Code's own server command line (`code-server --install-extension`), whenever this plugin's bridge
 * isn't the one installed: another version, or the same version with other code (a plugin built again without a new
 * version; VS Code replaces an extension installed from a .vsix of the version it has). That happens before VS Code's
 * page loads (see [VsCodeServer.ensureRunning]), so the page's extension host loads it.
 */
internal object VsCodeBridge {

    enum class Result { ALREADY_INSTALLED, INSTALLED, NO_SERVER_CLI_YET, FAILED }

    private val LOG = logger<VsCodeBridge>()
    private const val EXTENSION_ID = "vscodeembed.vscode-embed-bridge"
    private const val VSIX_RESOURCE = "/vscode-embed-bridge.vsix"

    /** Where a .vsix keeps the extension's files. */
    private const val VSIX_ROOT = "extension/"

    /** VS Code writes this file anew when it installs an extension: it isn't the .vsix's, byte for byte. */
    private const val MANIFEST = "package.json"
    private const val INSTALL_TIMEOUT_S = 90L

    private val HOME: Path = Path.of(System.getProperty("user.home"))
    internal val EXTENSIONS_DIR: Path = HOME.resolve(".vscode-server/extensions")
    private val SERVE_WEB_DIR: Path = HOME.resolve(".vscode/cli/serve-web")
    internal val INSTALL_LOG: Path = VsCodeServer.DIR.resolve("bridge-install.log")

    /** Installs the bridge unless this plugin's is installed already. Blocking: call off the EDT. */
    @Synchronized
    fun ensureInstalled(): Result {
        val version = pluginVersion
        val cli = serverCli()
        if (isInstalled(version)) return Result.ALREADY_INSTALLED
        // VS Code web has never run here: it downloads its server on first start
        cli ?: return Result.NO_SERVER_CLI_YET
        return try {
            val vsix = VsCodeServer.DIR.resolve("vscode-embed-bridge-$version.vsix")
            val bundled = VsCodeBridge::class.java.getResourceAsStream(VSIX_RESOURCE)
                ?: throw IOException("${VSIX_RESOURCE.removePrefix("/")} missing from the plugin")
            bundled.use { Files.copy(it, vsix, StandardCopyOption.REPLACE_EXISTING) }

            val process = VsCodeServer.commandLine(cli, "--install-extension", vsix.toString(), "--force")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(INSTALL_LOG.toFile()))
                .start()
            if (!process.waitFor(INSTALL_TIMEOUT_S, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw IOException("timed out")
            }
            if (process.exitValue() != 0 || !isInstalled(version)) {
                throw IOException("exit code ${process.exitValue()}, see $INSTALL_LOG")
            }
            LOG.info("Installed VS Code Embed Bridge $version into VS Code web")
            Result.INSTALLED
        } catch (e: IOException) {
            LOG.warn("Couldn't install VS Code Embed Bridge: ${e.message}")
            Result.FAILED
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            LOG.warn("Couldn't install VS Code Embed Bridge: interrupted")
            Result.FAILED
        }
    }

    /** Whether VS Code web has this version of the bridge, with the code this plugin comes with. */
    private fun isInstalled(version: String): Boolean {
        val installed = EXTENSIONS_DIR.resolve("$EXTENSION_ID-$version")
        if (!installed.resolve(MANIFEST).isRegularFile()) return false
        val bundled = VsCodeBridge::class.java.getResourceAsStream(VSIX_RESOURCE) ?: return true // nothing to install
        return try {
            bundled.use { hasCodeOf(it, installed) }
        } catch (e: IOException) {
            false
        }
    }

    /**
     * Whether the extension's folder [installed] has every file of the .vsix read from [vsix], with the same content
     * (but for [MANIFEST]). The version alone doesn't say: a plugin built twice with one version has two bridges of
     * that version, and VS Code web would keep running the first.
     */
    @Throws(IOException::class)
    internal fun hasCodeOf(vsix: InputStream, installed: Path): Boolean {
        ZipInputStream(vsix).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return true
                if (entry.isDirectory || !entry.name.startsWith(VSIX_ROOT)) continue
                val name = entry.name.removePrefix(VSIX_ROOT)
                if (name == MANIFEST) continue
                val file = installed.resolve(name)
                if (!file.isRegularFile() || !file.readBytes().contentEquals(zip.readBytes())) return false
            }
        }
    }

    /** The newest `~/.vscode/cli/serve-web/<commit>/bin/code-server` (`.cmd` on Windows), or null before VS Code web first ran. */
    internal fun serverCli(): Path? {
        if (!SERVE_WEB_DIR.isDirectory()) return null
        return try {
            SERVE_WEB_DIR.listDirectoryEntries()
                .map(VsCodeCli::serverCli)
                .filter(VsCodeCli::isRunnable)
                .maxByOrNull { lastModified(it) }
        } catch (e: IOException) {
            null
        }
    }

    private fun lastModified(path: Path): Long = try {
        path.getLastModifiedTime().toMillis()
    } catch (e: IOException) {
        0
    }

    /** This plugin's version, written into `build.properties` by the build: the bridge's version is the same. */
    internal val pluginVersion: String by lazy {
        val properties = java.util.Properties()
        VsCodeBridge::class.java.getResourceAsStream("/dev/vscodeembed/build.properties")?.use(properties::load)
        properties.getProperty("version") ?: "0.0.0"
    }
}
