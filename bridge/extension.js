'use strict';
// VS Code Embed Bridge, running inside VS Code web next to Claude Code. It talks to the IDE through the IDE's MCP
// server, which it finds through the link file the plugin writes (lib/ide-link.js):
//  - Files opened in a normal editor tab go to the IDE's editor at the cursor's line (tool
//    vscodeembed_open_file_at_line). Beside Claude Code's tabs the VS Code tab stays, out of sight, as the copy of
//    the IDE's file; elsewhere it closes. Command vscodeEmbed.openInIntelliJ(filePath, location) does the same for
//    callers that know the file in advance.
//  - It long-polls the IDE (the plugin's internal tool vscodeembed_bridge) for what you picked with Add to Claude Code
//    (it becomes @-mentions in Claude Code's message box), for the IDE's current file and selection (shown to Claude
//    Code in a copy that is out of sight), and for commands from the panel's buttons.
//  - It arranges VS Code's editor groups: Claude Code's tabs in the first, everything else ("the editor") in the
//    second, which is out of sight unless it has something to show or you ask for it (lib/layout.js).
//  - It tells the IDE which files changed on disk in this folder (saved here, written by Claude Code or by a command
//    in the terminal), so the IDE shows them as they are now: it looks at the disk by itself only when its window
//    becomes the active one, and this page is inside that window (lib/changes.js).
const vscode = require('vscode');
const path = require('path');
const ideLink = require('./lib/ide-link');
const { mcpClient, textOf } = require('./lib/mcp');
const { projectPath, lineFor, positionOf, describe } = require('./lib/positions');
const { viewFor, isSpecial, settingsPlan } = require('./lib/layout');
const { changeBatcher } = require('./lib/changes');
const VERSION = require('./package.json').version;

// The plugin's MCP tools (mcp/VsCodeEmbedMcpToolset.kt)
const OPEN_TOOL = 'vscodeembed_open_file_at_line';
const BRIDGE_TOOL = 'vscodeembed_bridge'; // internal: needs the key from the link file
const DEFAULT_MCP_URL = 'http://127.0.0.1:64342/stream'; // the IDE's default, when there's no link file

// Commands of other extensions and of VS Code that the bridge relies on. A rename on their side breaks a feature
// here: all in one place, to check after their updates.
const CLAUDE = {
  id: 'anthropic.claude-code',
  openLast: 'claude-vscode.editor.openLast',
  newTab: 'claude-vscode.editor.open',
  addToChat: 'claude-vscode.addToChat',
  insertAtMention: 'claude-vscode.insertAtMention',
  focus: 'claude-vscode.focus',
  // a conversation's tab (its webview panel type is claudeVSCodePanel); not Claude Code's other webviews, such as a
  // plan's preview, which belong in the editor group, beside the conversation
  isTab: (t) => t.input instanceof vscode.TabInputWebview && /claudeVSCodePanel/i.test(t.input.viewType),
};
const FOCUS_GROUP = ['workbench.action.focusFirstEditorGroup', 'workbench.action.focusSecondEditorGroup',
  'workbench.action.focusThirdEditorGroup', 'workbench.action.focusFourthEditorGroup'];
// showCopy(): VS Code's own commands. OPEN_EDITOR is what the API's "vscode.open" runs; it takes options the API
// doesn't pass on:
// - activation ACTIVATE (EditorActivation.ACTIVATE): the editor's group becomes the active one, and the keyboard
//   focus stays where it is;
// - transient: the tab is replaced in place by the next file opened this way, also where preview tabs are off
//   (the API's "preview" then opens a second tab, and the first has to be closed after);
// - override TEXT_EDITOR_ONLY (EditorResolution.EXCLUSIVE_ONLY): the text editor, as the API's showTextDocument
//   opens files, not another editor registered for the file's type (a notebook's, say);
// - selectionRevealType REVEAL_IF_OUTSIDE (TextEditorSelectionRevealType.CenterIfOutsideViewport).
// makeRoom(): VS Code's parts that keep their smallest size when the window is small, and leave the editor area what
// remains. Closed, each is a click away in VS Code (its activity bar and View menu), with what was in it.
const ROOM_TAKERS = ['workbench.action.closeSidebar', 'workbench.action.closeAuxiliaryBar', 'workbench.action.closePanel'];
const RUN_COMMANDS = 'runCommands';
const OPEN_EDITOR = '_workbench.open';
const ACTIVATE = 1;
const TEXT_EDITOR_ONLY = 1;
const REVEAL_IF_OUTSIDE = 1;

const CLAUDE_COMMANDS = [CLAUDE.openLast, CLAUDE.newTab, CLAUDE.addToChat, CLAUDE.insertAtMention, CLAUDE.focus];
const CLAUDE_CHECKED = 'vscodeEmbed.claudeCommandsChecked'; // globalState: the Claude Code version last checked

// Timings (ms)
const WAIT_SECONDS = 15;         // one long-poll; the plugin counts the bridge as gone after 40 s without one
const STARTUP_QUIET_MS = 3000;   // tabs VS Code restores at startup stay where they are
const RESTORE_EDITORS_MS = 1500; // VS Code restores its editors before the layout is applied
const OPEN_SETTLE_MS = 150;      // whoever opens an editor applies its selection just after it becomes active
const LINK_SETTLE_MS = 50;       // the same, for a selection moved by a link
const SAME_CLICK_MS = 800;       // one click on a link can move the selection twice
const MIRROR_GUARD_MS = 300;     // longer than OPEN_SETTLE_MS: forward() must still see the bridge's own editor change
const KEEP_GUARD_MS = 1000;      // the same, for files opened to @-mention lines
const LAYOUT_DEBOUNCE_MS = 60;
const NO_LINK_RETRY_MS = 5000;
const CLAUDE_CHECK_MS = 10000;   // Claude Code has started and registered its commands by then
const SAVED_WAIT_MS = 1000;      // VS Code reads a file again well within this after it changes on disk
const SAVED_POLL_MS = 25;

