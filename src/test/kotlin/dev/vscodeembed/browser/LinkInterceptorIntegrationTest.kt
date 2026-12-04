package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * [LinkInterceptor]'s page script in a real Chromium (`./gradlew integrationTest`, needs Google Chrome or Chromium):
 * a page with the kinds of things you can click in Claude Code's panel, built as Claude Code 2.1 builds them. What it
 * can't tell: whether Claude Code still builds them this way (then a click reaches Claude Code, which opens the file
 * in VS Code, and the bridge sends it on from there).
 */
@Tag("integration")
class LinkInterceptorIntegrationTest {

    /**
     * Clicks each element of [ids] in turn, with the script on or off ([enabled]). Per click: `id: caught <href>` if
     * the script took it (Claude Code never saw it), `id: Claude Code` if Claude Code's own handler got it.
     * With [replayLast], the last caught click is then handed back, as for a link that isn't a file here.
     */
    private fun click(name: String, enabled: Boolean, ids: List<String>, replayLast: Boolean = false): List<String> {
        val html = """
            <!DOCTYPE html><html><body>
            <p>See <a id="text-link" href="src/main/Foo.kt#L12-20"><code>Foo.kt</code></a>,
               <a id="web-link" href="https://example.com/docs">the docs</a> and
               <a id="command-link" href="command:workbench.action.openSettings">Settings</a>.</p>
            <!-- files attached to a message -->
            <div id="file-chip" class="pill_x" role="button" tabindex="0"><svg id="file-chip-icon" width="12" height="12"></svg>
              <span class="label_x" title="src/main/kotlin/dev/Bar.kt">Bar.kt</span></div>
            <div id="lines-chip" class="pill_x" role="button" tabindex="0">
              <span id="lines-chip-label" class="label_x" title="bridge/lib/layout.js">layout.js#20-32</span></div>
            <div id="line-chip" class="pill_x" role="button" tabindex="0">
              <span class="label_x" title="C:\work\app\Main.kt">Main.kt#7</span></div>
            <!-- other things with a tooltip -->
            <div id="other-button" role="button" tabindex="0"><span title="Copy code">Copy</span></div>
            <span id="selection-chip"><span title="Showing Claude your current file selection (layout.js)"><span>layout.js</span></span></span>
            <button id="plain-button" type="button" title="Switch model">Model</button>
            <pre id="result"></pre>
            <script>
              const lines = [];
              let current = '';
              const log = console.log;
              console.log = (...args) => {
                const text = String(args[0]);
                if (text.startsWith('${LinkInterceptor.MARK}')) lines.push(current + ': caught ' + text.slice('${LinkInterceptor.MARK}'.length));
                else log(...args);
              };
              // Claude Code's own handling, as it would run without the script
              document.body.addEventListener('click', (e) => { e.preventDefault(); lines.push(current + ': Claude Code'); });
              ${LinkInterceptor.script(enabled)}
              for (const id of ${ids.joinToString(prefix = "[", postfix = "]") { "'$it'" }}) {
                current = id;
                document.getElementById(id).dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, button: 0 }));
              }
              if ($replayLast) { current = 'replay'; window.__vscodeEmbedReplay(); }
              document.getElementById('result').textContent = lines.join('\n');
            </script></body></html>
        """.trimIndent()
        val result = HeadlessChrome.resultOf("links-$name", html)
        println("$name\n$result")
        return result.lines().filter { it.isNotBlank() }
    }

    @Test
    fun `a file link in Claude's text is caught, wherever in it you click, and other links are Claude Code's`() {
        assertEquals(
            listOf("text-link: caught src/main/Foo.kt#L12-20", "web-link: Claude Code", "command-link: Claude Code"),
            click("text", enabled = true, ids = listOf("text-link", "web-link", "command-link")),
        )
    }

    @Test
    fun `a file attached to a message is caught, with its lines`() {
        assertEquals(
            listOf(
                "file-chip: caught src/main/kotlin/dev/Bar.kt",
                "file-chip-icon: caught src/main/kotlin/dev/Bar.kt",
                "lines-chip: caught bridge/lib/layout.js#L20-32",
                "lines-chip-label: caught bridge/lib/layout.js#L20-32",
                "line-chip: caught C:\\work\\app\\Main.kt#L7",
            ),
            click("chips", enabled = true, ids = listOf("file-chip", "file-chip-icon", "lines-chip", "lines-chip-label", "line-chip")),
        )
    }

    @Test
    fun `other buttons and chips with a tooltip are Claude Code's`() {
        assertEquals(
            listOf("other-button: Claude Code", "selection-chip: Claude Code", "plain-button: Claude Code"),
            click("others", enabled = true, ids = listOf("other-button", "selection-chip", "plain-button")),
        )
    }

    @Test
    fun `a caught click that isn't a file here goes back to Claude Code`() {
        assertEquals(
            listOf("file-chip: caught src/main/kotlin/dev/Bar.kt", "replay: Claude Code"),
            click("replay", enabled = true, ids = listOf("file-chip"), replayLast = true),
        )
    }

    @Test
    fun `while files open in VS Code, nothing is caught`() {
        assertEquals(
            listOf("text-link: Claude Code", "file-chip: Claude Code"),
            click("off", enabled = false, ids = listOf("text-link", "file-chip")),
        )
    }
}
