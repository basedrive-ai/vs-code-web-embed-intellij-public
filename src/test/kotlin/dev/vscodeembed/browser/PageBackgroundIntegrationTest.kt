package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * [PageBackground]'s page script in a real Chromium (`./gradlew integrationTest`, needs Google Chrome or Chromium): a
 * page as VS Code web's is, with nothing painted but the workbench, which names the theme in its classes and has the
 * theme's colours as CSS variables. What it can't tell: whether VS Code web still builds its page this way.
 */
@Tag("integration")
class PageBackgroundIntegrationTest {

    /**
     * The workbench comes [workbenchAfterMs] after the page (VS Code builds it once its scripts have loaded), in a
     * dark theme. With [changeTheme], it changes to a light one a second later, the way VS Code does: the classes,
     * then the colours. The result: the page's own background before, what the script reported, the background after.
     */
    private fun page(workbenchAfterMs: Int, changeTheme: Boolean) = """
        <!DOCTYPE html><html><head><style>
          html, body { margin: 0; height: 100%; }
          .monaco-workbench { height: 100%; background-color: var(--vscode-editor-background); }
          .vs-dark { --vscode-editor-background: #121314; }
          .vs { --vscode-editor-background: #ffffff; }
        </style></head><body>
        <pre id="result"></pre>
        <script>
          const reported = [];
          const log = console.log;
          console.log = (...args) => { reported.push(args.join(' ')); log(...args); };
          const background = () => getComputedStyle(document.documentElement).backgroundColor;
          const before = background();
          setTimeout(() => {
            const workbench = document.createElement('div');
            workbench.className = 'monaco-workbench mac web vs-dark';
            document.body.prepend(workbench);
          }, $workbenchAfterMs);
          if ($changeTheme) setTimeout(() => {
            const workbench = document.querySelector('.monaco-workbench');
            workbench.classList.add('nosidebar'); // a class that has nothing to do with the theme
            workbench.classList.replace('vs-dark', 'vs');
          }, 1000);
          ${PageBackground.SCRIPT}
          ${PageBackground.SCRIPT} // asked again (BrowserPanel.setView): the same answer isn't given twice
          setTimeout(() => {
            document.getElementById('result').textContent = [before, reported.join(' '), background()].join(' | ');
          }, 1800);
        </script></body></html>
    """.trimIndent()

    private fun resultOf(name: String, html: String): String =
        HeadlessChrome.resultOf("background-$name", html).also { println("$name\n$it") }

    @Test
    fun `the page gets the editor area's colour as its own background, and reports it once`() {
        assertEquals(
            "rgba(0, 0, 0, 0) | __vscodeembed_background:#121314 | rgb(18, 19, 20)",
            resultOf("late-workbench", page(workbenchAfterMs = 700, changeTheme = false)),
        )
    }

    @Test
    fun `a change of VS Code's theme changes the page's background, and is reported`() {
        assertEquals(
            "rgba(0, 0, 0, 0) | __vscodeembed_background:#121314 __vscodeembed_background:#ffffff | rgb(255, 255, 255)",
            resultOf("theme-change", page(workbenchAfterMs = 0, changeTheme = true)),
        )
    }
}