let warned = false;
const activatedAt = Date.now();
const inFlight = new Set();
const keepInVsCode = new Set(); // files the bridge itself opens (to @-mention lines): not sent to the IDE

const cfg = () => vscode.workspace.getConfiguration('vscodeEmbed');
let log = { info() {}, warn() {}, debug() {} }; // the VS Code Embed output channel, once activated
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
/** For commands that may not exist or apply in this VS Code version or state: noted in the log, nothing more. */
const ignore = (what) => (e) => log.debug(`${what}: ${e && e.message}`);
const run = (command, ...args) => vscode.commands.executeCommand(command, ...args).then(undefined, ignore(command));

const firstFolder = () => (vscode.workspace.workspaceFolders || [])[0];
const filesGoToIde = () => !!cfg().get('openFilesInIntelliJ');
const projectPathOf = (folder) => projectPath(folder.uri.fsPath);

/** The IDE this window belongs to: its MCP server, the key for the plugin's internal tool, its name for messages. */
function ide() {
  const folder = firstFolder();
  const link = folder ? ideLink.read(projectPathOf(folder)) : null;
  return {
    mcpUrl: cfg().get('mcpUrl') || (link && link.mcpUrl) || DEFAULT_MCP_URL,
    key: (link && link.key) || '',
    name: (link && link.ide) || 'the IDE',
  };
}

const newClient = () => mcpClient({ url: () => ide().mcpUrl, version: VERSION });
const client = newClient(); // opening files, laying out the panel; the long-poll has its own (collectEvents)

/** Adds this window's project to tool arguments. */
function forThisProject(args) {
  const folder = firstFolder();
  if (folder) args.projectPath = projectPathOf(folder);
  return args;
}

/** Calls the plugin's internal tool, for this window's project only. */
function bridgeCall(mcp, op, args, timeoutMs) {
  return mcp.callTool(BRIDGE_TOOL, forThisProject({ key: ide().key, op, ...args }), { timeoutMs });
}

/** Opens a file in the IDE: in the project of the file's folder, else in whichever project the IDE picks. */
function openInIde(filePath, position) {
  const folder = vscode.workspace.getWorkspaceFolder(vscode.Uri.file(filePath)) || firstFolder();
  const args = { filePath, ...position };
  if (folder) args.projectPath = projectPathOf(folder);
  return client.callTool(OPEN_TOOL, args, { anyProject: true });
}

/**
 * Tells the plugin whether files go to the IDE: then it opens Claude Code's file links itself, straight from the
 * panel, and VS Code opens nothing.
 */
function syncLinks() {
  const toIde = vscode.workspace.isTrusted && filesGoToIde();
  return bridgeCall(client, 'links', { toIde }).catch((e) => log.warn(`couldn't set where links open: ${e.message}`));
}

/**
 * Tells the IDE which files changed on disk: it reads those again. An empty list: too many to name, it looks at all
 * of them. With no IDE linked to this folder there is nobody to tell.
 */
function tellChanged(paths) {
  if (!ide().key) return Promise.resolve();
  return bridgeCall(client, 'changed', { paths: paths.join('\n') }).then(undefined, ignore('tell the IDE what changed'));
}

const changes = changeBatcher({ send: tellChanged });

function warnOnce(filePath, e) {
  if (warned) return;
  warned = true;
  const name = ide().name;
  vscode.window.showWarningMessage(
    `VS Code Embed: couldn't open ${path.basename(filePath)} in ${name} (${e.message}). It opens here instead. ` +
      `Check that ${name} is running with its MCP server on (Settings → Tools → MCP Server).`);
}

/** Command vscodeEmbed.openInIntelliJ: true = the IDE showed the file; false = turned off or unreachable. */
async function openInIntelliJ(filePath, location) {
  if (!cfg().get('openFilesInIntelliJ') || typeof filePath !== 'string') return false;
  try {
    await openInIde(filePath, { line: lineFor(filePath, location), column: 1 });
    warned = false;
    return true;
  } catch (e) {
    warnOnce(filePath, e);
    return false;
  }
}

function sameFile(tab, uri) {
  return tab.input instanceof vscode.TabInputText && tab.input.uri.toString() === uri.toString();
}

/**
 * An editor became active: if it's a plain file that someone opened (not the bridge), it goes to the IDE.
 *
 * Opened beside Claude Code's tabs (where Claude Code opens what you click in it), it is the file the IDE is about
 * to show: it stays as the copy of the IDE's file (see showMirror) instead of closing, and Claude Code's group is the
 * active one again before the IDE takes the keyboard. Anywhere else, the tab closes once the IDE has the file.
 */
