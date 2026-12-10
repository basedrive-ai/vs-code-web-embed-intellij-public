# How Claude Code GUI: VS Code Embed works (and how we got there)

This is a learning document: what the plugin does, how each piece works, which ideas failed on the way and why, and
the techniques that made it possible to build and test it without clicking around by hand.

Status: 1.0 beta. Works day to day; needs more testing.

---

## 1. The goal

Use Claude Code's graphical panel (the VS Code extension's chat UI) **inside IntelliJ IDEA**, with IntelliJ staying
the editor:

- Claude Code's panel lives in an IntelliJ tool window.
- Files Claude links to open in **IntelliJ**, at the right line or with the right lines selected.
- What you look at in IntelliJ (current file, selected lines) shows up in Claude Code's context chip, the same way it
  does in desktop VS Code.
- "Add to Claude Code" from IntelliJ (editor, tab or Project view) puts @-mentions into Claude's message box.
- Nothing of VS Code is visible: no bars, no editors, and no flash of an editor when files are swapped behind the scenes.
- **We never modify Claude Code itself.** Everything works from the outside.

---

## 2. The big picture

```
┌──────────────────────────── IntelliJ IDEA ─────────────────────────────┐
│                                                                        │
│  The IntelliJ plugin (Java + Kotlin)                                     │
│   ├─ VsCodeServer ── starts `code serve-web` on 127.0.0.1:<own port>   │
│   ├─ VsCodeBridge ── installs the bridge extension into VS Code web    │
│   ├─ BrowserPanel ── JCEF (embedded Chromium) showing VS Code web      │
│   │    ├─ LocalOnly        only loopback + VS Code webview hosts load  │
│   │    ├─ CoverEditor      CSS: Claude Code drawn over the hidden editor│
│   │    └─ LinkInterceptor  catches clicks on file links in Claude's UI │
│   ├─ TrackEditor + BridgeEvents ── current file/selection, mentions,   │
│   │                                commands, queued for the bridge     │
│   └─ VsCodeEmbedMcpToolset ── tools on IntelliJ's own MCP server        │
│                              (http://127.0.0.1:<port>/stream)          │
│                                     ▲                                  │
└─────────────────────────────────────┼──────────────────────────────────┘
                                      │ MCP (JSON-RPC over HTTP), long-poll
┌─────────────────────────────────────┼──────────────────────────────────┐
│  VS Code web (code serve-web)       │                                  │
│   ├─ Claude Code extension (unmodified)                                │
│   └─ VS Code Embed Bridge (our extension, bridge/)                       │
│        ├─ forwards editors VS Code opens → IntelliJ                    │
│        ├─ mirrors IntelliJ's file + selection into a VS Code editor    │
│        ├─ adds IntelliJ's picks to Claude Code (@-mentions)            │
│        └─ arranges the editor groups (Claude's tabs; the editor hidden)│
└────────────────────────────────────────────────────────────────────────┘
```

Two programs, two languages, one protocol:

| Piece | Runs in | Language | Lines |
|---|---|---|---|
| IntelliJ plugin | IntelliJ's JVM | Java (UI, browser, server) + Kotlin (MCP tools, coroutines) | 1,066 Java + 473 Kotlin |
| Bridge extension | VS Code web's extension host (Node) | JavaScript | 629 |
| Glue | | plugin.xml, package.json, Gradle, vsix manifest | ~180 |

**Why VS Code *web* and not desktop VS Code?** VS Code web (`code serve-web`) is just a local web server, so
IntelliJ can show it in its built-in Chromium (JCEF). Desktop VS Code is a separate app with its own window and can't be embedded.

**Why MCP?** IntelliJ (2025.2+) already runs an MCP server, and plugins can add tools to it with one annotation
(`@McpTool`). That gives us an authenticated, local, JSON-RPC channel from VS Code (the bridge) into IntelliJ for free.
We didn't have to open a port, write a protocol, or deal with CORS.

---

## 3. Piece by piece

### 3.1 Starting VS Code web — `server/VsCodeServer.kt`

- Runs `code serve-web --host 127.0.0.1 --port <port> --connection-token-file ~/.vscode-embed/token`. The port is a
  free one, picked the first time and kept: the page's saved state belongs to `http://127.0.0.1:<port>`, so it must
  stay the same from start to start. It's written to `~/.vscode-embed/server` with the server's pid and start time
  (`ServerRecord`).
- A VS Code web that is already running is used only if that record says this plugin started it (in another IDE, or
  before a crash) and the recorded process is still alive. Earlier versions used whatever listened on port 8000,
  and sent it the token: any local web server could have been mistaken for VS Code web.
