package dev.vscodeembed.server

import com.intellij.openapi.util.SystemInfo
import java.nio.file.Path
import kotlin.io.path.isExecutable
import kotlin.io.path.isRegularFile

/** The operating systems the plugin knows VS Code's install locations for. */
enum class Os {
    MAC, WINDOWS, LINUX;

    companion object {
        val current: Os
            get() = when {
                SystemInfo.isWindows -> WINDOWS
                SystemInfo.isMac -> MAC
                else -> LINUX
            }
    }
}

/** Where to find VS Code's command line, on each OS. */
object VsCodeCli {

    /**
     * Where VS Code's `code` command can be, in order: the usual install locations for [os], then the folders on PATH.
     * [env] gives environment variables (HOME-like ones on Windows, and PATH). As text, written the way [os] writes
     * paths: the list is the same on whatever system it is made (for the tests).
     */
    fun candidates(os: Os, home: String, env: (String) -> String?): List<String> {
        val known = when (os) {
            Os.MAC -> listOf(
                "/usr/local/bin/code",
                "/opt/homebrew/bin/code",
                "/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code",
                "$home/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code",
            )
            Os.WINDOWS -> listOfNotNull(
                env("LOCALAPPDATA")?.let { "$it\\Programs\\Microsoft VS Code\\bin\\code.cmd" }, // user install (default)
                env("ProgramFiles")?.let { "$it\\Microsoft VS Code\\bin\\code.cmd" }, // system install
                env("ProgramFiles(x86)")?.let { "$it\\Microsoft VS Code\\bin\\code.cmd" },
            )
            Os.LINUX -> listOf(
                "/usr/bin/code", // .deb / .rpm
                "/usr/share/code/bin/code",
                "/snap/bin/code", // Snap
                "/usr/local/bin/code",
                "/opt/visual-studio-code/bin/code", // Arch (AUR)
                "$home/.local/bin/code",
            )
        }
        val command = if (os == Os.WINDOWS) "code.cmd" else "code"
        val onPath = env("PATH").orEmpty()
            .split(if (os == Os.WINDOWS) ';' else ':')
            .filter { it.isNotBlank() }
            // a VS Code terminal puts its own `remote-cli/code` on PATH: that one can't start VS Code web
            .filterNot { it.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\') == "remote-cli" }
            .map { "$it${if (os == Os.WINDOWS) '\\' else '/'}$command" }
        return (known + onPath).distinct()
    }

    /** The first `code` command on this machine, or null if VS Code isn't installed (or not where we look). */
    fun find(): Path? =
        candidates(Os.current, System.getProperty("user.home"), System::getenv)
            .mapNotNull { runCatching { Path.of(it) }.getOrNull() } // a PATH entry can be anything
            .firstOrNull(::isRunnable)

    /** What to tell the user when [find] finds nothing. */
    val notFoundMessage: String
        get() = "VS Code's 'code' command was not found. " + when (Os.current) {
            Os.MAC -> "Install Visual Studio Code in /Applications."
            Os.WINDOWS -> "Install Visual Studio Code (it adds 'code' to PATH)."
            Os.LINUX -> "Install Visual Studio Code (.deb, .rpm or Snap), or put its 'code' command on PATH."
        }

    /** A file we can start: on Windows any file (`.cmd` files have no executable bit), elsewhere an executable one. */
    internal fun isRunnable(path: Path): Boolean =
        runCatching { path.isRegularFile() && (Os.current == Os.WINDOWS || path.isExecutable()) }.getOrDefault(false)

    /** The command-line tool inside VS Code web's server folder: `bin/code-server`, `bin\code-server.cmd` on Windows. */
    fun serverCli(serverDir: Path): Path =
        serverDir.resolve("bin").resolve(if (Os.current == Os.WINDOWS) "code-server.cmd" else "code-server")

    /** The key that opens VS Code's command palette with Shift+P, for messages. */
    val commandKey: String
        get() = if (Os.current == Os.MAC) "Cmd" else "Ctrl"
}

/**
 * The `folder` value for VS Code web's URL: a path on the server, which must start with "/". IntelliJ writes project
 * paths with forward slashes on every OS; on Windows they start with a drive (`C:/dir`), which VS Code wants as `/C:/dir`.
 */
fun vsCodeFolder(projectPath: String): String =
    if (projectPath.startsWith("/")) projectPath else "/" + projectPath.replace('\\', '/')