async function forward(editor) {
  log.debug(`editor opened: ${editor.document.uri.fsPath} (mirroring=${mirroring}, mirror=${mirror ? mirror.uri.fsPath : '-'})`);
  if (!cfg().get('openFilesInIntelliJ')) return;
  if (Date.now() - activatedAt < STARTUP_QUIET_MS) return;
  if (editor !== vscode.window.activeTextEditor) return;
  const doc = editor.document;
  const uri = doc.uri;
  if (uri.scheme !== 'file' || doc.isUntitled || doc.isDirty) return; // never close unsaved work
  if (keepInVsCode.has(uri.toString()) || mirroring) return;
  if (mirror && mirror.key === uri.toString()) {
    await sendMirrorPosition(editor); // Claude Code revealed the copy of the IDE's file: show it there, keep the copy
    return;
  }
  const active = vscode.window.tabGroups.activeTabGroup.activeTab;
  if (!active || !sameFile(active, uri)) return; // diff views, notebooks, previews stay in VS Code
  const key = uri.toString();
  if (inFlight.has(key)) return;
  inFlight.add(key);
  try {
    const position = positionOf(editor.selection);
    const claude = claudeTab();
    const keep = !!claude && active.group.viewColumn !== claude.group.viewColumn && !!cfg().get('followIntelliJEditor');
    if (keep) {
      const former = mirror;
      mirror = { uri, key };
      if (former && former.key !== key) await closeTabs(former.uri);
      await backToClaude();
      log.debug(`${uri.fsPath} stays as the copy of the IDE's file`);
    }
    await openInIde(uri.fsPath, position);
    warned = false;
    if (!keep) {
      // meanwhile the IDE may have shown the file, and its copy here is this file now: that tab stays
      const copyColumn = mirror && mirror.key === key ? mirrorColumn() : 0;
      const tabs = allTabs().filter((t) => sameFile(t, uri) && !t.isDirty && t.group.viewColumn !== copyColumn);
      if (tabs.length) await vscode.window.tabGroups.close(tabs, true);
    }
  } catch (e) {
    warnOnce(uri.fsPath, e);
  } finally {
    inFlight.delete(key);
  }
}

/** Claude Code's group is the active one again, after an editor beside it took over (a file Claude Code opened). */
async function backToClaude() {
  const claude = claudeTab();
  if (!claude || claude.group.isActive) return;
  await run(FOCUS_GROUP[claude.group.viewColumn - 1]);
}


// ---- Layout: Claude Code's tabs, and the editor out of sight or beside them (lib/layout.js) ----

const SETTINGS_SET = 'vscodeEmbed.layoutKeysSet';         // globalState: the settings this extension set
const GLOBAL = () => vscode.ConfigurationTarget.Global;

const allTabs = () => vscode.window.tabGroups.all.flatMap((g) => g.tabs);
const claudeTab = () => allTabs().find(CLAUDE.isTab);

const SHOW_EDITOR_HERE = 'vscodeEmbed.showEditorHere'; // workspaceState: whether the editor shows in this folder
let extension = null; // the extension's context, from activate()

/**
 * Whether you want the editor beside Claude Code in this folder (the panel's Show Editor button, pressed).
 *  - What you last chose in this folder, kept in the extension's own state for it (nothing is written to the folder).
 *  - A folder you open for the first time, not trusted yet, starts with the editor: all of VS Code, for what a new
 *    folder asks first (Workspace Trust, signing in, the extensions it recommends). See firstTimeHere().
 *  - Any other folder you haven't chosen in: the setting vscodeEmbed.showEditor, which is what you last chose anywhere.
 */
function editorWanted() {
  const here = extension && extension.workspaceState.get(SHOW_EDITOR_HERE);
  return typeof here === 'boolean' ? here : !!cfg().get('showEditor');
}

/**
 * Sets the few user settings that are needed (lib/layout.js, SETTINGS), where you haven't set them yourself. Nothing
 * is set to hide anything: the plugin draws Claude Code over VS Code's window.
 */
function applySettings(context) {
  const apply = () => applySettingsNow(context);
  settingsQueue = settingsQueue.then(apply, apply);
  return settingsQueue;
}

let settingsQueue = Promise.resolve(); // one applySettings() at a time

async function applySettingsNow(context) {
  const conf = vscode.workspace.getConfiguration();
  const before = context.globalState.get(SETTINGS_SET, []);
  const { set, keep } = settingsPlan(before, (key) => conf.inspect(key)?.globalValue);
  const ours = [...keep];
  for (const [key, value] of set) {
    if (!conf.inspect(key)) continue; // unknown in this VS Code version
    try {
      await conf.update(key, value, GLOBAL());
      if (!ours.includes(key)) ours.push(key);
    } catch (e) {
      log.debug(`setting ${key} isn't accepted by this VS Code version: ${e.message}`);
    }
  }
  await context.globalState.update(SETTINGS_SET, ours);
}

/** At start-up, and once the folder is trusted. */
async function startLayout(context) {
  await applySettings(context);
  if (filesGoToIde()) {
    // plain files VS Code restored from last time: they went to the IDE then, and here they'd be Claude Code's context
    const files = allTabs().filter((t) => t.input instanceof vscode.TabInputText && !t.isDirty && (!mirror || !sameFile(t, mirror.uri)));
    if (files.length) await vscode.window.tabGroups.close(files, true).then(undefined, ignore('close file tabs'));
  }
  await openClaude();
  await ensureLayout(true);
}

let currentView = null; // the view last applied: claude, split or editor (lib/layout.js)
let layoutBusy = false;
let layoutAgain = false;

/** Claude Code opens its tab wherever it likes (often a group beside the active one): move it to the first group. */
async function moveClaudeFirst() {
  // e.g. a new conversation, or one picked from Claude Code's history, opens as a tab in the editor's group
  for (const tab of allTabs().filter((t) => CLAUDE.isTab(t) && t.group.viewColumn !== vscode.ViewColumn.One && t.isActive)) {
    const focus = FOCUS_GROUP[tab.group.viewColumn - 1];
    if (!focus) continue;
    await run(focus);
    await run('workbench.action.moveEditorToFirstGroup');
    log.info(`moved ${tab.label} to Claude Code's group`);
  }
}

