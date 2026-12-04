package dev.vscodeembed.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * [CoverEditor]'s page script in a real Chromium (`./gradlew integrationTest`, needs Google Chrome or Chromium): pages
 * built the way VS Code web builds its workbench and a webview tab's overlay, with the same inline styles. What it
 * can't tell: whether VS Code web still builds its page this way (see CoverEditor.CLAUDE_FRAME).
 */
@Tag("integration")
class CoverEditorIntegrationTest {

    /**
     * VS Code web's overlay for a webview tab, as its `OverlayWebview` builds it: an outer element kept over the
     * editor area (to clip to it), and in it the positioned element with the frame, kept over the tab's place in its
     * group. VS Code names the elements it anchors to with inline styles. [hidden]: as VS Code has it while another
     * tab of its group shows. [extensionId] null: as VS Code has it for a moment when the tab is new, without its frame.
     */
    private fun overlay(
        id: String, anchor: String, extensionId: String?, contentClass: String, hidden: Boolean = false,
    ) = """
        <div style="position:absolute; pointer-events:none; clip-path:content-box; position-anchor:--overlay-anchor-part;
                    top:anchor(top); left:anchor(left); width:anchor-size(width); height:anchor-size(height)">
          <div id="$id" class="$contentClass" style="position:fixed; overflow:hidden; pointer-events:auto;
                    position-anchor:$anchor; top:anchor(top); left:anchor(left); width:anchor-size(width);
                    height:anchor-size(height); z-index:2${if (hidden) "; visibility:hidden" else ""}">
            ${if (extensionId == null) "" else """<iframe src="about:blank?id=1&extensionId=$extensionId&platform=browser"
                    style="border:none; width:100%; height:100%"></iframe>"""}
          </div>
        </div>
    """

    /**
     * An 800 x 600 window with VS Code's workbench: a title bar (30 px, with a menu that is drawn over everything
     * and visible whatever its parent is, as VS Code's), a side bar (50 px), the editor area (750 x 470) with two
     * editor groups, each with a 35 px tab strip, a border to drag between them and a webview in each (Claude Code's
     * in the first), and under it a status bar. [groups]: where the two groups are, as CSS. [contentClass]: the
     * class of a webview's positioned element. [tabsClass]: the class of a group's tab strip. [betweenTabs]: the
     * moment after a new Claude Code tab was added, with the panel of the tab before it hidden and the new tab's
     * without its frame yet.
     */
    private fun page(
        groups: Pair<String, String>, sash: String,
        contentClass: String = "webview-overlay-content", tabsClass: String = "title", betweenTabs: Boolean = false,
    ) = """
        <!DOCTYPE html><html><head><style>
          html, body { margin: 0; height: 100%; overflow: hidden; }
          /* the browser window, whatever the size of the test's: what `position: fixed` goes by */
          #window { position: relative; width: 800px; height: 600px; transform: translateZ(0); }
          .monaco-workbench { position: relative; width: 800px; height: 600px; }
          .part, .split-view-view, .monaco-sash, .editor-container, #menu { position: absolute; }
          .titlebar { left: 0; top: 0; width: 800px; height: 30px; }
          #menu { left: 0; top: 0; width: 30px; height: 30px; z-index: 2500; visibility: visible; }
          .sidebar { left: 0; top: 30px; width: 50px; height: 470px; }
          .editor { left: 50px; top: 30px; width: 750px; height: 470px; }
          .statusbar { left: 0; top: 500px; width: 800px; height: 100px; }
          .editor-group-container { position: relative; height: 100%; }
          .$tabsClass { position: relative; height: 35px; overflow: hidden; }
          .editor-container { left: 0; top: 35px; right: 0; bottom: 0; }
          .monaco-sash { z-index: 35; }
        </style></head><body>
        <div id="window"><div class="monaco-workbench">
          <div id="titlebar" class="part titlebar"><div id="menu"></div></div>
          <div id="sidebar" class="part sidebar"></div>
          <div class="part editor" style="anchor-name:--overlay-anchor-part">
            <div class="content" style="position:absolute; inset:0">
              <div class="split-view-view" style="${groups.first}">
                <div id="group1" class="editor-group-container">
                  <div id="tabs1" class="$tabsClass"></div>
                  <div class="editor-container" style="anchor-name:--overlay-anchor-1"></div>
                </div>
              </div>
              <div id="sash" class="monaco-sash" style="$sash"></div>
              <div class="split-view-view" style="${groups.second}">
                <div id="group2" class="editor-group-container">
                  <div id="tabs2" class="$tabsClass"></div>
                  <div class="editor-container" style="anchor-name:--overlay-anchor-2"></div>
                </div>
              </div>
            </div>
          </div>
          <div id="statusbar" class="part statusbar"></div>
          ${overlay("claude", "--overlay-anchor-1", "Anthropic.claude-code", contentClass, hidden = betweenTabs)}
          ${if (betweenTabs) overlay("fresh", "--overlay-anchor-1", null, contentClass) else ""}
          ${overlay("other", "--overlay-anchor-2", "some.other-extension", contentClass)}
        </div></div>
        <pre id="result"></pre>
        <script>
          const rect = (id) => { const r = document.getElementById(id).getBoundingClientRect();
            return [r.left, r.top, r.width, r.height].map(Math.round).join(' '); };
          const at = (x, y) => { const e = document.elementFromPoint(x, y); return e.id || e.parentElement.id || e.className; };
          const measure = () => [rect('claude'), rect('other'), ...POINTS.map(([x, y]) => at(x, y))].join(' | ');
          const lines = ['before: ' + measure()];
          ${CoverEditor.script(cover = true)}
          lines.push('covered: ' + measure());
          lines.push('check: ' + window.__vscodeEmbedCoverCheck());
          ${CoverEditor.script(cover = false)}
          lines.push('uncovered: ' + measure());
          document.getElementById('result').textContent = lines.join('\n');
        </script></body></html>
    """.trimIndent()

