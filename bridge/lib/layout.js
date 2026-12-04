'use strict';
// How VS Code web is laid out in the panel. No VS Code API here, so it can be tested with plain Node.
//
// Two editor groups. The first holds Claude Code's tabs: each conversation is a tab. The second is "the editor":
// the copy of the IDE's file (for Claude Code's context), files on their way to the IDE, diffs, previews.
//  - claude: the editor is out of sight. The groups are stacked, the editor a strip below Claude Code, and the plugin
//    draws Claude Code's panel down over it (browser/CoverEditor.kt). Stacked, not side by side, so Claude Code's
//    group and its tab strip are as wide as VS Code's editor area whatever its size.
//  - split: the editor shows something to look at (Claude's proposed edit, a preview): side by side until it closes.
//  - editor: you asked for the editor (Show Editor in the panel's title bar): side by side until you hide it.
// With no Claude Code tab (you closed the last one, or Claude Code isn't installed) the groups are VS Code's to
// arrange, and nothing is covered.
//
// In the claude view the plugin draws Claude Code's tabs and panel over VS Code's whole window (CoverEditor.kt): its
// bars and whatever else is open are under it, untouched.

/** `vscode.setEditorLayout` arguments. Sizes are fractions; VS Code keeps a group at 70 px or more. */
const STACKED = { orientation: 1, groups: [{ size: 0.9 }, { size: 0.1 }] };
const SIDE_BY_SIDE = { orientation: 0, groups: [{ size: 0.45 }, { size: 0.55 }] };

/**
 * The view, and the editor layout to apply (null: leave VS Code's).
 *  - `claude`: a Claude Code tab is open.
 *  - `showEditor`: you asked for the editor.
 *  - `special`: the editor group's active tab is something to look at (see isSpecial).
 */
function viewFor({ claude, showEditor, special }) {
  if (!claude) return { mode: showEditor ? 'editor' : 'split', layout: null };
  const mode = showEditor ? 'editor' : special ? 'split' : 'claude';
  return { mode, layout: mode === 'claude' ? STACKED : SIDE_BY_SIDE };
}

/**
 * Whether the editor group's active tab is something to look at. `kind`: none (no tab), claude, file (a plain file)
 * or other (a diff, a preview, Settings, …). A plain file is nothing to look at while files go to the IDE (`toIde`:
 * it's on its way there), or when it is the copy of the IDE's file kept for Claude Code (`mirror`).
 */
function isSpecial({ kind, toIde, mirror }) {
  if (kind === 'other') return true;
  return kind === 'file' && !toIde && !mirror;
}

/** User settings VS Code Embed needs. Only set where you haven't set them yourself. */
const SETTINGS = {
  // Claude Code opens as editor tabs (one per conversation), not in a side bar
  'claudeCode.preferredLocation': 'panel',
  // Workspace Trust, Settings, … open as editor tabs, not as modal windows: a tab in the editor group shows beside
  // Claude Code. VS Code reads this at start-up: it applies from the next window load.
  'workbench.editor.useModal': 'off',
  // no Welcome tab: it would count as something to look at, and open the editor
  'workbench.startupEditor': 'none',
};

/**
 * What to do with the user settings. `setByUs`: the keys this extension set earlier. `globalValue(key)`: the user's
 * value for a key, undefined if none. Returns { set: [key, value] pairs to write, keep: the keys of `setByUs` that
 * still count as set by this extension }.
 * A needed setting is written unless you set that key yourself (then it's yours, whatever its value).
 */
function settingsPlan(setByUs, globalValue) {
  const before = new Set(setByUs);
  const set = Object.entries(SETTINGS).filter(([key, value]) => {
    const current = globalValue(key);
    return current !== value && (current === undefined || before.has(key));
  });
  const keep = setByUs.filter((key) => key in SETTINGS);
  return { set, keep };
}

module.exports = {
  viewFor, isSpecial, settingsPlan, SETTINGS, STACKED, SIDE_BY_SIDE,
};
