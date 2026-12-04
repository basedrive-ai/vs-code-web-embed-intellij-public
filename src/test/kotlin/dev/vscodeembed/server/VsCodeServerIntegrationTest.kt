package dev.vscodeembed.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * [VsCodeServer] against the real `code serve-web`: `./gradlew integrationTest` (not part of `check`). It needs Visual
 * Studio Code, and starts a VS Code web on a free port for a few seconds. The Gradle task points `user.home` at a
 * folder under `build/`, so the token, the record and the bridge of your own VS Code Embed are left alone.
 */
@Tag("integration")
class VsCodeServerIntegrationTest {

    /** The status a browser ends up with for [url]: it follows one redirect, sending back the cookies it was given. */
    private fun status(url: String): Int {
        val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
        val first = client.send(HttpRequest.newBuilder(URI(url)).GET().build(), HttpResponse.BodyHandlers.discarding())
        val location = first.headers().firstValue("Location").orElse(null) ?: return first.statusCode()
        val cookies = first.headers().allValues("Set-Cookie").joinToString("; ") { it.substringBefore(';') }
        val page = HttpRequest.newBuilder(URI(url).resolve(location)).header("Cookie", cookies).GET().build()
        return client.send(page, HttpResponse.BodyHandlers.discarding()).statusCode()
    }

    @Test
    fun `starts on its own port, a second IDE finds it, Restart stops it, the next start keeps the port`() {
        assumeTrue(VsCodeCli.find() != null, "Visual Studio Code isn't installed")
        assertTrue(VsCodeServer.DIR.toString().contains("build"), "user.home isn't the test's folder: ${VsCodeServer.DIR}")
        val thisIde = VsCodeServer()
        val otherIde = VsCodeServer()
        try {
            val address = thisIde.ensureRunning()
            val port = URI(address).port
            assertTrue(thisIde.isRunning())
            assertEquals(address, thisIde.address())

            // it is VS Code web, and it wants the token
            assertEquals(200, status("$address/?tkn=${VsCodeServer.token()}"))
            assertNotEquals(200, status("$address/"))
            assertNotEquals(200, status("$address/?tkn=wrong"))

            // the record names the process that was started
            val record = ServerRecord.read(VsCodeServer.DIR.resolve("server"))!!
            assertEquals(port, record.port)
            assertTrue(record.isAlive())

            // another IDE's VS Code Embed uses the same one instead of starting a second
            assertEquals(address, otherIde.ensureRunning())

            // Restart, pressed in the other IDE, stops it
            otherIde.stop()
            assertFalse(VsCodeServer.isListening(port), "still listening after Restart")
            assertFalse(record.isAlive(), "the process is still alive after Restart")
            assertFalse(thisIde.isRunning())

            // and the next start is on the same port: the page's saved state belongs to that address
            assertEquals(address, thisIde.ensureRunning())
            assertEquals(200, status("$address/?tkn=${VsCodeServer.token()}"))

            // quitting the IDE stops the VS Code web it started
            thisIde.dispose()
            for (attempt in 1..50) {
                if (!VsCodeServer.isListening(port)) break
                Thread.sleep(200)
            }
            assertFalse(VsCodeServer.isListening(port), "still listening after the IDE quit")
        } finally {
            thisIde.stop()
            thisIde.dispose()
            otherIde.dispose()
        }
    }
}
