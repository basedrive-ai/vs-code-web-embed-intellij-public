package dev.vscodeembed.server

import dev.vscodeembed.browser.SetupPage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

class DownloadProgressTest {

    /** `code serve-web --log trace` during its first-time download, as VS Code 1.149 wrote it. */
    private val log = """
        Web UI available at http://127.0.0.1:18733?tkn=…
        [2026-12-07 14:52:29] debug [reqwest::connect] starting new connection: https://update.code.visualstudio.com/
        [2026-12-07 14:52:30] debug Resolved quality Stable to fd90a6deb021003d28f232fd2199a70348aa3d28
        [2026-12-07 14:52:34] info Downloading server fd90a6deb021003d28f232fd2199a70348aa3d28
        [2026-12-07 14:52:35] trace Downloading server: 0/252625618 (0%)
        [2026-12-07 14:52:35] trace Downloading server: 2105344/252625618 (1%)
        [2026-12-07 14:52:43] trace Downloading server: 54688912/252625618 (22%)
    """.trimIndent()

    @Test
    fun `how far the download is, is the newest line VS Code wrote about it`() {
        assertEquals(Download(54688912, 252625618), VsCodeServer.downloadIn(log))
        assertEquals(21, VsCodeServer.downloadIn(log)?.percent) // rounded down; VS Code's own (22%) is rounded
        assertEquals(Download(252625618, 252625618), VsCodeServer.downloadIn("$log\n… trace Downloading server: 252625618/252625618 (100%)"))
    }

    @Test
    fun `before the download begins, and without trace logging, nothing is known`() {
        assertNull(VsCodeServer.downloadIn(""))
        assertNull(VsCodeServer.downloadIn(log.lines().take(4).joinToString("\n"))) // "Downloading server <commit>" is no amount
        assertNull(VsCodeServer.downloadIn("trace Downloading server: 99999999999999999999999/1 (0%)"))
    }

    @Test
    fun `a download of unknown size has no percentage and never counts as complete`() {
        val download = VsCodeServer.downloadIn("trace Downloading server: 2105344/0")!!
        assertNull(download.percent)
        assertFalse(download.complete)
        assertTrue(Download(10, 10).complete)
        assertEquals(100, Download(11, 10).percent)
    }

    @Test
    fun `only the end of the log is read`(@TempDir dir: Path) {
        val file = dir.resolve("serve-web.log")
        file.writeText("trace Downloading server: 1/400 (0%)\n" + "x".repeat(5000) + "\ntrace Downloading server: 300/400 (75%)\n")
        assertEquals(Download(300, 400), VsCodeServer.downloadIn(VsCodeServer.tailOf(file)))
        assertEquals(4096, VsCodeServer.tailOf(file).length)
        file.writeText("short")
        assertEquals("short", VsCodeServer.tailOf(file))
        assertEquals("", VsCodeServer.tailOf(dir.resolve("none.log")))
    }

    @Test
    fun `what the panel says under the progress bar`() {
        assertEquals("Starting the download …", SetupPage.downloadStatus(null))
        assertEquals("21% · 52 of 240 MB", SetupPage.downloadStatus(Download(54688912, 252625618)))
        assertEquals("Downloaded 240 MB. Unpacking …", SetupPage.downloadStatus(Download(252625618, 252625618)))
        assertEquals("2 MB so far", SetupPage.downloadStatus(Download(2105344, 0)))
    }

    @Test
    fun `the page says whose software is being downloaded, and that it isn't the plugin's`() {
        assertTrue("Microsoft" in SetupPage.DOWNLOAD_WHOSE)
        assertTrue("not VS Code Embed's software" in SetupPage.DOWNLOAD_WHOSE)
        assertTrue("once" in SetupPage.DOWNLOAD_WAIT && "minutes" in SetupPage.DOWNLOAD_WAIT)
    }
}