    /** Loads [html] in headless Chrome and returns what its script measured: before, covered, uncovered. */
    private fun measure(name: String, html: String, points: String): Map<String, String> {
        val result = HeadlessChrome.resultOf("cover-$name", html.replace("POINTS", points))
        println("$name\n$result") // left top width height of Claude Code's panel | of the other webview | what is at the points
        return result.lines().associate { it.substringBefore(": ") to it.substringAfter(": ") }
    }

    /** The groups stacked, as the bridge lays them out while the editor is hidden: 370 px and 100 px high. */
    private val stacked = "left:0; top:0; width:750px; height:370px" to "left:0; top:370px; width:750px; height:100px"
    private val stackedSash = "left:0; top:368px; width:750px; height:4px"

    /**
     * Points: the title bar's menu, the title bar, Claude Code's tabs, in Claude Code, the border, the editor
     * group's tabs, in it, the side bar, the status bar.
     */
    private val stackedPoints = "[[10, 10], [300, 15], [300, 45], [300, 200], [300, 399], [300, 420], [300, 470], [20, 470], [300, 520]]"

    /** As VS Code lays it out: each webview over its own group, under its tab strip; the border can be dragged. */
    private val stackedAsVsCode =
        "50 65 750 335 | 50 435 750 65 | menu | titlebar | tabs1 | claude | sash | tabs2 | other | sidebar | statusbar"

    @Test
    fun `stacked groups - Claude Code's tabs and panel cover the whole window`() {
        val lines = measure("stacked", page(stacked, stackedSash), stackedPoints)
        assertEquals(stackedAsVsCode, lines["before"])
        // covered: Claude Code's tabs across the top, over the title bar and its menu; its panel over all the rest
        // (the border, the editor group, the side bar, the status bar). The other webview is where it was, under it
        assertEquals(
            "0 35 800 565 | 50 435 750 65 | tabs1 | tabs1 | claude | claude | claude | claude | claude | claude | claude",
            lines["covered"],
        )
        assertEquals(
            "cover on: Claude Code's panel (0 35 800 565) under its tabs (0 0 800 35) fills the window (0 0 800 600)",
            lines["check"],
        )
        assertFalse(CoverEditor.isFailure(lines.getValue("check")))
        assertEquals(stackedAsVsCode, lines["uncovered"])
    }