/** The group for everything but Claude Code: "the editor". */
function sideGroup() {
  const claude = claudeTab();
  return vscode.window.tabGroups.all.find((g) => !claude || g !== claude.group);
}

/**
 * Arranges the two editor groups for the current view (lib/layout.js) and tells the plugin, which covers the editor
 * group in the "claude" view and shows the view on its Show Editor button.
 */
async function ensureLayout(force) {
  if (!vscode.workspace.isTrusted) return; // untrusted: see startUntrusted()
  if (layoutBusy) { layoutAgain = true; return; }
  layoutBusy = true;
  try {
    do {
      layoutAgain = false;
      await moveClaudeFirst();
      const side = sideGroup();
      const tab = side && side.activeTab;
      const special = isSpecial({
        kind: !tab ? 'none' : CLAUDE.isTab(tab) ? 'claude' : tab.input instanceof vscode.TabInputText ? 'file' : 'other',
        toIde: filesGoToIde(),
        mirror: !!(tab && mirror && sameFile(tab, mirror.uri)),
      });
      const { mode, layout } = viewFor({ claude: !!claudeTab(), showEditor: editorWanted(), special });
      const view = layout ? mode : `${mode}, no Claude Code tab`;
      if (!force && view === currentView && (!layout || vscode.window.tabGroups.all.length === 2)) continue;
      // Two groups: extra ones (e.g. a diff opened "beside") are merged into the second. The cover goes on before the
      // editor moves under Claude Code, and comes off after it has moved beside it: so it's never seen half-way.
      if (mode === 'claude' && !(await tellView(mode))) continue;
      if (layout) await vscode.commands.executeCommand('vscode.setEditorLayout', layout);
      if (mode !== 'claude') await tellView(mode);
      currentView = view;
      log.info(`view ${view}: ${mode === 'claude' ? 'the editor is under Claude Code' : 'the editor shows'}`);
    } while (layoutAgain);
  } finally {
    layoutBusy = false;
  }
}

let layoutTimer = null;
function scheduleLayout() {
  clearTimeout(layoutTimer);
  layoutTimer = setTimeout(() => ensureLayout(false).catch((e) => log.warn(`layout: ${e.message}`)), LAYOUT_DEBOUNCE_MS);
}

/**
 * Commands vscodeEmbed.showEditor / hideEditor, and the panel's two view buttons: Show Editor, and Claude Code Only.
 * Asked for Claude Code only with no Claude Code tab open (you closed the last one), it opens one as at start-up:
 * the button is how you get to Claude Code.
 */
async function setShowEditor(show) {
  await extension.workspaceState.update(SHOW_EDITOR_HERE, show); // for this folder
  await cfg().update('showEditor', show, GLOBAL());              // and for folders you haven't chosen in yet
  if (!vscode.workspace.isTrusted) {
    await tellView(untrustedView()); // no Claude Code to lay out yet: the buttons show what it will be
    return;
  }
  if (!show) await openClaude();
  await ensureLayout(true);
}

/** A Claude Code tab if none is open: the last conversation, in Claude Code's group. */
async function openClaude() {
  if (claudeTab()) return;
  await run(FOCUS_GROUP[0]);
  await run(CLAUDE.openLast);
}


/** Command vscodeEmbed.newClaudeTab (VS Code's command palette): another conversation, in a tab of its own. */
async function newClaudeTab() {
  const claude = claudeTab();
  await run(FOCUS_GROUP[(claude ? claude.group.viewColumn : 1) - 1]);
  await vscode.commands.executeCommand(CLAUDE.newTab);
}

/**
 * Command vscodeEmbed.makeRoom, from the plugin: Claude Code's panel has no room. In a window too narrow for all of
 * them, VS Code gives its side bars their smallest width (some 170 px each) and the editor area what remains, down to
 * nothing: it then hides the webviews in it, Claude Code's among them, and the panel the plugin draws over VS Code is
 * empty. Under Claude Code the side bars and the bottom panel are of no use, so they are closed; nothing else is the
 * plugin's to close, and at any other time they stay as you left them.
 */
async function makeRoom() {
  for (const command of ROOM_TAKERS) await run(command);
  log.info('VS Code\'s side bars and bottom panel left no room for Claude Code: closed them');
}

/**
 * Tells the plugin the view: "claude" (it draws Claude Code over all else of VS Code), "split" or "editor". Returns
 * the plugin's answer, or '' if it couldn't be reached.
 */
function tellView(mode) {
  return bridgeCall(client, 'view', { mode }).then(textOf, (e) => {
    log.warn(`couldn't set the view to ${mode}: ${e.message}`);
    return '';
  });
}

// ---- Restricted Mode ----
// In a folder VS Code doesn't trust yet, it turns Claude Code off: the panel would show an empty tab. So: all of
// VS Code, with its Workspace Trust page, nothing covered; once trusted, the usual layout.
//
// A folder that isn't trusted yet and that you never chose a view in is one you open for the first time: it starts
// with the editor showing (see editorWanted), and keeps it after you trust it, until you press Show Editor.

let trustTab = null;

/**
 * Notes that this folder, opened for the first time, starts with the editor showing. True if it was the first time.
 * Not async: the choice holds from here on (workspaceState keeps it in memory at once), also for a layout that starts
 * right away, because you trusted the folder in VS Code's own prompt.
 */
function firstTimeHere() {
  if (typeof extension.workspaceState.get(SHOW_EDITOR_HERE) === 'boolean') return false;
  extension.workspaceState.update(SHOW_EDITOR_HERE, true).then(undefined, ignore('note the new folder'));
  return true;
}

