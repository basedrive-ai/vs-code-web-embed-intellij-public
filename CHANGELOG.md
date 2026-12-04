# Changelog

All notable changes to VS Code Embed. The newest version's notes also appear as the plugin's change
notes on the JetBrains Marketplace (build.gradle.kts reads this file).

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
