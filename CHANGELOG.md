# Changelog

All notable changes to Claude Code GUI: VS Code Embed (called VS Code Embed up to 1.0.0-beta.2). The newest
version's notes also appear as the plugin's change notes on the JetBrains Marketplace (build.gradle.kts reads this
file).

## 1.0.0-beta.5

- **Files changed in the panel show in the IDE at once.** A file you saved in VS Code's editor, or that Claude Code
  wrote, kept its old text in an IDE tab that was already open, until **Reload from Disk** or a switch to another
  window and back. The IDE now reads such files again as soon as they change, and new and deleted files show in the
  Project view. If the IDE's copy has unsaved text of its own, it asks which one to keep, as it always does.
- **Lines you just typed reach Claude Code.** Selecting lines in a file with unsaved text, or adding them with
  **Add to Claude Code**, sent the wrong lines, or none when they were new lines at the end of the file: Claude Code
  reads the file from disk, where they weren't yet. The IDE now saves the file first.

## 1.0.0-beta.4

- **The new name, everywhere in the IDE.** 1.0.0-beta.3 renamed the plugin, but the IDE still said VS Code Embed in
  many places. The tool window (its button, its header and **View → Tool Windows**) and the notification groups now
  say Claude Code GUI: VS Code Embed, and the actions in the ⚙ menu and Find Action start with **Claude Code GUI:**,
  as in **Claude Code GUI: Reload**. The setup page, the notifications and the guide use the new name too. The tool
  window stays where you docked it, and your notification settings stay as they are.
- **The bridge keeps its name.** VS Code Embed Bridge, the extension the plugin installs into VS Code web, is still
  called that, and so are its commands in VS Code's command palette (**VS Code Embed: …**).

## 1.0.0-beta.3

- **A new name: Claude Code GUI: VS Code Embed.** The plugin was called VS Code Embed. The new name says what it
  is for, so it is easier to find when you search the Marketplace for Claude Code. Nothing else changes: the tool
  window and its actions are still called VS Code Embed, and your settings stay as they are.

## 1.0.0-beta.2

- **Resizing the panel is smooth.** While you drag the tool window's edge, Claude Code stays as it is, and is laid
  out once, a moment after you stop, rather than at every step: no more stuttering, jumping back and forth, or
  empty space while the page catches up, however quickly the edge moves. The part it doesn't cover yet shows in
  VS Code's background colour.
- **No white flash when the panel grows.** The part of the panel that a larger size adds showed white for a moment,
  until VS Code was drawn there. It now shows in VS Code's background colour, and follows VS Code's theme.
- **A narrow panel no longer goes empty.** With VS Code's side bars open under Claude Code, a panel narrower than
  some 400 px showed nothing: the side bars took the whole width, and VS Code hid Claude Code. VS Code Embed now
  closes the side bars and the bottom panel when that happens; **Show Editor** has them a click away.
- **In-process mode by default.** The first time the panel opens, VS Code Embed turns on the IDE's in-process mode
  for its embedded Chromium (a native view, smooth scrolling) and says so; it takes effect after a restart.
  **Keep Out-of-Process Mode** on the notification, or the ⚙ menu, changes it back.
- **A button for each view.** The title bar now has **Claude Code Only** (a chat icon) beside **Show Editor**, the
  one for the current view pressed, in place of one button that was on or off. Claude Code Only also opens a
  Claude Code tab when none is open. The **+** button is gone: Claude Code's own button in its tab strip starts
  another conversation.
- **The first-time download shows its progress, and says what it is.** While VS Code web downloads, the panel now
  has a progress bar (per cent, and megabytes of the total), and says that this is Microsoft's VS Code Server, which
  your VS Code downloads itself and VS Code Embed has no part in; that it happens once and takes a few minutes
  (often 3 to 5); and that Claude Code opens by itself when it is done.

## 1.0.0-beta.1

- **The first version: a beta of 1.0.** Claude Code's VS Code panel in a tool window of the IDE, working with the
  IDE's editor.
- **A tab per conversation**, and a button that starts another. VS Code's editor stays out of sight until there is
  something to look at; **Show Editor** keeps it beside Claude Code.
- **File links open in the IDE**, at the line, with the lines Claude refers to selected.
- **Context follows the IDE:** Claude Code sees the file and the lines selected in the IDE's editor. **Add to
  Claude Code** (right-click, or Ctrl+Alt+K) turns selected lines, files and folders into @-mentions.
- **Claude's proposed edits** show beside the chat while you review them.
- A setup list in the panel says what is missing and has a button for each step; the guide comes with the plugin
  (⚙ → **Guide**). macOS, Windows and Linux.