/** The view the plugin is told in Restricted Mode: nothing covered, and its Show Editor button as you'll have it. */
const untrustedView = () => viewFor({ claude: false, showEditor: editorWanted(), special: false }).mode;

/** When the extension starts in a folder that isn't trusted. */
async function startUntrusted(context) {
  const first = firstTimeHere();
  log.info(`Restricted Mode (folder not trusted)${first ? '; a new folder starts with the editor showing' : ''}`);
  await applySettings(context);
  if (!vscode.workspace.isTrusted) await tellView(untrustedView());
}

/** Once VS Code has restored its editors. Not if you trusted the folder meanwhile, in VS Code's own prompt. */
async function showTrustPage() {
  if (vscode.workspace.isTrusted) return;
  const before = allTabs();
  await vscode.commands.executeCommand('workbench.trust.manage').then(undefined, (e) => log.warn(`trust page: ${e.message}`));
  const tab = vscode.window.tabGroups.activeTabGroup.activeTab || null;
  if (!vscode.workspace.isTrusted) trustTab = tab;
  else if (tab && !before.includes(tab)) await vscode.window.tabGroups.close(tab).then(undefined, ignore('close the trust page'));
}

async function onTrusted(context) {
  log.info('folder trusted');
  syncLinks();
  if (trustTab) await vscode.window.tabGroups.close(trustTab).then(undefined, ignore('close the trust page'));
  trustTab = null;
  await startLayout(context);
}


// ---- News from the IDE: Add to Claude Code, the current editor, commands ----

/** Long-polls the IDE for mentions, its current editor, and commands, until isStopped(). */
async function collectEvents(isStopped) {
  const events = newClient();
  let backoff = 1000;
  let editorVersion = 0;
  let saidNoLink = false;
  while (!isStopped()) {
    if (!ide().key) {
      // this folder has no VS Code Embed panel (VS Code web opened in a browser on another folder), or not yet
      if (!saidNoLink) log.info('no IDE is linked to this folder: waiting for a VS Code Embed panel to open it');
      saidNoLink = true;
      await sleep(NO_LINK_RETRY_MS);
      continue;
    }
    saidNoLink = false;
    try {
      const result = await bridgeCall(events, 'events', { sinceEditor: editorVersion, timeoutSeconds: WAIT_SECONDS }, (WAIT_SECONDS + 15) * 1000);
      const text = textOf(result);
      const news = text ? JSON.parse(text) : {};
      if (backoff > 1000) log.info(`connected to ${ide().name} again`);
      backoff = 1000;
      if (news.commands && news.commands.length) runCommands(events, news.commands);
      if (news.editor) {
        editorVersion = news.editor.version;
        followEditor(news.editor);
      }
      if (news.mentions && news.mentions.length) {
        log.info(`from the IDE: ${news.mentions.map(describe).join(', ')}`);
        await addToClaude(news.mentions);
      }
    } catch (e) {
      if (backoff === 1000) log.warn(`waiting for ${ide().name} (${ide().mcpUrl}): ${e.message}`);
      await sleep(backoff); // IDE closed, MCP server off, or a plugin that doesn't match this bridge
      backoff = Math.min(backoff * 2, 30000);
    }
  }
}

/**
 * Runs VS Code commands sent by the plugin and reports each result back: its own buttons (Claude Code Only, Show Editor), and,
 * while the IDE's registry key vscodeembed.dev.tools is on, commands from its development tools.
 */
function runCommands(mcp, commands) {
  for (const c of commands) {
    (async () => {
      let result;
      try {
        result = { value: await vscode.commands.executeCommand(c.command, ...(Array.isArray(c.args) ? c.args : [])) };
      } catch (e) {
        result = { error: e.message };
      }
      let json;
      try {
        json = JSON.stringify(result);
      } catch {
        json = JSON.stringify({ value: String(result.value) });
      }
      log.info(`command ${c.command} → ${json.slice(0, 200)}`);
      await bridgeCall(mcp, 'result', { id: c.id, resultJson: json }).catch((e) => log.warn(`couldn't report ${c.command}: ${e.message}`));
    })();
  }
}

// ---- Follow the IDE's editor: Claude Code shows the current file / selection as it does in desktop VS Code ----

let mirror = null;      // { uri, key } of the file shown for Claude Code
let mirroring = false;  // the bridge itself is changing editors: forward() leaves them alone
let wantedEditor = null;
let followBusy = false;
let lastFollowed = null; // the IDE's latest editor, as last shown in the mirror

/** Claude Code reads the active VS Code editor; keep one showing the IDE's file and selection (latest wins). */
function followEditor(ed) {
  wantedEditor = ed;
  if (followBusy) return;
  followBusy = true;
  (async () => {
    try {
      while (wantedEditor) {
        const next = wantedEditor;
        wantedEditor = null;
        await showMirror(next).catch((e) => log.warn(`couldn't follow ${next.path}: ${e.message}`));
      }
    } finally {
      followBusy = false;
    }
  })();
}

let lastSent = { key: '', line: -1, at: 0 };

/**
 * A link in Claude Code to the file the IDE already shows lands in the bridge's hidden copy of it (only the cursor
 * moves, no new editor opens). Send that position to the IDE.
 */
async function sendMirrorPosition(editor) {
  if (!cfg().get('openFilesInIntelliJ')) return;
  const uri = editor.document.uri;
  const pos = positionOf(editor.selection);
  const now = Date.now();
  if (lastSent.key === uri.toString() && lastSent.line === pos.line && now - lastSent.at < SAME_CLICK_MS) return;
  lastSent = { key: uri.toString(), line: pos.line, at: now };
  log.info(`link into the copy of ${uri.fsPath}: line ${pos.line} → the IDE`);
  await backToClaude();
  await openInIde(uri.fsPath, pos).catch((e) => warnOnce(uri.fsPath, e));
}