    @Test
    fun `between two Claude Code tabs, with neither panel drawn - a plain background shows, nothing of VS Code`() {
        val lines = measure("between-tabs", page(stacked, stackedSash, betweenTabs = true), stackedPoints)
        // as VS Code has it: the new tab's element, empty, over Claude Code's group
        assertEquals(
            "50 65 750 335 | 50 435 750 65 | menu | titlebar | tabs1 | fresh | sash | tabs2 | other | sidebar | statusbar",
            lines["before"],
        )
        // covered: Claude Code's tabs across the top; under them the workbench's background ("window": its element
        // has no name of its own) over the new tab's element, the border, the editor group, the side bar, the
        // status bar. The hidden panel is already where it will show
        assertEquals(
            "0 35 800 565 | 50 435 750 65 | tabs1 | tabs1 | window | window | window | window | window | window | window",
            lines["covered"],
        )
        assertEquals("cover on: no Claude Code tab shows", lines["check"])
        assertFalse(CoverEditor.isFailure(lines.getValue("check")))
        assertEquals(
            "50 65 750 335 | 50 435 750 65 | menu | titlebar | tabs1 | fresh | sash | tabs2 | other | sidebar | statusbar",
            lines["uncovered"],
        )
    }

    @Test
    fun `side by side groups - Claude Code's tabs and panel cover the whole window too`() {
        val sideBySide = "left:0; top:0; width:340px; height:470px" to "left:340px; top:0; width:410px; height:470px"
        // points: the title bar's menu, in Claude Code, the border, the editor group's tabs, in it, the side bar, the status bar
        val points = "[[10, 10], [200, 200], [389, 200], [600, 45], [600, 200], [20, 200], [300, 520]]"
        val lines = measure("side-by-side", page(sideBySide, "left:338px; top:0; width:4px; height:470px"), points)
        val asVsCode = "50 65 340 435 | 390 65 410 435 | menu | claude | sash | tabs2 | other | sidebar | statusbar"
        assertEquals(asVsCode, lines["before"])
        assertEquals("0 35 800 565 | 390 65 410 435 | tabs1 | claude | claude | claude | claude | claude | claude", lines["covered"])
        assertEquals(
            "cover on: Claude Code's panel (0 35 800 565) under its tabs (0 0 800 35) fills the window (0 0 800 600)",
            lines["check"],
        )
        assertEquals(asVsCode, lines["uncovered"])
    }

    @Test
    fun `a VS Code that builds its webview tabs differently - the panel doesn't move, and the check says so`() {
        val lines = measure("renamed", page(stacked, stackedSash, contentClass = "webview-overlay-renamed"), stackedPoints)
        assertEquals(stackedAsVsCode, lines["before"])
        // Claude Code's tabs are across the top and the title bar is hidden; its panel and all else are where they were
        assertEquals(
            "50 65 750 335 | 50 435 750 65 | tabs1 | tabs1 | group1 | claude | sash | tabs2 | other | sidebar | statusbar",
            lines["covered"],
        )
        assertEquals("cover on: no Claude Code tab shows", lines["check"])
        assertEquals(stackedAsVsCode, lines["uncovered"])
    }

    @Test
    fun `a VS Code that builds its tabs differently - the panel covers what is below them, and the check reports a failure`() {
        val lines = measure("no-tabs", page(stacked, stackedSash, tabsClass = "title-renamed"), stackedPoints)
        // the panel starts where VS Code put it, under its tabs, and goes to the window's edges from there
        assertEquals("0 65 800 535 | 50 435 750 65", lines.getValue("covered").split(" | ").take(2).joinToString(" | "))
        assertEquals(
            "cover on: Claude Code's panel (0 65 800 535) under its tabs (not found) does not fill the window (0 0 800 600)",
            lines["check"],
        )
        assertTrue(CoverEditor.isFailure(lines.getValue("check")))
        assertEquals(stackedAsVsCode, lines["uncovered"])
    }

    @Test
    fun `a panel that doesn't fill the window is reported as a failure, but only while the cover is on`() {
        assertTrue(CoverEditor.isFailure("cover on: Claude Code's panel (0 65 800 535) under its tabs (not found) does not fill the window (0 0 800 600)"))
        assertFalse(CoverEditor.isFailure("cover off: Claude Code's panel (50 65 340 435) under its tabs (50 30 340 35) does not fill the window (0 0 800 600)"))
        assertFalse(CoverEditor.isFailure("cover on: no Claude Code tab shows"))
    }
}
