# Setting up Claude Code GUI: VS Code Embed

Claude Code's VS Code panel inside IntelliJ, with Claude's file links opening in IntelliJ's editor.
About 10 minutes, once. macOS, Windows or Linux. Shortcuts below are the macOS ones: on Windows and Linux, use Ctrl
instead of Cmd.

## Before you start

- **IntelliJ IDEA 2026.3 or newer**
- **Visual Studio Code**, installed the usual way (macOS: in `/Applications`; Windows: the User or System installer;
  Linux: .deb, .rpm or Snap) or with its `code` command on PATH, with the **Claude Code** extension, and you signed in to Claude Code

The plugin shows *VS Code web* (VS Code running in a browser, served from your own computer) inside IntelliJ.
VS Code web keeps **its own extensions and settings**, separate from desktop VS Code, so Claude Code gets installed
there too (step 4). Desktop VS Code is never changed.

## 1. Turn on IntelliJ's MCP server and connect Claude Code to it

IntelliJ → **Settings → Tools → MCP Server**:

1. Tick **Enable MCP Server** → in the *Enable MCP Server?* dialog, **Enable**.
2. In **Clients Auto-Configuration**, find **Claude Code** → **Auto-Configure** → **Configure with HTTP Stream
   transport**. The row then says **Configured (HTTP Stream)**.
3. **OK**.

That's it. The first tick lets the plugin open files in IntelliJ; the second lets Claude Code use IntelliJ itself
(open files, find usages, check for errors, refactor), in the plugin's panel and in the `claude` CLI alike.

Good to know:

- **HTTP Stream**, not SSE or Stdio: that's the transport the plugin uses too. The address is
  `http://127.0.0.1:<Port>/stream` (Port is on the same page, normally 64342). `http`, not `https`: it only listens on
  your own computer. The plugin finds the address by itself, whatever the port.
- **No Claude Code row?** Install Claude Code first (step 4 for VS Code web, or the `claude` CLI), then come back here.
  Or register it from Terminal instead:
  `claude mcp add --scope user --transport http idea http://127.0.0.1:64342/stream`
- **Row says *port mismatch*?** The port changed: click **Auto-Configure** again.
- **Check:** in the panel, start a new chat and ask Claude *"which MCP tools do you have from IntelliJ?"*

## 2. Install the plugin

**From the Marketplace:** IntelliJ → **Settings → Plugins → Marketplace** → search **Claude Code GUI: VS Code Embed** → **Install** →
restart IntelliJ.

**From the release file**, for a version the Marketplace doesn't have yet (JetBrains reviews every update before it
appears there, which takes a couple of working days):