function onSelectionChanged(e) {
  if (mirroring || !mirror || e.textEditor.document.uri.toString() !== mirror.key) return;
  if (keepInVsCode.has(mirror.key)) return; // the bridge itself, adding lines to Claude Code
  if (e.kind !== vscode.TextEditorSelectionChangeKind.Command) return; // typing or clicking in it: not a link
  setTimeout(() => sendMirrorPosition(e.textEditor).catch(ignore('send the link position')), LINK_SETTLE_MS);
}

/** The mirror goes in the editor group without Claude Code: "the editor", usually out of sight. */
function mirrorColumn() {
  const group = sideGroup();
  if (group) return group.viewColumn;
  return claudeTab() ? vscode.ViewColumn.Two : vscode.ViewColumn.One;
}

const textChangedAt = new Map(); // a loaded file → when VS Code last changed its text: typed in, or read again from disk

/**
 * The file's document. `savedAt`: when the IDE saved it for this (0: it didn't). The IDE's lines are those of the
 * text it saved, and VS Code reads a file it has loaded again only a moment after it changes on disk: until then the
 * lines aren't there, or are other lines. So wait for that, but not forever (a save that changed nothing changes no
 * text here).
 */
async function documentOf(uri, savedAt) {
  const key = uri.toString();
  const loaded = vscode.workspace.textDocuments.some((d) => d.uri.toString() === key);
  const doc = await vscode.workspace.openTextDocument(uri);
  if (!savedAt || !loaded || doc.isDirty) return doc; // read from disk just now; or edited here, and never read again
  while ((textChangedAt.get(key) || 0) < savedAt && Date.now() - savedAt < SAVED_WAIT_MS) await sleep(SAVED_POLL_MS);
  return doc;
}

async function showMirror(ed) {
  if (!cfg().get('followIntelliJEditor')) return;
  log.debug(`follow the IDE's editor: ${ed.path ? describe(ed) : '(none)'}`);
  mirroring = true;
  try {
    if (!ed.path) {
      await closeMirror();
      return;
    }
    const uri = vscode.Uri.file(ed.path);
    const doc = await documentOf(uri, ed.savedAt);
    const range = ed.startLine > 0
      ? (() => {
          const first = Math.min(ed.startLine, doc.lineCount) - 1;
          const last = Math.min(Math.max(ed.endLine, ed.startLine), doc.lineCount) - 1;
          return new vscode.Range(first, 0, last, doc.lineAt(last).text.length);
        })()
      : new vscode.Range(0, 0, 0, 0);
    const old = mirror;
    const column = mirrorColumn();
    if (!(await showCopy(uri, column, range))) await showCopyWithFocus(doc, column, range);
    mirror = { uri, key: uri.toString() };
    lastFollowed = ed;
    if (old && old.key !== mirror.key) await closeTabs(old.uri); // nothing to close where it was replaced in place
  } finally {
    setTimeout(() => { mirroring = false; }, MIRROR_GUARD_MS);
  }
}

let quietCopyWorks = true; // until VS Code turns out not to do what showCopy() asks of it

/**
 * Shows the IDE's file and selection in the copy, and to Claude Code. True if VS Code did all of it.
 *
 * Claude Code takes its context chip (file, "N lines selected") only from the *active* editor; the copy sits in a
 * group of its own, beside Claude Code's tabs. So the copy's group becomes the active one, and the group that was
 * active (Claude Code's) again right after: with no active editor and the copy still visible, Claude Code keeps what
 * it read.
 *
 * All of it goes to VS Code as one command, without the keyboard focus:
 * 1. the file opens in the copy's tab, in place of the file that was there (see OPEN_EDITOR), with the selection.
 *    The active group stays as it is, so nothing else on the page changes while the file loads;
 * 2. the copy's group becomes the active one (the file is loaded by now, so this takes no time);
 * 3. the group that was active is the active one again.
 * VS Code does 2 and 3 before it draws again, so they don't show (while the editor group is the active one, VS Code
 * takes Claude Code's buttons off its tab strip and dims its tabs), and nothing you type meanwhile can land in the
 * copy. Step 3 is there whatever step 1 does: an editor that still holds the keyboard focus from earlier makes its
 * group the active one as soon as it gets another file, and it would stay so.
 */
async function showCopy(uri, column, range) {
  if (!quietCopyWorks) return false;
  const home = vscode.window.tabGroups.activeTabGroup.viewColumn;
  const copy = { preserveFocus: true, transient: true, override: TEXT_EDITOR_ONLY };
  const selection = {
    startLineNumber: range.start.line + 1, startColumn: range.start.character + 1,
    endLineNumber: range.end.line + 1, endColumn: range.end.character + 1,
  };
  const open = (options) => ({ command: OPEN_EDITOR, args: [uri, [column - 1, { ...copy, ...options }]] });
  const commands = [open({ selection, selectionRevealType: REVEAL_IF_OUTSIDE })];
  if (home !== column) {
    if (!FOCUS_GROUP[home - 1]) return false;
    commands.push(open({ activation: ACTIVATE }), FOCUS_GROUP[home - 1]);
  }
  const key = uri.toString();
  const isCopy = (e) => !!e && e.document.uri.toString() === key;
  // Claude Code has seen it if it is, or was for a moment, the active editor
  let seen = home === column || isCopy(vscode.window.activeTextEditor);
  const watch = vscode.window.onDidChangeActiveTextEditor((e) => { seen = seen || isCopy(e); });
  await run(RUN_COMMANDS, { commands });
  watch.dispose();
  if (seen) return true;
  quietCopyWorks = false;
  log.warn('this VS Code didn\'t make the copy of the IDE\'s file the active editor without the keyboard focus: ' +
    'from now on with it, which can show for a moment when the IDE\'s file or selection changes');
  return false;
}

