<p align="center"><img src="docs/images/logo.svg" width="96" alt="Claude Code GUI: VS Code Embed logo"></p>

# Claude Code GUI: VS Code Embed

**Unofficial: Claude Code's VS Code panel inside IntelliJ IDEA.**

The plugin shows VS Code web, with the Claude Code extension, in an IntelliJ tool window, and opens the files Claude
points you to in IntelliJ's own editor at the right line. You keep IntelliJ for code, and get Claude Code's graphical
panel next to it.

> Not affiliated with or endorsed by Anthropic, Microsoft or JetBrains. "Claude" and "Claude Code" are trademarks of
> Anthropic; "Visual Studio Code" of Microsoft; "IntelliJ IDEA" of JetBrains.

**Install:** IntelliJ → **Settings → Plugins → Marketplace** → search **Claude Code GUI: VS Code Embed**. For a version the Marketplace
doesn't have yet (JetBrains reviews every update, a couple of working days), download `vscode-embed-<version>.zip`
from [Releases](../../releases) and install it with **Settings → Plugins → ⚙ → Install Plugin from Disk…**
([SETUP step 2](SETUP.md#2-install-the-plugin)). **New here? Follow [SETUP.md](SETUP.md)**
(about 10 minutes, once); the plugin carries the same guide: ⚙ → **Guide** in the panel.
**Want to know how it works and how it was built? Read [docs/HOW-IT-WORKS.md](docs/HOW-IT-WORKS.md).**

## Demo

![Demo: Claude adds an endpoint from the plugin's panel, and a click on its file link opens the new lines in IntelliJ's editor](docs/images/demo.gif)

## Screenshots

A new Claude Code tab next to IntelliJ's editor. The file open in IntelliJ already shows in Claude Code's context
chip:

![A new Claude Code tab in the plugin's tool window, beside IntelliJ's editor](docs/images/screenshot-new-session.png)

Claude at work: its edits and the commands it runs, with several conversations open as tabs:

![Claude Code showing its edits to HelloWorldController.java and its test](docs/images/screenshot-claude-editing.png)

Claude's answer. Its file links, such as `HelloWorldController.java`, open in IntelliJ's editor:

![Claude Code's summary of the change, with links to the edited files](docs/images/screenshot-claude-answer.png)

## What it does

- **A tool window with VS Code web** (**View → Tool Windows → Claude Code GUI: VS Code Embed**). The plugin starts VS Code web for you
  (`code serve-web` on `127.0.0.1`, on a free port of its own, protected by a random token in `~/.vscode-embed/token`) and stops it when
  IntelliJ quits. **↻ Reload** in the title bar reloads the page (and starts VS Code web if it stopped);
  **Restart** (title bar or ⚙ menu) stops and starts VS Code web.
- **Same project.** VS Code web opens the folder of the IntelliJ project the window belongs to, so Claude Code
  works on the code you have open.
- **A tab per conversation.** Each Claude Code conversation is a tab, so several prompts can run side by side in
  time: switch tabs instead of digging through the history. Claude Code's own button at the right end of its tab
  strip starts another; Claude Code's 🕘 button reopens earlier ones.
- **Claude Code, with VS Code web one press away.** IntelliJ's is the editor, so VS Code's stays out of sight
  until there is something to look at in it. **Show Editor** in the title bar shows all of VS Code (Explorer, Extensions, terminal, status bar) with its
  editor beside Claude Code when you want it (a project you open for the first time starts that way, until you
  press **Claude Code Only** beside it). While the editor is out of sight, Claude Code's tabs and panel fill
  the whole view, over VS Code's bars: nothing but Claude Code.
- **Files open in IntelliJ.** Click a file link in Claude's answer and it opens in IntelliJ's editor: `#L12` at that
  line, `#L12-20` with those lines selected, a bare file name at line 1. VS Code opens nothing, so nothing flashes.
  Off switch: **VS Code Embed: Toggle Opening Files in IntelliJ**.
- **Claude's proposed edits** (diff views) slide in next to Claude Code (45 / 55), where you accept or reject them;
  the editor goes out of sight again afterwards.
- **Claude sees what you see in IntelliJ.** The current file, or "18 lines selected", shows in Claude Code's context
  chip as in desktop VS Code, following IntelliJ's editor and selection.
- **Add to Claude Code** (⌃⌥K, or right-click in the editor, an editor tab or the Project view): the selected lines
  go into Claude Code's message box as `@file#L10-20`, files and folders as `@path`.
- **Claude can use IntelliJ.** Register IntelliJ's MCP server with Claude Code once ([SETUP step 1](SETUP.md#1-turn-on-intellijs-mcp-server-and-connect-claude-code-to-it)) and Claude in the
  panel can open files, find usages, check for errors and refactor through IntelliJ itself.
- **Keys go to VS Code** while the view has focus (`Cmd+P`, `Cmd+Shift+P`, `Esc`, …). `Shift+Esc` (hide the tool window)
  and `F12` (back to the editor) still go to IntelliJ.

Requires IntelliJ IDEA 2026.3+ (it runs on Java 25), Visual Studio Code (installed the usual way, or its `code` command on
PATH), and IntelliJ's MCP server on, with **Claude Code auto-configured** under Settings → Tools → MCP Server →
Clients Auto-Configuration → Claude Code → Configure with HTTP Stream transport (see
[SETUP step 1](SETUP.md#1-turn-on-intellijs-mcp-server-and-connect-claude-code-to-it)).
macOS, Windows and Linux. Shortcuts here are the macOS ones: on Windows and Linux, Ctrl instead of Cmd.

## How it works

| Piece | What it is |
|---|---|
| Tool window (`BrowserPanel`, `LocalOnly`) | Embedded Chromium (JCEF, bundled with IntelliJ) showing `http://127.0.0.1:<port>`; setup checklist, progress and error pages (`SetupPage`) while it can't |
| VS Code web (`VsCodeServer`) | `code serve-web --host 127.0.0.1 --port <port> --connection-token-file ~/.vscode-embed/token`, started on demand, stopped on quit. The port is a free one, picked once and kept in `~/.vscode-embed/server`. Output: `~/.vscode-embed/serve-web.log` |
| Hidden editor (`bridge/lib/layout.js`, `CoverEditor`) | Two editor groups: Claude Code's tabs in the first, everything else (the copy of IntelliJ's file Claude reads, files on their way to IntelliJ, diffs) in the second. While the second has nothing to look at, the bridge stacks it under the first as a strip, and one style rule from the plugin draws Claude Code down over it |
| Link clicks (`LinkInterceptor`, `IdeOpener`, `FileLink`) | A script in Claude Code's webview catches clicks on file links before Claude Code does; the plugin opens them in IntelliJ |
| MCP tools (`VsCodeEmbedMcpToolset`, `BridgeEvents`) | Added to IntelliJ's MCP server: open a file at a line or range, Add to Claude Code, and one internal tool through which the bridge long-polls IntelliJ's current editor and Add to Claude Code picks and sets the view |
| Link file (`IdeLink`) | `~/.vscode-embed/ide/<project hash>.json`: tells the bridge which MCP server belongs to the IDE showing it, and the key for the internal tool |
| VS Code Embed Bridge (`bridge/`) | A small VS Code extension, shipped inside the plugin as a `.vsix` and installed into VS Code web with VS Code's own `code-server --install-extension`. Mirrors IntelliJ's editor for Claude Code, forwards files VS Code opens to IntelliJ, adds mentions, arranges the editor groups. `extension.js` plus `lib/` (MCP client, link file, positions, layout rules), with Node tests in `test/` |

Sources: Kotlin, in `src/main/kotlin/dev/vscodeembed/` by package: `browser/` (the panel), `server/` (VS Code web and the bridge install), `bridge/` (events for the bridge), `editor/` (opening files), `actions/`, `mcp/`.

The full story, including what didn't work and how it was tested: [docs/HOW-IT-WORKS.md](docs/HOW-IT-WORKS.md).

## Security

- **The view only loads pages from this machine.** Enforced in Chromium's request pipeline: `http(s)`/`ws(s)` on
  `localhost`, `*.localhost`, `127.0.0.0/8`, `[::1]`, plus `data:`/local `blob:`. One exception: `https://*.vscode-cdn.net`,
  only inside frames, because VS Code web loads every extension panel (Claude Code's included) from there. Everything
  else is cancelled before any network access; a blocked page shows a notification with **Open in system browser**.
  Most Chromium security bugs need attacker-controlled web content; this keeps it out of the embedded engine.
- **VS Code web needs the token.** Requests without it get 403, which also stops websites from reaching it through DNS
  rebinding. The token file is readable only by you and passed by file, so it doesn't show in `ps`.
- **IntelliJ's MCP server** accepts local connections without a login (JetBrains' design). The bridge uses it on
  `127.0.0.1`, at the port IntelliJ gave it.
- **The plugin's internal MCP tool** (`vscodeembed_bridge`) only answers the bridge, which shows a key from a file
  readable only by you. Tools that run VS Code commands or JavaScript in the panel exist only while the registry key
  `vscodeembed.dev.tools` is on (off by default).
- The embedded Chromium is IntelliJ's: keep IntelliJ updated.

## Privacy

The plugin collects nothing and sends nothing anywhere: no telemetry, no analytics, no accounts. It talks only to
VS Code web and IntelliJ's MCP server, both on `127.0.0.1`. What Claude Code, VS Code and IntelliJ themselves send is
governed by their own settings and terms. Details: [PRIVACY.md](PRIVACY.md).

## Dictation (microphone)

Claude Code hides its microphone in remote sessions, and VS Code web counts as one, even though its server is your own
Mac. Until Anthropic changes that ([anthropics/claude-code#97939](https://github.com/anthropics/claude-code/issues/97939),
[#108598](https://github.com/anthropics/claude-code/issues/108598)), use dictation in desktop VS Code or the `claude` CLI
(`/voice`), or your Mac's own dictation (press 🌐/fn twice) in Claude's message box. The plugin doesn't modify Claude Code.

## VS Code Server license

`code serve-web` downloads and runs Microsoft's VS Code Server, which has its own
[license terms](https://aka.ms/vscode-server-license). The plugin starts it for you; using it means accepting those terms.

## Build

```bash
export JAVA_HOME="/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home"   # IntelliJ's runtime; no JDK needed
./gradlew check buildPlugin   # Kotlin tests + the bridge's Node tests → build/distributions/vscode-embed-<version>.zip
./gradlew verifyPlugin        # JetBrains' Plugin Verifier, as the Marketplace runs it
./gradlew runIde              # a sandbox IntelliJ with the plugin
```

Kotlin, plus the bridge in JavaScript. Gradle downloads JDK 25 to compile, and packs `bridge/` into the plugin as
`vscode-embed-bridge.vsix`. The bridge's tests (`./gradlew bridgeTest`) run with `node` from PATH, or with the Node
inside Visual Studio Code when there is none.
It builds against your installed IntelliJ (`ideaPath` in `gradle.properties`), or downloads IntelliJ IDEA
`ideaVersion` when there is none at that path. GitHub Actions (`.github/workflows/build.yml`) runs `check` on macOS,
Windows and Linux. Changes go in
[CHANGELOG.md](CHANGELOG.md), which also becomes the Marketplace's change notes. Releasing:
[docs/PUBLISHING.md](docs/PUBLISHING.md).

## License

[MIT License](LICENSE).