1. Open the [Releases page](https://github.com/basedrive-ai/vs-code-web-embed-intellij-public/releases). In the
   newest release, under **Assets**, download `vscode-embed-<version>.zip`. Not *Source code*: that one isn't the
   plugin.
2. Keep it as a zip: don't unzip it. Safari unzips downloads by itself: if you got a folder, turn off **Safari →
   Settings → General → Open "safe" files after downloading** and download it again.
3. IntelliJ → **Settings → Plugins → ⚙ (gear) → Install Plugin from Disk…** → pick the zip.
4. Restart IntelliJ.

## 3. Open the panel

**View → Tool Windows → Claude Code GUI: VS Code Embed** (it docks on the right).

The panel checks what it needs and shows a short **Set up Claude Code GUI** list if anything is missing:

1. **Visual Studio Code**: not found → **Download Visual Studio Code** and install it.
2. **IntelliJ's MCP server**: off → **Open MCP Server Settings** → tick **Enable MCP Server** (step 1).
3. **Claude Code in VS Code web**: VS Code web keeps its own extensions, so Claude Code goes in once more →
   **Install Claude Code**.

The list updates by itself as you finish a step, and VS Code appears when all three are ready. **Continue Anyway**
opens VS Code with what there is. To see the list again later: ⚙ (the panel's gear menu) → **Setup…**

The first time, the panel shows *Downloading VS Code web*, with a progress bar, while VS Code downloads its web
version (some 250 MB). That is Microsoft's software, VS Code Server, which your VS Code downloads itself from
Microsoft's servers: the plugin downloads nothing of its own. It takes a few minutes, often 3 to 5 depending on your
connection, and happens once. There is nothing to do but wait, and you can go on working in the IDE meanwhile: VS Code
appears by itself, with Claude Code filling the view.

**"Do you trust the authors of the files in this folder?"** (VS Code's *Restricted Mode* prompt) appears the first
time VS Code web opens a project. Choose **Yes, I trust the authors**, for a project you trust. In Restricted Mode,
VS Code turns off most extensions, Claude Code included. To skip the question for every project in one folder (say `~/dev`), tick **Trust the authors of all files
in the parent folder** first.

Clicked *No*? The view then shows VS Code's **You are in Restricted Mode** page: click **Trust**, and Claude Code
appears (it asks once more, for its own settings). Later: **Cmd+Shift+P → Workspaces: Manage Workspace Trust**.

## 4. If Install Claude Code doesn't work

Install it by hand, either way:

**From a normal browser**

1. In the panel: ⚙ → **Open in Browser**. This project's VS Code web opens in your browser.
2. In that tab: **Extensions** (left bar) → search **Claude Code** (publisher Anthropic) → **Install**. Close the tab.

**Or from Terminal**

```bash
"$(ls -td ~/.vscode/cli/serve-web/*/ | head -1)bin/code-server" --install-extension anthropic.claude-code
```

Then press **↻ Reload** in the panel.

## 5. Sign in and try it

1. Sign in to Claude Code in the view. Sign-in pages can't load inside it: IntelliJ shows a notification with
   **Open in system browser**; use it. If sign-in doesn't complete, sign in from the normal browser tab of step 4,
   then press ↻ in the view.
2. Ask Claude about a file and click the file link in its answer: it opens in IntelliJ at that line.

Done. From now on: open IntelliJ, open the **Claude Code GUI: VS Code Embed** tool window. This guide comes with the plugin: ⚙ → **Guide**
opens it in an editor tab.

## Everyday notes

- **Hide the view** (its icon, or Shift+Esc): VS Code and Claude keep running.
- **Quit IntelliJ**: VS Code web stops, with anything running in it (terminals, Claude tasks). To keep it running
  across IntelliJ restarts: ⚙ → **Keep VS Code Web Running After the IDE Quits**. **Restart** still stops it.
- **↻ Reload** reloads the view (and starts VS Code web if it stopped). **Restart** (title bar or ⚙) stops and starts
  VS Code web: use it if things go wonky.
- **The two view buttons** (the first two in the title bar; the one for the view you are in is pressed):
  **Claude Code Only** (the chat icon) has Claude Code fill the view: VS Code's editor is out of sight, and shows by
  itself while it has something to look at, such as an edit Claude proposes. **Show Editor** (the window icon) shows
  all of VS Code, its editor beside Claude Code. Each project keeps its own choice. A project you open for the first
  time, which VS Code doesn't trust yet, starts with the editor showing: all of VS Code, for what a new folder asks
  first (trusting it, signing in, the extensions it recommends). Press **Claude Code Only** to have Claude Code only.
- **Several conversations**: each is a tab. Claude Code's own button at the right end of its tab strip
  (**Claude Code: Open**) starts another; Claude Code's 🕘 button reopens earlier ones.
- **VS Code's bars**: with **Show Editor** the view is all of VS Code web (Explorer, Extensions, terminal, status
  bar); hide what you don't want from VS Code's own **View → Appearance** menu. Without it, Claude Code's tabs and
  panel fill the whole view, over all of that: what is open in VS Code stays open under them and is there again
  with **Show Editor**. One exception: in a view too narrow for them (some 400 px with both of VS Code's side bars
  open), the side bars would leave Claude Code no room, so the plugin closes them and the bottom panel; with
  **Show Editor** they are a click away in VS Code's activity bar. VS Code's command palette (Cmd+Shift+P), menus, dialogs and notifications show over Claude
  Code either way.
- **Claude sees your IntelliJ editor**: the current file or selected lines show in Claude Code's context chip.
- **Everything else in VS Code**: Cmd+Shift+P. The buttons are there too: **VS Code Embed: New Claude Code Tab**,
  **Show Editor**, **Hide Editor**.
- **Files open in VS Code instead**: **VS Code Embed: Toggle Opening Files in IntelliJ**.
- **Dictation**: Claude Code hides its microphone in VS Code web (it counts as a remote session, though it runs on
  your own computer). Use your computer's own dictation in Claude's message box (macOS: press 🌐/fn twice), or
  Claude Code in desktop VS Code or the `claude` CLI (`/voice`).
- **Smooth scrolling**: IntelliJ runs its embedded Chromium in a separate process by default, which makes the view
  scroll slowly. So the first time the view opens, the plugin turns on the IDE's in-process mode and tells you: it
  is an IDE-wide setting and takes effect after a restart (**Restart IDE** on the notification; **Keep Out-of-Process
  Mode** leaves the IDE as it was). Later: ⚙ → **Chromium In-Process Mode (Smoother Scrolling)**. In-process, the view is a native
  Chromium view and scrolls like a browser. On a Mac, the view then says **Waiting for the IDE to finish starting …**
  for a few seconds after the IDE starts (30 at most): loading Chromium into an IDE that is still starting can crash
  it. **Show Now** on that page skips the wait.

## Updating

Installed from the Marketplace: IntelliJ offers updates itself (**Settings → Plugins → Installed**). A new version gets
there a couple of working days after its release, once JetBrains has reviewed it.

Installed from the release file, or not waiting for that: download the new zip from the
[Releases page](https://github.com/basedrive-ai/vs-code-web-embed-intellij-public/releases) → **Install Plugin from
Disk…** → restart IntelliJ (step 2). It replaces the version you have: no need to uninstall first.

Either way, the bridge updates itself.

## Troubleshooting

| Problem | Fix |
|---|---|
| *Couldn't start VS Code web* | Is Visual Studio Code installed (or `code` on PATH)? Details: `~/.vscode-embed/serve-web.log` (Windows: `%USERPROFILE%\.vscode-embed\serve-web.log`). Then ↻. |
| *You are in Restricted Mode* page, or Claude Code missing | The project isn't trusted: click **Trust** on that page, or **Cmd+Shift+P → Workspaces: Manage Workspace Trust** → **Trust** (step 3). |
| File links open in VS Code | IntelliJ's MCP server is off (⚙ → **Setup…**), or VS Code web hasn't loaded the bridge: ↻ Reload. |
| Claude Code isn't visible, or a chat from 🕘 doesn't show | Press ↻ Reload. Still wrong: **Restart**. |
| VS Code's bars show around Claude Code, or a strip of its editor below it | Press ↻ Reload. If it stays, a VS Code update changed its page: please report it with ⚙ → **Copy Diagnostics**. Everything still works. |
| VS Code's bars are gone in the **Claude Code Only** view | As meant: Claude Code fills the whole view then. **Show Editor** shows all of VS Code. |
| Parts of VS Code are missing with **Show Editor** on (tabs, title bar, status bar, activity bar) | They are hidden in VS Code itself: its **View → Appearance** menu shows them again. |
| No Claude Code tab is open | **Claude Code Only** in the title bar opens one. |
| Claude says it has no IntelliJ tools | Claude Code isn't connected to IntelliJ's MCP server, or the server is off (both in step 1). Check with `claude mcp list`; then start a new chat. |
| Scrolling is slow | The IDE hasn't restarted since the plugin turned on in-process mode, or the mode is off: ⚙ → **Chromium In-Process Mode (Smoother Scrolling)** (ticked = on) → **Restart IDE**. |
| A notification of the IDE over the view can't be clicked (in-process mode) | It should react as anywhere else. Should one not: the same notification is in the IDE's **Notifications** tool window (the bell in the tool window bar), and please report it. |
| The IDE crashes a few seconds after it starts (Mac, in-process mode) | Start it again: it happens only at the moment Chromium is loaded, once per start, and the view waits for a quiet moment to do it, which makes it rare. If it keeps happening, turn off ⚙ → **Chromium In-Process Mode** (scrolling is slow then) and please report it. |
| "Only opens local pages" | By design: use **Open in system browser** in the notification. |
| *didn't accept the plugin's token* | A VS Code web left over from before: press **Restart** in the title bar. |
| Add to Claude Code does nothing, or *Claude Code hasn't received it* | VS Code web isn't connected to IntelliJ: ⚙ → **Setup…** shows whether the MCP server is on; then ↻ Reload. |
| Reporting a problem | ⚙ → **Copy Diagnostics** and paste it into your report: versions, and what is installed, running and connected. Send it to basedrivetechnologies@gmail.com. |

## Uninstalling

1. **Settings → Plugins → Claude Code GUI: VS Code Embed → Uninstall** → restart IntelliJ.
2. Optional: delete `~/.vscode-embed`. VS Code web's own files: `~/.vscode-server`, `~/.vscode/cli/serve-web`.
   The bridge set three of VS Code web's user settings, where you hadn't set them yourself
   (`claudeCode.preferredLocation`, `workbench.editor.useModal`, `workbench.startupEditor`): they only matter in VS
   Code web, and you can remove them in its settings.