/** As showCopy(), with VS Code's API only: the keyboard focus goes to the copy's group and back, which can show. */
async function showCopyWithFocus(doc, column, range) {
  const editor = await vscode.window.showTextDocument(doc, {
    viewColumn: column, preview: true, preserveFocus: true, selection: range,
  });
  editor.selection = new vscode.Selection(range.start, range.end);
  editor.revealRange(range, vscode.TextEditorRevealType.InCenterIfOutsideViewport);
  if (vscode.window.activeTextEditor === editor) return; // already the active editor: Claude Code has seen it
  const back = vscode.window.tabGroups.activeTabGroup.viewColumn;
  if (back === editor.viewColumn) return;
  const there = FOCUS_GROUP[editor.viewColumn - 1];
  const home = FOCUS_GROUP[back - 1];
  if (!there || !home) return;
  await run(there);
  await run(home);
}

async function closeTabs(uri) {
  const tabs = allTabs().filter((t) => sameFile(t, uri) && !t.isDirty);
  if (tabs.length) await vscode.window.tabGroups.close(tabs, true).then(undefined, ignore('close tabs'));
}

async function closeMirror() {
  if (!mirror) return;
  const old = mirror;
  mirror = null;
  await closeTabs(old.uri);
}

/** vscodeEmbed.dev.state: VS Code web's editors and tabs, and the IDE it is linked to, for tests and diagnostics. */
function devState() {
  const ed = (e) => e && {
    path: e.document.uri.fsPath, viewColumn: e.viewColumn,
    selection: [e.selection.start.line + 1, e.selection.end.line + 1], empty: e.selection.isEmpty,
  };
  const kind = (t) => (t.input instanceof vscode.TabInputText ? 'text'
    : t.input instanceof vscode.TabInputWebview ? `webview:${t.input.viewType}`
    : t.input instanceof vscode.TabInputTextDiff ? 'diff' : 'other');
  const linked = ide();
  return {
    version: VERSION,
    view: currentView,
    showEditor: editorWanted(),
    ide: { name: linked.name, mcpUrl: linked.mcpUrl, linked: !!linked.key }, // never the key itself
    activeEditor: ed(vscode.window.activeTextEditor) || null,
    visibleEditors: vscode.window.visibleTextEditors.map(ed),
    groups: vscode.window.tabGroups.all.map((g) => ({
      viewColumn: g.viewColumn, active: g.isActive,
      tabs: g.tabs.map((t) => ({ label: t.label, kind: kind(t), active: t.isActive })),
    })),
    mirror: mirror ? mirror.uri.fsPath : null,
  };
}

async function addToClaude(items) {
  const whole = items.filter((m) => !(m.startLine > 0)).map((m) => vscode.Uri.file(m.path));
  if (whole.length) {
    await vscode.commands.executeCommand(CLAUDE.addToChat, whole[0], whole).then(
      () => log.info(`added to Claude Code: ${whole.map((u) => u.fsPath).join(', ')}`),
      (e) => couldntAdd(whole.map((u) => u.fsPath).join(', '), path.basename(whole[0].fsPath), e));
  }
  for (const m of items.filter((i) => i.startLine > 0)) {
    await addLines(vscode.Uri.file(m.path), m.startLine, Math.max(m.endLine, m.startLine), m.savedAt).then(
      () => log.info(`added to Claude Code: ${describe(m)}`),
      (e) => couldntAdd(describe(m), path.basename(m.path), e));
  }
  // claude-vscode.focus would also @-mention the active editor's selection (the copy of the IDE's file, which
  // showCopy made active): focus Claude Code's own tab instead
  const claude = claudeTab();
  const focus = claude && FOCUS_GROUP[claude.group.viewColumn - 1];
  await run(focus || CLAUDE.focus);
  // adding lines took over the copy of the IDE's file (its tab, or its selection): show the IDE's file again
  if (lastFollowed && items.some((m) => m.startLine > 0)) followEditor(lastFollowed);
}

function couldntAdd(what, shortName, e) {
  log.warn(`couldn't add ${what}: ${e.message}`);
  vscode.window.showWarningMessage(
    `VS Code Embed: couldn't add ${shortName} to Claude Code (${e.message}). Is the Claude Code extension installed and enabled here?`);
}

/**
 * Claude Code makes a line mention only from the active editor's selection, so open the file here (briefly, not sent
 * to the IDE), select the lines, run its Insert @-Mention command, and close the tab again.
 */
async function addLines(uri, start, end, savedAt) {
  const key = uri.toString();
  keepInVsCode.add(key);
  try {
    const doc = await documentOf(uri, savedAt);
    const first = Math.min(start, doc.lineCount) - 1;
    const last = Math.min(end, doc.lineCount) - 1;
    const selection = new vscode.Range(first, 0, last, doc.lineAt(last).text.length);
    // insertAtMention reads the *active* editor: make this one active (under Claude Code; addToClaude focuses Claude after)
    const editor = await vscode.window.showTextDocument(doc, { viewColumn: mirrorColumn(), preview: true, preserveFocus: false, selection });
    editor.selection = new vscode.Selection(selection.start, selection.end);
    await vscode.commands.executeCommand(CLAUDE.insertAtMention);
  } finally {
    if (!mirror || mirror.key !== key) await closeTabs(uri); // the mirror of the IDE's editor stays
    setTimeout(() => keepInVsCode.delete(key), KEEP_GUARD_MS);
  }
}

