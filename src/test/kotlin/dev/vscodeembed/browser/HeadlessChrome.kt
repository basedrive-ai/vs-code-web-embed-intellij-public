package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.isExecutable
import kotlin.io.path.writeText

/** Google Chrome or Chromium without a window, for the tests of the scripts the plugin runs in VS Code web's pages. */
internal object HeadlessChrome {

    private fun find(): Path? = listOfNotNull(
        System.getenv("CHROME"),
        "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
        "/Applications/Chromium.app/Contents/MacOS/Chromium",
        "/usr/bin/google-chrome",
        "/usr/bin/chromium",
        "/usr/bin/chromium-browser",
        "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
    ).map(Path::of).firstOrNull { it.isExecutable() }

    /**
     * Loads [html] (kept as `build/page-scripts/[name].html`) and returns the text its script left in
     * `<pre id="result">`. Skips the test where there is no Chrome.
     */
    fun resultOf(name: String, html: String): String {
        val chrome = find()
        assumeTrue(chrome != null, "Google Chrome or Chromium isn't installed")
        val dir = Path.of("build", "page-scripts").toAbsolutePath().createDirectories()
        val page = dir.resolve("$name.html").also { it.writeText(html) }
        val process = ProcessBuilder(
            chrome.toString(), "--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check",
            "--user-data-dir=${Files.createTempDirectory(dir, "profile")}", "--window-size=900,700",
            "--virtual-time-budget=2000", "--dump-dom", page.toUri().toString(),
        ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val dom = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Chrome didn't finish")
        return dom.substringAfter("<pre id=\"result\">", "").substringBefore("</pre>")
            .replace("&gt;", ">").replace("&lt;", "<").replace("&amp;", "&")
    }
}