- Starting can take minutes the first time (`serve-web` downloads VS Code's server, some 250 MB). The start holds a
  lock of its own that `dispose()` doesn't take, so quitting the IDE never waits for it; the waiting loops stop when
  the IDE starts closing.
- The download's progress comes from VS Code's CLI itself. Its page says only "downloading", but with `--log trace`
  (which is why the plugin starts `serve-web` with it) the CLI writes `Downloading server: <bytes>/<total> (<n>%)` to
  its output, some hundred times. That output is `~/.vscode-embed/serve-web.log`: while the page says "downloading",
  the plugin reads the end of that file twice a second and shows the newest amount as a progress bar
  (`SetupPage.DownloadPage`). A server started without the flag (by an earlier version of the plugin) writes no
  such line, and the bar then runs without an amount. After the last byte the CLI unpacks the archive, which it
  doesn't measure: the bar says so.
- The token is 32 random bytes, stored in a file readable only by you (`rw-------`), and passed **by file** so it never
  shows in `ps`. The page loads once with `?tkn=…`; VS Code then keeps it in a cookie and strips it from the URL.
- Output goes to `~/.vscode-embed/serve-web.log`. The server stops when IntelliJ quits (`Disposable`), unless
  **Keep VS Code Web Running After the IDE Quits** is on: then the next start finds it again through the record.
- `stop()` (used by the **Restart** action) destroys the process tree, waits, force-kills if needed, and waits until the
  port is free.

### 3.2 Installing the bridge — `server/VsCodeBridge.kt` + `build.gradle.kts`

- Gradle has a `vsix` task that zips `bridge/` + `bridge-vsix/` (manifest and content types) into
  `vscode-embed-bridge.vsix` and packs it into the plugin's resources.
- At startup the plugin checks `~/.vscode-server/extensions/vscodeembed.vscode-embed-bridge-<plugin version>/`. If it's
  missing, or its files aren't the vsix's (all but `package.json`, which VS Code rewrites), it extracts the vsix and
  runs VS Code web's own CLI, `~/.vscode/cli/serve-web/<commit>/bin/code-server --install-extension … --force`.
- The bridge version is the plugin version, so **every plugin release reinstalls the bridge**, and so does a plugin
  built again with the same version and another bridge: VS Code replaces an extension installed from a vsix of the
  version it has. During development we can also skip that and install the vsix directly, then reload the window
  (see §6).

### 3.3 The browser — `browser/BrowserPanel.kt`

- A `JBCefBrowser` (IntelliJ's JCEF wrapper) loads `http://127.0.0.1:<port>/?folder=<project dir>&tkn=…`, so VS Code
  opens the same folder as the IntelliJ project and Claude Code works in it.
- **When Chromium is loaded** (`browser/QuietStart.kt`; a Mac in in-process mode only): not while the IDE starts.
  The first `JBCefBrowser` of a run loads Chromium's library into the IDE's process, and that can crash the IDE if
  other threads are busy at that instant (§7, "The start-up crash"). The panel samples the IDE every 250 ms and
  waits until the IDE says the project is set up (`Observation.awaitConfiguration`: start-up activities, scanning,
  indexing, Gradle/Maven sync; the hooks that were weighed against it are listed below) and the JVM has loaded and
  JIT-compiled next to nothing for a second; 30 s at most, or until **Show Now**. Then it starts Chromium alone
  (`JBCefApp.getInstance()`) and creates the browser when `CefApp.getState()` says `INITIALIZED`. The IDE's log has
  a line each time: `loading Chromium into the IDE's process: <why>, <n> ms after VS Code web was ready (<what the
  last sample showed>)`, which also tells which limit kept a page waiting.
  Other hooks of the platform, and why not: `StartupManager.allActivitiesPassedFuture`,
  `UnindexedFilesScannerExecutor`, `AppLifecycleListener.appStarted`, `PerformanceWatcher` and
  `StartUpPerformanceService` are internal API; `DumbService` (smart mode) doesn't see scanning or a sync, and
  `Observation` includes it; a `backgroundPostStartupActivity` is a fixed few seconds after opening, whatever the
  project's size; `IdeEventQueue.addIdleListener` tells that *you* are idle, not the IDE; the status bar's
  background tasks (`ProgressManager.hasProgressIndicator`) include builds and anything else that may run for
  minutes without making the process busy. None of them says how busy the process is *now*, which is what the crash
  depends on: hence the JVM's own counters (classes loaded, JIT time) on top.
- **Keys:** while the page has focus, an `IdeEventQueue` dispatcher sends keystrokes to the page instead of IntelliJ's
  keymap (so Cmd+P, Esc and so on work in VS Code). A couple of "get me out" IDE actions are kept.
- **Popups:** `PopupHandler` cancels native popup windows; local URLs load in place, anything else shows a
  notification offering the system browser.
- **Title-bar actions:** ↻ **Reload** (reload the page; restart the server if it's gone) and **Restart** (stop and start
  the server). They're also in the gear menu.

### 3.4 Security — `browser/LocalOnly.kt`

The embedded Chromium may only talk to this machine: http(s)/ws(s) on loopback hosts, plus VS Code's webview frames
(`https://*.vscode-cdn.net`, which VS Code web uses to sandbox extension UIs such as Claude Code's). Everything else is
cancelled inside Chromium's request pipeline (`CefRequestHandler.onBeforeBrowse` and the resource request handler)
before any network access. There are 32 unit tests in `LocalOnlyTest`.

### 3.5 The layout: Claude Code's tabs, and no editor (bridge `lib/layout.js` + `browser/CoverEditor.kt`)

The panel is VS Code web as it is (its bars, its tabs, its bottom panel), with one difference: its editor is out of
sight unless there is something to look at in it. §4 has how.

- **Tabs.** Claude Code opens each conversation as an editor tab (`claudeCode.preferredLocation: panel`) in the group
  that already holds its tabs. Another one comes from Claude Code's own button in its tab strip (**Claude Code:
  Open**), which shows in the `claude` view too, or from the bridge's command **VS Code Embed: New Claude Code Tab**
  in VS Code's command palette (`claude-vscode.editor.open`, from Claude Code's group).
- **Settings** (bridge, `settingsPlan`). Three user settings, set only where you haven't set them yourself:
  `claudeCode.preferredLocation: panel`, `workbench.editor.useModal: off` (see §8) and `workbench.startupEditor: none`.
  `globalState` remembers which of them the bridge set: those it sets again when something changes them (Claude
  Code changes `preferredLocation` itself when it opens in a side bar). Nothing is set to hide any part of VS Code.
- **Claude Code Only** and **Show Editor** (title bar: two buttons, the one for the current view pressed; one
  toggle didn't show that there were two views) have the editor under Claude Code or beside it. Claude Code Only
  with no Claude Code tab open opens the last conversation, as at start-up. The choice is per folder
  (`editorWanted()`): what you last chose in this folder, kept in the extension's `workspaceState` (nothing is
  written to the folder); in a folder you never chose in, the setting `vscodeEmbed.showEditor`, which every press
  also updates (so it is what you last chose anywhere). A folder that isn't trusted yet and has no choice is one
  you open for the first time: `firstTimeHere()` records "shown" for it when the extension starts (before any
  layout: you may trust the folder in VS Code's own prompt a moment later), so it starts with all of VS Code and
  stays so after you trust it, until you press the button. A new folder that VS Code trusts already (a trusted
  parent folder) follows the setting.
- **VS Code's bars** are not the bridge's business: in the `claude` view the plugin draws Claude Code
  over the whole window (§4), and whatever is open in VS Code stays open under it. Two other ways don't work:
  - Hiding the activity bar with its user setting `workbench.activityBar.location: hidden` (the only way VS
    Code has), and removing the setting to show the bar. The setting is one for all VS Code web windows while each
    folder has its own view, and each window's extension host writes its own copy of the extension's `globalState`:
    one window's record of having set it overwrites another's, and the bar stays hidden for good, taken for your
    own choice.
  - Closing the side bars when entering the `claude` view, and telling which were open from
    `vscode.getEditorLayout` (the editor area is wider after a side bar closes) to bring them back with Show
    Editor. VS Code gives a closing side bar's focus to the active editor group; the editor group, focused while
    it is a strip, grows over Claude Code's. And the title bar's layout buttons open them again.

**Restricted Mode.** In a folder VS Code doesn't trust yet, VS Code turns Claude Code off. The bridge declares
`capabilities.untrustedWorkspaces: limited`, so it still runs there: when `vscode.workspace.isTrusted` is false it
covers nothing, brings the settings in line at once (`startUntrusted()`) and, once VS Code has restored its editors, opens
VS Code's Workspace Trust page (`workbench.trust.manage`) with its **Trust** button. It reports the view `editor`
where the editor is wanted (a folder opened for the first time, see Show Editor above), else `split`; a view
button pressed there only records the choice and reports the view again. On
`onDidGrantWorkspaceTrust` it closes that page and applies the usual layout; Claude Code then asks its own "Trust this
folder in Claude Code?" question.

### 3.6 Files from Claude → IntelliJ

Claude Code's file links are plain `<a href="src/Foo.java#L12-20">` elements inside its webview (a cross-origin iframe
on `*.vscode-cdn.net`). Files attached to a message are chips: `<div role="button"><span title="src/Foo.java">
Foo.java#12-20</span></div>`. There are two routes:

**Route A — intercept the click (`browser/LinkInterceptor.kt`, the main route).**
- JCEF lets the plugin run JavaScript in *any* frame, cross-origin included: on `onLoadEnd` for each webview frame we
  call `frame.executeJavaScript(...)` to install a **capture-phase** click listener on the document.
- For relative or `file:` hrefs it calls `preventDefault()` and `stopImmediatePropagation()`, so Claude Code never sees
  the click and VS Code opens nothing. It then does `console.log('__vscodeembed_open:' + href)`.
- A chip counts when its label is the name of the file in its tooltip, with or without lines; it is reported as
  `src/Foo.java#L12-20`. Other buttons with a tooltip are left to Claude Code. `LinkInterceptorIntegrationTest` clicks
  through both kinds in a real Chromium.
- The plugin listens to the browser's console (`CefDisplayHandler.onConsoleMessage`). When it sees the marker, it
  parses the path and `#L12` / `#L12-20` (`IdeOpener.openLink`) and opens the file in IntelliJ, selecting the range.
  A file name with no line goes to line 1 and clears the selection.
- If the href isn't a file in this project, the plugin calls `window.__vscodeEmbedReplay()` in that frame. The script
  re-clicks the same link with a bypass flag, so Claude Code handles it as usual.

> **Technique: `console.log` as a return channel.** Running JS in a frame is easy (`executeJavaScript`), but getting
> data *back* isn't: JCEF has no return value there. Logging a string with a unique prefix and catching it in
> `onConsoleMessage` is a simple, reliable reverse channel. The dev tool `vscodeembed_eval_js` (`browser/FrameScripts.kt`)
> uses the same trick to return results.

**Route B — editors VS Code opens anyway (bridge `forward()`).** For anything that still opens a text editor (Claude
running `vscode.open`, the Quick Open box), the bridge watches `onDidChangeActiveTextEditor`. It sends the file and
cursor or selection to the MCP tool `vscodeembed_open_file_at_line`. Unsaved files and diffs are never touched.
- Beside Claude Code's tabs (where such editors open), the tab **stays as the mirror** (§3.7): it is the file the IDE
  is about to show. The bridge makes Claude Code's group the active one again first, then asks the IDE. Were the
  tab closed after the IDE had the file, and the IDE's news arrived in between, the mirror would have opened the
  same file by then and be closed with it.
- With no Claude Code tab, or with the mirror turned off, the tab closes once the IDE has the file.

### 3.7 IntelliJ → Claude Code: the current file and selection chip

Claude Code shows "📄 Foo.java" or "18 lines selected" by reading VS Code's **active/visible text editor**. It can't
see IntelliJ. So the bridge keeps a **mirror**: a VS Code editor showing the same file and selection as IntelliJ.

- `TrackEditor` (Kotlin `ProjectActivity`) listens to IntelliJ's `FileEditorManagerListener` and `SelectionListener`.
  It writes `{path, startLine, endLine}` into `BridgeEvents` and bumps a version number. When focus is in the plugin's
  panel (no selected text editor), it keeps the last file rather than clearing.
- A selection being dragged changes many times a second, so `TrackEditor` passes on only the selection it settles on
  (200 ms); a switch to another file goes at once.
- The bridge **long-polls** the plugin's internal MCP tool, `vscodeembed_bridge(key, op = "events", sinceEditor, 15 s)`.
  The Kotlin side suspends on a `MutableStateFlow` tick until there's news, then returns JSON
  `{mentions, commands, editor}`. Commands from the panel's buttons are queued once and dropped if no bridge collects them within 20 s, so a click never takes effect minutes later.
- **How the bridge finds the IDE.** IntelliJ's MCP port isn't always 64342 (a second JetBrains IDE gets another one).
  For each project with a panel the plugin writes `~/.vscode-embed/ide/<hash of the project path>.json` with the MCP
  address, the IDE's name and a key (`IdeLink`); the bridge reads the file for the folder it has open
  (`bridge/lib/ide-link.js`). Both sides compute the file name the same way, and a test on each side pins it.
- **Why a key.** Every tool on IntelliJ's MCP server is visible to every MCP client, Claude Code included. If Claude
  called the events tool, it would take the mentions and commands meant for the bridge. So the bridge's operations
  are one tool that refuses calls without the key from the link file (readable only by you). It keeps well-behaved
  clients out; it isn't a defense against programs running as you.
- Calls for the bridge's own project (events, layout) carry `projectPath` and never fall back to another project.
  Only opening a file may: if the VS Code folder isn't an open IDE project, the file opens in whichever project the
  IDE picks.
- "Latest wins": if several updates arrive while one is being applied, only the newest is applied next.
- **Claude Code only reads the *active* editor** for its chip: a new file or selection counts only when
  `onDidChangeActiveTextEditor` or `onDidChangeTextEditorSelection` fires for the active editor. A merely *visible*
  editor is used once, at start-up, and only for its file name. With Claude Code in a tab of its own group, the mirror
  is never the active editor by itself, so the bridge makes the mirror's group the active one and then Claude's
  group again. Claude Code reads the file and selection; afterwards there's no active editor but the mirror is still
  visible, so it keeps the chip.
- **Without the keyboard focus, and in one command.** While the mirror's group is the active one, VS Code takes
  Claude Code's buttons off its tab strip, dims its tabs and adds the editor's items to the status bar: with VS
  Code's bars showing, a switch that lasts a few frames is a visible flicker. So `showCopy()` sends VS Code
  one `runCommands` with three steps, the first two being `_workbench.open` (what the API's `vscode.open` runs; it
  takes options the API doesn't pass on) for the mirror's group, with `preserveFocus: true`:
  1. open the file, with the selection. The active group stays as it is while the file loads;
  2. the same again with `activation: 1` (`EditorActivation.ACTIVATE`): the mirror's group becomes the active one,
     without the focus. The file is loaded by now, so this takes no time;
  3. the focus command for the group that was the active one (Claude's).
  VS Code runs 2 and 3 before it draws again: measured on the real page, no frame differs, and Claude Code's chip
  follows. The focus never enters the mirror, so nothing you type can land in it.
- **One tab, replaced in place.** Both opens carry `transient: true`: the file takes the place of the one
  the mirror showed, in the same tab. The API's `preview: true` does that only where preview tabs are on
  (`workbench.editor.enablePreview`); where they are off, the new file got a second tab and the bridge closed the
  first one after, so with the editor showing there were two tabs for a frame or two at every switch. A transient
  tab becomes an ordinary one when its group gets the focus (you click in it) or when something opens the file
  again without the option; the next switch then opens a second tab and the bridge closes the first, as before.
  `override: 1` (`EditorResolution.EXCLUSIVE_ONLY`) asks for the text editor, as `showTextDocument` does, also for
  a file type that another editor is registered for.
- **Step 3 is unconditional.** An editor that still holds the keyboard focus from earlier (VS Code's group
  with Claude Code is the active one, yet `activeTextEditor` is the mirror) makes its group the active one as soon
  as it gets another file: Monaco focuses its new view. Without the step, the bridge saw "already the active
  editor" and left it so: Claude Code's buttons were gone from its tab strip until you clicked in it.
- If a VS Code doesn't know these commands or options, the mirror never becomes the active editor: the bridge
  notices (no `onDidChangeActiveTextEditor` for it), says so in its log once, and from then on uses the API
  (`showTextDocument`), focuses the mirror's group and Claude's again.
- For git-ignored files Claude Code shows only the file name, never "N lines selected" (its own rule).
- When you click a link to the file the mirror already shows, Claude Code only moves the mirror's cursor (no new editor
  opens). The bridge catches that through `onDidChangeTextEditorSelection` with kind `Command` and sends the position to
  IntelliJ.

### 3.8 "Add to Claude Code" (IntelliJ → message box)

- `AddToClaudeCodeAction` (editor popup, tab popup, Project view, **Ctrl+Alt+K**) queues `Mention`s in `BridgeEvents`.
- The bridge gets them on the next long-poll:
  - Whole files and folders: `claude-vscode.addToChat(uri, uris)`.
  - Line ranges: Claude Code only builds `@file#L10-20` from the *active editor's selection*. So the bridge opens the
    file (in the hidden editor group, see §4) as the *active* editor, selects the lines, runs `claude-vscode.insertAtMention`, and
    closes the tab again. Then it focuses Claude Code's tab and shows IntelliJ's file and selection in the mirror
    again. (Not `claude-vscode.focus`: that also @-mentions the active editor's selection, which would add the
    mirror's lines a second time.)
- Mentions older than 180 s are dropped, so a pick made while VS Code web was down doesn't arrive much later.

### 3.9 Keeping the two sides on the same text (`editor/ChangedOnDisk.kt`, bridge `lib/changes.js`)

IntelliJ and VS Code web each hold their own copy of an open file, and meet only on disk. Two gaps follow from the
panel being *inside* the IDE's window.

**VS Code web → IntelliJ.** IntelliJ looks at the disk when its window becomes the active one, or a tab is opened
(its setting for syncing external changes, under **Settings → Appearance & Behavior → System Settings**). With VS Code in a window of its own that is enough: coming
back activates the IDE's window. Going from the panel to the IDE's editor activates nothing, so a file saved in
VS Code's editor, or written by Claude Code, kept its old text in an IDE tab that was already open, until
**Reload from Disk**.

- The bridge watches the folder (`createFileSystemWatcher('**/*')`, plus `onDidSaveTextDocument` for files outside
  it) and collects the paths for 100 ms (`changeBatcher`). It reports them with
  `vscodeembed_bridge(op = "changed", paths)`, one absolute path per line.
- `ChangedOnDisk.read` marks those files dirty and refreshes them (`VfsUtil.markDirtyAndRefresh`, asynchronous, not
  recursive). Marking them matters: the bridge's report can arrive before the IDE's own file watcher has noticed
  the change, and a refresh skips files that aren't marked. A path the IDE doesn't know is a new file: the nearest
  folder it does know is refreshed, which finds it.
- More than 200 paths in one batch (a build, a checkout) are not listed. The report is empty, the IDE does what it
  does on window activation (`VirtualFileManager.asyncRefresh`), and the bridge waits a second before the next one.
- The IDE's own saves come back through VS Code's watcher too. Refreshing a file whose time stamp the IDE already
  has changes nothing.
- An unsaved file in the IDE that also changed on disk raises the IDE's usual **File Cache Conflict** question.

> **Not a timer.** Refreshing every second or two would do the same with no bridge change, but it runs whether
> anything changed or not, and still lags. The bridge already has a file watcher and a channel to the IDE.

**IntelliJ → VS Code web.** Selected lines go to the bridge as line numbers (§3.7, §3.8), and VS Code and Claude Code
read the file from disk. Text typed since the last save has other line numbers there, or none: the bridge clamped
the selection to the old text, and lines added at the end were not sent at all.

- `mentionOf` saves the document first when it has unsaved text and a selection, and puts the time in `savedAt`
  (on the editor news and on a mention).
- VS Code reads a loaded file again only a moment after it changes on disk. So `documentOf` in the bridge waits
  until `onDidChangeTextDocument` has fired for that file since `savedAt`, for a second at most (a save that changed
  no text fires nothing). A file VS Code hadn't loaded is read fresh: nothing to wait for. Both run on the same
  machine, so the two clocks are one.

---

## 4. The flash, and the hidden editor (the hard part)

Every trick above needs VS Code to open *some* editor: the mirror for the chip, the temporary editor for line
mentions, and whatever Claude itself opens. The challenge was to make that **completely invisible**. This took the most
iterations, so here they are in order.

### Attempt 1: let the editor open, then close it

The VS Code tab showed for a moment and then closed. **Visible flash**, and you could see the layout jump.

### Attempt 2: Claude in the secondary side bar, maximized

We put Claude Code in VS Code's secondary side bar and maximized it, so it covered the editor area.
- **Problem:** VS Code un-maximizes the side bar whenever an editor change is *explicit*. Only VS Code's built-in chat
  can open editors with `isExplicit: false`; extensions can't. So every mirror swap briefly showed the editor.
- We added a 150 ms watchdog that re-maximized it, `visibleRanges` tricks, and `opacity: 0` CSS on the editor area.
- **Measured:** with a frame-by-frame recorder (§6), each swap still un-hid the editor (216 px) and the side bar
  (166 px) for **32–44 ms**: 2–3 frames, enough for the eye to catch. CSS can hide *content*, but not the *layout*
  jumping.
- It also had a side effect: the side-bar Claude and an editor-tab Claude could both exist (two Claude views).

### Attempt 3: make the page wider with CSS

The idea: widen `body` so the editor area sits beyond the right edge. **Doesn't work.** VS Code lays itself out from
`window.innerWidth`, not from the body's CSS size, so it ignored the change.

### Attempt 4: make the *browser* wider than the panel

If VS Code reads `innerWidth`, change `innerWidth`: the Chromium view was laid out 420 px wider than the tool window
(a Swing panel with its own `doLayout`), and Swing never painted the extra part. The bridge sized two side-by-side
editor groups in pixels so that the border fell exactly at the panel's edge: Claude Code in the visible group, all
other editors in the one off-screen.

It worked: no flash, no layout jump. But it had a price:
- VS Code believed in a window wider than the one you saw, so everything it centers or puts at the right edge
  (notifications, the command palette, dialogs) needed style rules to pull it back into view.
- The pixel sizes were only right until the tool window was resized: a debounced relayout, and later a style
  rule pinning Claude Code's panel to the visible width, covered the gap.
- It was a mode of its own ("Claude Code Only") with VS Code's bars and tab strip hidden by settings, next to a "Full
  VS Code" mode without any of it. And with the tabs hidden, there was one conversation at a time.

### What we do now: stack the editor under Claude Code, and draw Claude Code over it

The page is exactly as wide as the tool window. The bridge keeps **two editor groups**:

- **Group 1: Claude Code's tabs**, one per conversation.
- **Group 2: "the editor"**: the mirror, temporary editors for line mentions, files on their way to IntelliJ, diffs,
  and whatever else opens.

and one of three views (`bridge/lib/layout.js`, `viewFor`):

| View | When | Editor groups |
|---|---|---|
| `claude` | nothing to look at in group 2 | stacked: group 2 is a strip below group 1 (VS Code's minimum is 70 px) |
| `split` | group 2's active tab is a diff, a preview, Settings, … | side by side, 45 / 55, until that tab closes |
| `editor` | you pressed Show Editor | side by side, until you press Claude Code Only |

```js
// bridge/extension.js, ensureLayout()
const { mode, layout } = viewFor({ claude: !!claudeTab(), showEditor, special });
if (mode === 'claude' && !(await tellView(mode))) continue;   // the plugin covers first…
await vscode.commands.executeCommand('vscode.setEditorLayout', layout);   // …then the editor moves under
if (mode !== 'claude') await tellView(mode);                   // and uncovers after it has moved beside
```

In the `claude` view, the plugin draws Claude Code's tabs and panel over VS Code's whole window: the strip, and
VS Code's title bar, activity bar, side bars, bottom panel and status bar. VS Code web doesn't draw a webview
tab inside its editor group: it draws it in an element of its own on top of the workbench
(`.webview-overlay-content`, with the webview's `<iframe>` in it) and keeps that element over the group with inline
styles (`top: anchor(top); height: anchor-size(height)`, CSS anchor positioning). A style sheet's `!important` wins
over inline styles, so the plugin's style sheet (`CoverEditor.STYLE`) sets that element's edges itself, and takes
the tabs of Claude Code's group (the first group's `.title`) to the top of the window:

```css
/* COVERED = body.vscodeembed-cover:has(iframe[src*="extensionId=anthropic.claude-code" i]) */
COVERED .part.editor .split-view-view:first-child > .editor-group-container > .title {   /* Claude Code's tabs */
  position: fixed !important; top: 0 !important; left: 0 !important; right: 0 !important; width: auto !important;
  z-index: 41 !important; anchor-name: --vscodeembed-tabs;
}
COVERED .part.titlebar, COVERED .part.titlebar * { visibility: hidden !important; }       /* under the tabs */
body.vscodeembed-cover .webview-overlay-content:has(iframe[src*="extensionId=anthropic.claude-code" i]) {
  top: anchor(--vscodeembed-tabs bottom, anchor(top)) !important;           /* else: VS Code's own edge */
  left: 0 !important; right: 0 !important; bottom: 0 !important;
  width: auto !important; height: auto !important;
  z-index: 40 !important;                                                   /* over VS Code's parts; under menus */
}
body.vscodeembed-cover div:has(> .webview-overlay-content iframe[…]) { clip-path: none !important; }
/* a plain background under the panel and the tabs, where there is a Claude Code panel and there are tabs */
body.vscodeembed-cover:has(.webview-overlay-content iframe[…]):has(.part.editor … > .title) .monaco-workbench::after {
  content: ''; position: fixed; inset: 0; z-index: 39; background: var(--vscode-editor-background);
}
```

What cost a build, or an afternoon on the live page, to learn:
- **The element around the panel is a stacking context** (its `clip-path`), so the panel's `z-index` only counts
  inside it until the `clip-path` is gone.
- **`:has()` can't be nested.** A rule with `:has(… :has(…))` is dropped whole, silently.
- **The tabs can be taken out of the editor area** with `position: fixed`: none of the elements around them has a
  `transform`, a `contain` or a filter, which would make a box of its own for fixed positioning (they only clip,
  and clipping doesn't hold a fixed element). The panel's top is anchored to them; the anchor comes before the
  panel in the page, which anchoring between two fixed elements needs.
- **The title bar can't just be covered.** Its left, centre and right parts have `z-index: 2500`, and its menu is
  `visibility: visible` whatever its parent is. Hence `visibility: hidden` on the title bar and on everything in
  it, while covered. VS Code's quick input (2550), menus and dialogs are above that and still show.
- **Only while a Claude Code webview is in the page** (`:has` on `body`): the class is on from the moment the page
  loads, and without that the tabs of an empty first group would sit on a hidden title bar until Claude Code opens.
- **Between two tabs there is no panel at all.** VS Code hides the panel you leave (`visibility: hidden`)
  before the next one shows, and a new tab's `.webview-overlay-content` is in the page a frame or two before its
  `<iframe>` is, so the panel's rule (`:has(iframe…)`) doesn't match it yet: for some 20 ms VS Code's activity bar
  and editor area showed through, as a flash at the left edge on every new Claude Code tab. Hence the background
  on the workbench's `::after` (VS Code doesn't use it), at `z-index: 39`: the workbench is the stacking context of
  VS Code's parts (its borders are at 35), of the panel (40) and the tabs (41). It is there only if both a Claude
  Code panel of the kind the rules move and the tabs are found (two `:has()` side by side are fine, unlike one in
  another): should VS Code rename either, its own page shows as before, not an empty one.

So the plugin checks itself: 1.5 s after each switch, `CoverEditor.CHECK` measures Claude Code's tabs and panel
against the window on the real page and the result goes to the IDE's log (`cover on: Claude Code's panel (…) under
its tabs (…) fills the window (…)`, or a warning that it doesn't).

- **Why still stacked, not side by side:** when the cover comes off for something to look at, the editor is where
  it was put last, and VS Code's layout isn't changed twice. Nothing depends on pixel sizes, so a resize needs no
  relayout.
- Everything VS Code does in group 2 (the mirror swapping files, temporary editors) happens under Claude Code's
  panel. VS Code's layout doesn't change while it does. What would still show is group 2 becoming the *active* group
  (Claude Code's tab strip changes then): §3.7 says how the bridge avoids that.
- The frame's address names its extension, so only Claude Code's webview is stretched. Nothing of VS Code is
  closed, moved or set for the cover (but see the narrow window, below): its side bars, bottom panel and bars are under it as they were, and whatever
  a shortcut opens there opens under it too (so the keyboard focus can be in something you don't see; a click in
  Claude Code takes it back).
- **What is under the cover still takes its room.** VS Code lays out its side bars first and gives the editor area
  what is left: in a window narrower than the bars' smallest widths (activity bar 48 px, side bar 170 px,
  secondary side bar 162 px: some 390 px with both open) the editor area is 0 px wide, and VS Code then hides the
  webviews in it (`visibility: hidden` on `.webview-overlay-content`, the same as for a tab that isn't the active
  one, so no style rule can undo it for the right panel only). The cover showed its plain background and nothing
  else. The page watches for that (`CoverEditor.ROOM_WATCH`: the cover on, a Claude Code panel in the page and
  none drawn, the editor area a sliver, on a resize of the window or of the area) and says so; the plugin posts
  `vscodeEmbed.makeRoom`, and the bridge closes the side bar, the secondary side bar and the bottom panel
  (`workbench.action.closeSidebar`, `closeAuxiliaryBar`, `closePanel`). Only then: with room for everything,
  nothing is closed. Measured on the live page by giving VS Code a smaller `innerWidth`: with both bars open the
  panel went at 390 px; with them closed it shows down to 60 px.
- The plugin sets the `vscodeembed-cover` class in the `claude` view only.
- **If a VS Code update renames these elements**, the rules match nothing or fall back to VS Code's own edges: VS
  Code's bars show around Claude Code, or the editor group as a strip below it, everything works, and the IDE's
  log says so. It is the one place where the plugin depends on VS
  Code's page (ten class names).
- With **no Claude Code tab** (you closed the last one, or Claude Code isn't installed) the bridge leaves VS Code's
  groups alone and nothing is covered.
- With **files opening in VS Code** (`vscodeEmbed.openFilesInIntelliJ` off), a plain file is something to look at
  too, except the mirror.
- `CoverEditorIntegrationTest` (`./gradlew integrationTest`) checks the rules in a real Chromium, on pages built like
  VS Code's: stacked, side by side, and with VS Code's elements renamed. It can't tell whether VS Code still builds its
  page that way.

### Where Claude Code's tabs go

- Claude Code opens a new conversation in the group that already has Claude Code tabs. With none, it uses the only
  group if that is empty, and otherwise starts a new group beside the active one.
- So a Claude Code tab can turn up outside group 1 (at start-up with other tabs restored; a conversation picked from
  🕘 while the editor has focus). `moveClaudeFirst()` runs on every tab change: it finds an active Claude Code tab
  outside group 1, focuses its group, and runs `workbench.action.moveEditorToFirstGroup`.
- `vscode.setEditorLayout` merges extra groups into the last one, which tidies up anything that opened "beside".

---

## 5. Things we decided *not* to do

- **Patching Claude Code.** The plugin doesn't touch the extension's bundle. Links work through interception (§3.6)
  instead.
- **Dictation (microphone).** Claude Code disables voice input in remote/web sessions. That's tracked upstream
  (anthropics/claude-code #97939, #108598). A personal script that patches your local copy is possible but stays
  outside this repo.
- **macOS Accessibility / System Events to send keystrokes.** It's a big permission, and we never needed it.
  Everything is driven through MCP and VS Code commands.

---

## 6. How it was built and tested without clicking

The most useful lesson: **give yourself tools to see and drive the thing you're building.** These dev-only MCP tools
(they exist only while IntelliJ's registry key `vscodeembed.dev.tools` is on: `VsCodeEmbedDevToolset.isEnabled()`)
let an agent (Claude, through `scripts/idea_mcp.py` or the `idea` MCP server) do the whole loop alone:

| Tool | What it gives you |
|---|---|
| `vscodeembed_screenshot` | Paints the tool window's Swing component into a PNG: what the user actually sees |
| `vscodeembed_eval_js(script, frameUrlContains)` | Runs JS in any frame (main page or Claude's webview) and returns the result through the `console.log` marker channel |
| `vscodeembed_vscode_command(command, args)` | Runs any VS Code command through the bridge's long-poll and returns its result |
| `vscodeEmbed.dev.state` (a bridge command) | JSON of editor groups, tabs, active/visible editors and the mirror |
| `vscodeembed_open_file_at_line(..., focus=false)` | Opens a file in IntelliJ *without stealing focus*, for tests |
| `vscodeembed_add_to_claude_code` | Same as the menu action, scriptable |

Typical loops:

- **Fix the bridge:** edit `bridge/` → `./gradlew bridgeTest` (the MCP client, the link file and positions, and the
  extension itself against a stand-in VS Code and IDE) → `./gradlew buildPlugin` → install the vsix with
  `code-server --install-extension … --force` → run `workbench.action.reloadWindow` through `vscodeembed_vscode_command`
  → read the bridge log (`~/.vscode-server/data/logs/<session>/exthost*/vscodeembed.vscode-embed-bridge/VS Code Embed.log`)
  → screenshot. No IntelliJ restart needed.
- **Measure a flash:** in `eval_js`, record `getBoundingClientRect()` of the editor part and Claude's group on every
  `requestAnimationFrame` while IntelliJ switches files, then look for frames where something moved. That's how the
  32–44 ms un-hide in attempt 2 was found and how the off-screen layout of attempt 4 was verified.
- **Find what takes space:** list every `.monaco-workbench .part` with its left and width. That found the leftover
  auxiliary bar.
- **Test a link:** in the webview frame, `document.querySelector('a[href*="Foo.java"]').click()`, then check that IntelliJ
  opened it and that `dev.state` shows no new VS Code editor.
- **Test recent chats:** click "Session history", click a session item, then check `dev.state` (one Claude tab, in
  group 1, with the new title).
- **Detect a page reload:** `performance.now()` in the main frame tells you how long ago the page loaded.

Rules learned the hard way:
- **Tests must not touch the user's real files or focus.** An early test selected lines in a real file *with
  focus* while the user was typing, and the typing replaced them. Use a scratch file and `focus=false`.
- **Never print the connection token.** Scripts redact `tkn=` from anything they log.

---

## 7. VS Code and Claude Code facts worth knowing

- **Scrolling:** IntelliJ 2026.3 runs JCEF out of process by default (registry
  `ide.browser.jcef.out-of-process.enabled`): input events and frames cross a process boundary and the panel scrolls
  sluggishly, although the page renders at 60 fps. In-process mode scrolls smoothly, so it is the plugin's default:
  the first time the panel opens, the plugin turns the key and says so, once per IDE (`InProcessMode`: a
  notification with **Restart IDE** and **Keep Out-of-Process Mode**, and a ⚙ toggle); the TamaCat Web Browser
  plugin recommends the same mode.
  The browser asks for a native (windowed) view, `setOffScreenRendering(false)`: Chromium then gets the Mac's scroll
  gestures itself. IntelliJ allows that only in-process; out of process it logs "Trying to create windowed browser
  when remote-mode is enabled" and uses off-screen rendering. A native view can't be painted by Swing, so the
  screenshot dev tool shows black.
- **Resizing** (`browser/SteadySize.kt`): JCEF gives Chromium every size the panel goes through while you drag the
  tool window's edge, and each one has VS Code web lay its workbench out again (in JavaScript) and Claude Code its
  conversation: the drag stuttered. The browser now sits in a holder that keeps it at the size it has until the
  size has stopped changing for 100 ms; every new size starts that wait again, so one layout follows a drag,
  however long it was. Holding back the size wasn't all: JCEF moves and clips a native view whenever Swing
  paints its component (`CefBrowserWr.doUpdate`, called from `paint`), and the Mac's main thread carries that out
  later, so after a quick drag back and forth the view went through every place again. While a size waits, the
  holder doesn't paint the browser, and JCEF tells the view nothing: it stays where it is, over what the IDE
  draws there if the panel got smaller, and where the panel got larger the holder shows in VS Code's editor
  colour. (Off-screen, Swing paints the browser itself: it is painted as ever, cut off at the panel's edges.)
  The white flash was something else: VS Code web's `html` and `body` have no background,
  only the workbench in them has, and Chromium fills the part of its view that the page hasn't been drawn in yet
  (what a larger size adds) with the page's background, white when there is none. `PageBackground` sets the
  editor colour on `html` and keeps it in step with VS Code's theme, so that part is in the colour of what comes.
- **What the IDE shows over a native view** (`browser/MouseOverBrowser.kt`): its popups and menus are windows of
  their own and work. Balloons (notifications among them) are Swing components in the window's layered pane, under
  the native view; for those the IDE has `HwFacadeHelper` (`BalloonImpl.MyComponent` and `.ActionButton` extend
  `HwFacadeJPanel` / `HwFacadeNonOpaquePanel`): a `JWindow` over the browser with the balloon's picture, made with
  `JdkEx.setIgnoreMouseEvents(window, true)`. So the mouse goes through it, to the IDE's window, where the native
  view is on top at that spot: the balloon shows and can't be clicked. The plugin puts a window of its own over the
  part of each such balloon that overlaps the browser: opaque black at 1 % window opacity (a window that is
  transparent per pixel lets the mouse through), not focusable, no shadow. An `IdeEventQueue` dispatcher takes the
  mouse events of those windows out of the queue and posts them again with the IDE's window as their source, at the
  same spot: AWT's own dispatcher then finds the balloon, with enter/exit, drags and the wheel as usual, and
  listeners that look at every event (a balloon's own, for clicks outside it) see each once. The cursor is copied
  from the component under the mouse. The balloons are recognised by the names of those two classes (internal API,
  so not by type); a test fails if the IDE renames them.
- **The start-up crash (in-process, Mac):** Chromium's library replaces the process's default malloc zone in a
  static constructor, i.e. inside `dlopen` (`allocator_shim_override_apple_default_zone.h`,
  `InitializeDefaultMallocZoneWithPartitionAlloc`): it registers its zone, unregisters the system's, and registers
  the system's again. Between the last two, a `free()` of system-zone memory on another thread reaches Chromium's
  zone, which looks through the registered zones for the owner, finds none, and stops the process
  (`TryFreeDefaultFallbackToFindZoneAndFree`: `PA_CHECK(false)`, on arm64 `brk #0`). Chromium's own comment says
  so. Chrome avoids it by registering a "delegating" zone in its executable while the process has one thread
  (`early_zone_registration_apple.cc`); the IDE's launcher has no such thing, and `cef_server` doesn't need one. In
  the crash reports: `EXC_BREAKPOINT` in `Chromium Embedded Framework` at one and the same offset, called straight
  from a JVM function that frees (`PlaceholderEntry::remove_seen_thread` under `JVM_DefineClassWithSource`, a
  handshake's queue), 2-3 s after launch, with a `CefStartup-thread` alive (`CefApp.startupAsync` loads the library
  there). Three in some 25 in-process starts while the panel created its browser as soon as its tool window was
  restored. `QuietStart` moves the load to a quiet moment; that lowers the odds and can't make them zero. A fix
  would be JetBrains' (the early registration in the launcher) or a native library of ours doing the same, which we
  haven't taken on.
- Claude Code takes its context chip from the *active* text editor (and its selection); `visibleTextEditors` only
  matter at start-up (file name only) and for keeping the chip: when the active editor becomes undefined, it keeps the
  chip only if some editor is still visible, which is why the mirror stays open.
- `claude-vscode.focus` inserts the active editor's selection as an @-mention.
- Modal editors (Workspace Trust, Settings, …) form their own editor part with its own groups (viewColumn 3, 4),
  and `vscode.setEditorLayout` applies to the active part, so it would split a modal. The bridge's settings include
  `workbench.editor.useModal: "off"`: those editors open as normal tabs in the editor group, which switches the view
  to split. VS Code reads it at start-up (next window load).
- Useful Claude Code commands: `claude-vscode.addToChat(uri, uris)`, `claude-vscode.insertAtMention`,
  `claude-vscode.focus`, `claude-vscode.editor.open`, `claude-vscode.editor.openLast`.
- Settings: `claudeCode.preferredLocation` (`sidebar` | `panel`).
- VS Code web: user settings live in the browser; machine settings are in
  `~/.vscode-server/data/Machine/settings.json`. `workbench.action.restartExtensionHost` doesn't exist in the web
  build, so use `workbench.action.reloadWindow`.
- `vscode.open` with a plain string argument fails; pass a `Uri`, or use `showTextDocument`.
- Opening editors right after focus commands can race ("Could NOT open editor"); `preserveFocus: true` avoids it.

---

## 8. Size

Non-test lines in the repo (blank lines and comments included):

| Area | Files | Lines |
|---|---|---|
| Plugin, Java | 11 | 1,066 |
| Plugin, Kotlin | 3 | 473 |
| Bridge, JavaScript | 1 | 629 |
| **Product code total** | **15** | **2,168** |
| plugin.xml, package.json, Gradle, vsix manifest | | ~180 |
| `scripts/e2e.py` (test driver) | 1 | 125 |
| **Everything except tests** | | **2,473** |
| Unit tests (`LocalOnlyTest`) | 1 | 57 |

Without blank lines and comments, the bridge is about 530 lines of code.

---

## 9. Where to start reading

1. `src/main/resources/META-INF/plugin.xml`: everything the plugin registers. Sources are Kotlin, under
   `src/main/kotlin/dev/vscodeembed/`, by package: `browser/`, `server/`, `bridge/`, `editor/`, `actions/`, `mcp/`.
2. `browser/BrowserPanel.kt`: the browser, the view the bridge reports, Reload/Restart; `browser/CoverEditor.kt`: the one style in VS Code's page.
3. `bridge/extension.js`: read `activate()` first, then `ensureLayout` (with `bridge/lib/layout.js`), `showMirror`, `forward`, `addToClaude`.
4. `bridge/BridgeEvents.kt`: the event queue (`BridgeEvents.take`) both directions go through.
5. `browser/LinkInterceptor.kt` + `editor/IdeOpener.kt` (links parsed by `editor/FileLink.kt`): the click → IntelliJ path.