/**
 * The bridge drives Claude Code through commands that aren't a published API. After a Claude Code update that renamed
 * one, a feature here would just stop working: say which, once per Claude Code version, so it's clear what to update.
 */
async function checkClaudeCommands(context) {
  const claude = vscode.extensions.getExtension(CLAUDE.id);
  if (!claude || !claude.isActive) return; // not installed, or off (Restricted Mode): nothing to check yet
  const version = claude.packageJSON && claude.packageJSON.version;
  if (context.globalState.get(CLAUDE_CHECKED) === version) return;
  const known = new Set(await vscode.commands.getCommands(true));
  const missing = CLAUDE_COMMANDS.filter((c) => !known.has(c));
  await context.globalState.update(CLAUDE_CHECKED, version);
  if (!missing.length) {
    log.info(`Claude Code ${version}: all ${CLAUDE_COMMANDS.length} commands the bridge uses are there`);
    return;
  }
  log.warn(`Claude Code ${version} no longer has: ${missing.join(', ')}`);
  vscode.window.showWarningMessage(
    `VS Code Embed: Claude Code ${version} changed something VS Code Embed relies on (${missing.join(', ')}). ` +
      'Add to Claude Code, new tabs or the layout may not work until VS Code Embed is updated.');
}

function activate(context) {
  extension = context;
  const channel = vscode.window.createOutputChannel('VS Code Embed', { log: true });
  log = channel;
  const linked = ide();
  log.info(`VS Code Embed Bridge ${VERSION} started; ${linked.key ? `linked to ${linked.name} at ${linked.mcpUrl}` : 'no IDE linked to this folder yet'}`);
  const failed = (what) => (e) => log.warn(`${what}: ${e.message}`);
  context.subscriptions.push(
    channel,
    vscode.window.onDidChangeActiveTextEditor((editor) => {
      if (editor) setTimeout(() => forward(editor).catch(failed('open in the IDE')), OPEN_SETTLE_MS);
    }),
    vscode.commands.registerCommand('vscodeEmbed.openInIntelliJ', openInIntelliJ),
    vscode.workspace.onDidChangeTextDocument((e) => textChangedAt.set(e.document.uri.toString(), Date.now())),
    vscode.workspace.onDidCloseTextDocument((doc) => textChangedAt.delete(doc.uri.toString())),
    vscode.window.onDidChangeTextEditorSelection(onSelectionChanged),
    vscode.window.tabGroups.onDidChangeTabs(scheduleLayout),
    vscode.window.tabGroups.onDidChangeTabGroups(scheduleLayout),
    vscode.commands.registerCommand('vscodeEmbed.relayout', () => ensureLayout(true)),
    vscode.commands.registerCommand('vscodeEmbed.dev.state', devState),
    vscode.commands.registerCommand('vscodeEmbed.dev.open', (filePath, line) =>
      vscode.window.showTextDocument(vscode.Uri.file(filePath), line ? { selection: new vscode.Range(line - 1, 0, line - 1, 0) } : {})
        .then(() => true)), // opens a file the way Claude Code's links do, for tests
    vscode.commands.registerCommand('vscodeEmbed.showEditor', () => setShowEditor(true)),
    vscode.commands.registerCommand('vscodeEmbed.hideEditor', () => setShowEditor(false)),
    vscode.commands.registerCommand('vscodeEmbed.newClaudeTab', newClaudeTab),
    vscode.commands.registerCommand('vscodeEmbed.makeRoom', makeRoom),
    vscode.commands.registerCommand('vscodeEmbed.toggleOpenInIntelliJ', async () => {
      const on = !cfg().get('openFilesInIntelliJ');
      await cfg().update('openFilesInIntelliJ', on, vscode.ConfigurationTarget.Global);
      vscode.window.showInformationMessage(`VS Code Embed: files now open in ${on ? ide().name : 'VS Code'}.`);
    }),
  );
  if (!vscode.workspace.isTrusted) {
    context.subscriptions.push(vscode.workspace.onDidGrantWorkspaceTrust(() => onTrusted(context).catch(failed('after trusting the folder'))));
    startUntrusted(context).catch(failed('Restricted Mode'));
    setTimeout(() => showTrustPage().catch(failed('Workspace Trust page')), RESTORE_EDITORS_MS);
  } else {
    setTimeout(() => startLayout(context).catch(failed('layout')), RESTORE_EDITORS_MS);
  }
  // What changes on disk in this folder, whoever changes it; and what is saved here, wherever it is.
  const watcher = vscode.workspace.createFileSystemWatcher('**/*');
  const changed = (uri) => { if (uri.scheme === 'file') changes.add(uri.fsPath); };
  context.subscriptions.push(
    watcher, watcher.onDidChange(changed), watcher.onDidCreate(changed), watcher.onDidDelete(changed),
    vscode.workspace.onDidSaveTextDocument((doc) => changed(doc.uri)),
  );
  let stopped = false;
  context.subscriptions.push({ dispose: () => { stopped = true; } });
  syncLinks();
  context.subscriptions.push(vscode.workspace.onDidChangeConfiguration((e) => {
    if (e.affectsConfiguration('vscodeEmbed')) syncLinks();
  }));
  collectEvents(() => stopped);
  setTimeout(() => checkClaudeCommands(context).catch(failed('check Claude Code\'s commands')), CLAUDE_CHECK_MS);
}

function deactivate() {}

module.exports = { activate, deactivate };
