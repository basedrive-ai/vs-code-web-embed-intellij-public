package dev.vscodeembed.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlatformTest {

    private fun candidates(os: Os, env: Map<String, String>) =
        VsCodeCli.candidates(os, home = "HOME", env = env::get)

    @Test
    fun `macOS looks in the app bundle, then on PATH`() {
        val found = candidates(Os.MAC, mapOf("PATH" to "/usr/bin:/custom/bin"))
        assertEquals("/usr/local/bin/code", found.first())
        assertTrue("/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code" in found)
        assertTrue("HOME/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code" in found)
        assertEquals(listOf("/usr/bin/code", "/custom/bin/code"), found.takeLast(2))
    }

    @Test
    fun `the code command a VS Code terminal puts on PATH is never taken for VS Code's own`() {
        val serverCli = "/Users/me/.vscode/cli/serve-web/abc123/bin/remote-cli"
        val found = candidates(Os.MAC, mapOf("PATH" to "$serverCli:/custom/bin:$serverCli/"))
        assertTrue(found.none { "remote-cli" in it }, found.toString())
        assertEquals("/custom/bin/code", found.last())

        val onWindows = candidates(Os.WINDOWS, mapOf("PATH" to "C:\\server\\bin\\remote-cli;C:\\tools"))
        assertEquals(listOf("C:\\tools\\code.cmd"), onWindows)
    }

    @Test
    fun `an IDE started from a VS Code terminal doesn't pass that VS Code's session on`() {
        for (name in listOf("VSCODE_IPC_HOOK_CLI", "VSCODE_DEV", "VSCODE_CLI", "VSCODE_NLS_CONFIG", "ELECTRON_RUN_AS_NODE", "vscode_ipc_hook_cli")) {
            assertTrue(VsCodeServer.isVsCodeSessionVariable(name), name)
        }
        // what a user sets to configure VS Code, and everything else, stays
        for (name in listOf("VSCODE_PORTABLE", "VSCODE_SERVER_CUSTOM_GLIBC_PATH", "PATH", "HOME", "NODE_EXTRA_CA_CERTS")) {
            assertTrue(!VsCodeServer.isVsCodeSessionVariable(name), name)
        }
        val environment = VsCodeServer.commandLine(java.nio.file.Path.of("code"), "serve-web").environment()
        assertTrue(environment.keys.none(VsCodeServer::isVsCodeSessionVariable), environment.keys.toString())
        assertEquals(System.getenv("PATH"), environment["PATH"])
    }

    @Test
    fun `the cookies VS Code web sets go back the way a browser sends them`() {
        // what `code serve-web` answers to the token (values shortened)
        val setCookies = listOf(
            "vscode-tkn=abc123; Max-Age=604800; SameSite=Lax",
            "vscode-secret-key-path=/_vscode-cli/mint-key; SameSite=Strict; Path=/",
            "vscode-cli-secret-half=EuiA_NAZ4ZA=; SameSite=Strict; HttpOnly; Max-Age=2592000; Path=/",
            "vscode-tkn=abc123; SameSite=Strict; Max-Age=2592000; Path=/",
        )
        assertEquals(
            "vscode-tkn=abc123; vscode-secret-key-path=/_vscode-cli/mint-key; vscode-cli-secret-half=EuiA_NAZ4ZA=",
            VsCodeServer.cookieHeader(setCookies),
        )
        assertEquals("", VsCodeServer.cookieHeader(emptyList()))
        assertEquals("a=1", VsCodeServer.cookieHeader(listOf("garbage", " a=1 ;Path=/")))
    }

    @Test
    fun `only VS Code's page counts as VS Code web being ready`() {
        assertEquals(VsCodeServer.Companion.Answer.VS_CODE, VsCodeServer.answerOf(200, "<html>…workbench…</html>"))
        // while the server behind serve-web starts, and whatever else isn't the page
        assertEquals(VsCodeServer.Companion.Answer.NOT_YET, VsCodeServer.answerOf(503, "Error connecting to server"))
        assertEquals(VsCodeServer.Companion.Answer.NOT_YET, VsCodeServer.answerOf(404, "Not found"))
        assertEquals(VsCodeServer.Companion.Answer.WRONG_TOKEN, VsCodeServer.answerOf(403, "Forbidden."))
        for (status in listOf(200, 503)) {
            assertEquals(
                VsCodeServer.Companion.Answer.DOWNLOADING,
                VsCodeServer.answerOf(status, "The latest version of the Visual Studio Code Server is downloading, please wait a moment…"),
            )
            assertEquals(
                VsCodeServer.Companion.Answer.DOWNLOAD_FAILED,
                VsCodeServer.answerOf(status, "An error was encountered downloading the server, please retry shortly: timeout"),
            )
        }
    }

    @Test
    fun `Windows looks for code cmd in the user and system installs, then on PATH`() {
        val found = candidates(
            Os.WINDOWS,
            mapOf(
                "LOCALAPPDATA" to """C:\Users\Jo\AppData\Local""",
                "ProgramFiles" to """C:\Program Files""",
                "PATH" to """C:\Windows;D:\Tools\VS Code\bin""",
            ),
        )
        assertEquals(
            listOf(
                """C:\Users\Jo\AppData\Local\Programs\Microsoft VS Code\bin\code.cmd""",
                """C:\Program Files\Microsoft VS Code\bin\code.cmd""",
                """C:\Windows\code.cmd""",
                """D:\Tools\VS Code\bin\code.cmd""",
            ),
            found,
        )
    }

    @Test
    fun `Linux looks in the package, Snap and local installs, then on PATH`() {
        val found = candidates(Os.LINUX, mapOf("PATH" to "/usr/bin:/home/jo/bin"))
        assertEquals("/usr/bin/code", found.first())
        assertTrue("/snap/bin/code" in found)
        assertTrue("HOME/.local/bin/code" in found)
        assertEquals("/home/jo/bin/code", found.last())
        assertEquals(found.distinct(), found) // /usr/bin is listed once
    }

    @Test
    fun `VS Code's folder parameter is a server path starting with a slash`() {
        assertEquals("/Users/jo/proj", vsCodeFolder("/Users/jo/proj"))
        assertEquals("/C:/Users/jo/proj", vsCodeFolder("C:/Users/jo/proj"))
        assertEquals("/C:/Users/jo/proj", vsCodeFolder("""C:\Users\jo\proj"""))
    }
}
