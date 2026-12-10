'use strict';
// The extension itself, started against a stand-in for VS Code's API and a stand-in for the IDE's MCP server: what
// it says to the plugin (its key, its project, the right operations) and what it does with the plugin's answers.
// How the page looks needs the real VS Code: scripts/e2e.py checks that.
const test = require('node:test');
const assert = require('node:assert/strict');
const Module = require('module');
const ideLink = require('../lib/ide-link');
const { fakeServer } = require('./fake-server');

const KEY = 'secret-key-0123456789';
const PROJECT = '/fake/project';
const LINK = { mcpUrl: 'http://127.0.0.1:64999/stream', key: KEY, ide: 'Test IDE' };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const CLAUDE_COMMANDS = ['claude-vscode.editor.openLast', 'claude-vscode.editor.open', 'claude-vscode.addToChat',
  'claude-vscode.insertAtMention', 'claude-vscode.focus'];
const CLAUDE_CODE = { version: '9.9.9', commands: CLAUDE_COMMANDS };
const FOCUS_COMMANDS = ['workbench.action.focusFirstEditorGroup', 'workbench.action.focusSecondEditorGroup'];

/**
 * As little of VS Code's API as the extension touches when it starts in a trusted folder: one empty editor group, and
 * the user settings in `settings` (by full key).
 * `claude`: the Claude Code extension as VS Code would report it ({ version, commands }), or null: not installed.
 * Installed, its Open commands add a Claude Code tab to the first group, as the real ones do when that group is empty
 * or holds its tabs.
 *
 * Text editors: `showTextDocument` and `state.open` (someone else opening a file, with the keyboard focus) put a
 * file's tab in a group; the active group's file is `window.activeTextEditor`, and `state.activeEditors` lists what
 * listeners such as Claude Code's were told. Tabs are as in a VS Code with preview tabs off: a file opened through
 * the API gets a tab of its own; only the internal open command's "transient" option opens it in place of the group's
 * last such tab (`state.replaced`), until that tab's group gets the keyboard focus or the file is opened again
 * without the option.
 * `state.activation = false` makes this a VS Code whose internal open command doesn't know the "activation" option.
 * `state.staleFocus = true`: the editor group's editor still holds the keyboard focus from earlier, so when it gets
 * another file its group becomes the active one.
 */
function fakeVsCode(claude, settings) {
  const state = {
    registered: new Map(), executed: [], logs: [], warnings: [], messages: [], closed: [], settings, groups: [],
    activeEditors: [], activation: true, replaced: [], staleFocus: false,
    extensions: new Set(), // other extensions that are installed, by id
    trusted: true,         // false: a folder VS Code doesn't trust yet (Restricted Mode), until state.trust()
  };
  const trustListeners = new Set();
  /** You press Trust on VS Code's Workspace Trust page. */
  state.trust = () => { state.trusted = true; for (const listener of [...trustListeners]) listener(); };
  const disposable = { dispose() {} };
  /** An event of VS Code's: `on` as the API's function, `fire` to make it happen. */
  const event = () => {
    const listeners = new Set();
    return {
      on: (listener) => { listeners.add(listener); return { dispose: () => listeners.delete(listener) }; },
      fire: (value) => { for (const listener of [...listeners]) listener(value); },
    };
  };
  const onDisk = event(), saved = event(), textChanged = event();
  const documents = new Map(); // the files VS Code has loaded, by uri
  /** The file's document: the one VS Code has loaded, or read now (100 lines, unless state.lines says otherwise). */
  const documentOf = (uri) => {
    const key = uri.toString();
    if (!documents.has(key)) {
      documents.set(key, {
        uri, isUntitled: false, isDirty: false, lineCount: state.lines.get(uri.fsPath) || 100, lineAt: () => ({ text: 'a line of text' }),
      });
    }
    return documents.get(key);
  };
  state.lines = new Map(); // how many lines a file has on disk, by path
  /** Something writes a file in the folder; VS Code's watcher sees it. */
  state.changeOnDisk = (filePath, scheme = 'file') => onDisk.fire({ fsPath: filePath, scheme });
  /** You save a file in VS Code's editor. */
  state.save = (filePath) => saved.fire({ uri: vscode.Uri.file(filePath) });
  /** VS Code reads a file it has loaded again, after it changed on disk: now with `lineCount` lines. */
  state.readAgain = (filePath, lineCount) => {
    const document = documentOf(vscode.Uri.file(filePath));
    document.lineCount = lineCount;
    textChanged.fire({ document });
  };
  const activeListeners = new Set();
  /** The active group's file, if its active tab is one: told to the listeners when it changes. */
  const syncActiveEditor = () => {
    const group = state.groups.find((g) => g.isActive);
    const tab = group && group.activeTab;
    const editor = (tab && tab.editor) || undefined;
    if (editor === vscode.window.activeTextEditor) return;
    vscode.window.activeTextEditor = editor;
    state.activeEditors.push(editor ? `${editor.document.uri.fsPath}:${editor.selection.start.line + 1}-${editor.selection.end.line + 1}` : '(none)');
    for (const listener of [...activeListeners]) listener(editor);
  };
  const activate = (group) => {
    state.groups.forEach((g) => { g.isActive = g === group; });
    syncActiveEditor();
  };
  /** The keyboard focus goes to a group: it is the active one, and its tab is no longer a transient one. */
  const focus = (group) => {
    if (group.activeTab) group.activeTab.transient = false;
    activate(group);
  };
  const addGroup = () => {
    const group = { viewColumn: state.groups.length + 1, isActive: state.groups.length === 0, tabs: [], activeTab: null };
    state.groups.push(group);
    return group;
  };
  /** Adds a tab to a group (1, 2, …) and makes it that group's active tab. */
  state.addTab = (column, label, input) => {
    while (state.groups.length < column) addGroup();
    const group = state.groups[column - 1];
    group.tabs.forEach((t) => { t.isActive = false; });
    const tab = { label, input, isActive: true, isDirty: false, group };
    group.tabs.push(tab);
    group.activeTab = tab;
    return tab;
  };
  const closeTabs = (tabs) => {
    for (const tab of [].concat(tabs)) {
      state.closed.push(tab.label);
      tab.group.tabs = tab.group.tabs.filter((t) => t !== tab);
      if (tab.group.activeTab === tab) {
        tab.group.activeTab = tab.group.tabs[tab.group.tabs.length - 1] || null;
        if (tab.group.activeTab) tab.group.activeTab.isActive = true;
      }
    }
    syncActiveEditor();
  };
  const position = (line, character) => ({ line, character });
  const selection = (start, end) => ({ start, end, active: end, isEmpty: start.line === end.line && start.character === end.character });
  /**
   * A file's tab in a group (the one it has there, or a new one), as that group's active tab; returns its editor.
   * `transient`: as the internal open command's option (see fakeVsCode).
   */
  const showFile = (column, uri, range, transient = false) => {
    while (state.groups.length < column) addGroup();
    const group = state.groups[column - 1];
    let tab = group.tabs.find((t) => t.input instanceof vscode.TabInputText && t.input.uri.toString() === uri.toString());
    if (tab) {
      group.tabs.forEach((t) => { t.isActive = t === tab; });
      group.activeTab = tab;
      if (!transient) tab.transient = false;
    } else {
      const former = transient && group.tabs.find((t) => t.transient);
      if (former) {
        state.replaced.push(former.label);
        group.tabs = group.tabs.filter((t) => t !== former);
      }
      tab = state.addTab(column, uri.fsPath.split('/').pop(), new vscode.TabInputText(uri));
      tab.transient = transient;
      if (state.staleFocus && column > 1) focus(group);
    }
    if (!tab.editor) {
      tab.editor = { document: documentOf(uri), viewColumn: column, selection: selection(position(0, 0), position(0, 0)), revealRange() {} };
    }
    if (range) tab.editor.selection = selection(range.start, range.end);
    return tab.editor;
  };
  /** Someone other than the bridge (Claude Code, you) opens a file: it gets the keyboard focus. Line: 1-based. */
  state.open = (column, filePath, line = 1) => {
    const at = position(line - 1, 0);
    const editor = showFile(column, vscode.Uri.file(filePath), { start: at, end: at });
    focus(state.groups[column - 1]);
    return editor;
  };
  addGroup();
  const configuration = (section) => {
    const full = (key) => (section ? `${section}.${key}` : key);
    return {
      get: (key) => settings[full(key)],
      inspect: (key) => ({ globalValue: settings[full(key)] }),
      update: async (key, value) => {
        if (value === undefined) delete settings[full(key)]; else settings[full(key)] = value;
      },
    };
  };
  const vscode = {
    TabInputWebview: class { constructor(viewType) { this.viewType = viewType; } },
    TabInputText: class { constructor(uri) { this.uri = uri; } },
    TabInputTextDiff: class {},
    ConfigurationTarget: { Global: 1 }, ViewColumn: { One: 1, Two: 2 },
    TextEditorSelectionChangeKind: { Command: 3 },
    TextEditorRevealType: { InCenterIfOutsideViewport: 2 },
    Range: class { constructor(l1, c1, l2, c2) { this.start = position(l1, c1); this.end = position(l2, c2); } },
    Selection: class { constructor(start, end) { Object.assign(this, selection(start, end)); } },
    Uri: { file: (p) => ({ fsPath: p, scheme: 'file', toString: () => `file://${p}` }) },
    workspace: {
      get isTrusted() { return state.trusted; },
      workspaceFolders: [{ uri: { fsPath: PROJECT } }],
      getConfiguration: configuration,
      getWorkspaceFolder: () => undefined,
      get textDocuments() { return [...documents.values()]; },
      openTextDocument: async (uri) => documentOf(uri),
      onDidChangeTextDocument: textChanged.on,
      onDidCloseTextDocument: () => disposable,
      onDidSaveTextDocument: saved.on,
      createFileSystemWatcher: () => ({ onDidChange: onDisk.on, onDidCreate: onDisk.on, onDidDelete: onDisk.on, dispose() {} }),
      onDidChangeConfiguration: () => disposable,
      onDidGrantWorkspaceTrust: (listener) => {
        trustListeners.add(listener);
        return { dispose: () => trustListeners.delete(listener) };
      },
    },
    window: {
      createOutputChannel: () => ({
        info: (m) => state.logs.push(m), warn: (m) => state.logs.push(`WARN ${m}`), debug: () => {}, dispose() {},
      }),
      onDidChangeActiveTextEditor: (listener) => {
        activeListeners.add(listener);
        return { dispose: () => activeListeners.delete(listener) };
      },
      onDidChangeTextEditorSelection: () => disposable,
      showTextDocument: async (doc, options = {}) => {
        const column = options.viewColumn || state.groups.find((g) => g.isActive).viewColumn;
        const editor = showFile(column, doc.uri, options.selection);
        if (options.preserveFocus) syncActiveEditor(); else focus(state.groups[column - 1]);
        return editor;
      },
      tabGroups: {
        get all() { return state.groups; },
        get activeTabGroup() { return state.groups.find((g) => g.isActive); },
        onDidChangeTabs: () => disposable, onDidChangeTabGroups: () => disposable,
        close: async (tabs) => closeTabs(tabs),
      },
      showWarningMessage: (m) => { state.warnings.push(m); },
      showInformationMessage: (m) => { state.messages.push(m); },
      activeTextEditor: undefined,
      get visibleTextEditors() { return state.groups.map((g) => g.activeTab && g.activeTab.editor).filter(Boolean); },
    },
    extensions: {
      getExtension: (id) => {
        if (claude && id === 'anthropic.claude-code') return { isActive: true, packageJSON: { version: claude.version } };
        return state.extensions.has(id) ? { isActive: true, packageJSON: {} } : undefined;
      },
    },
    commands: {
      registerCommand: (id, fn) => { state.registered.set(id, fn); return disposable; },
      getCommands: async () => [...state.registered.keys(), ...(claude ? claude.commands : [])],
      executeCommand: (id, ...args) => {
        state.executed.push([id, ...args]);
        if (claude && /^claude-vscode\.editor\.open(Last)?$/.test(id) && claude.commands.includes(id)) {
          state.addTab(1, 'Claude Code', new vscode.TabInputWebview('mainThreadWebview-claudeVSCodePanel'));
        }
        if (id === 'workbench.trust.manage') state.addTab(1, 'Workspace Trust', {});
        if (id === 'vscode.setEditorLayout') while (state.groups.length < args[0].groups.length) addGroup();
        const focused = FOCUS_COMMANDS.indexOf(id);
        if (focused >= 0 && state.groups[focused]) focus(state.groups[focused]);
        if (id === '_workbench.open') {
          // VS Code's own open, as the bridge uses it: without the keyboard focus, lines and columns from 1
          const [uri, [column, options]] = args;
          const at = options.selection;
          const range = at && { start: position(at.startLineNumber - 1, at.startColumn - 1), end: position(at.endLineNumber - 1, at.endColumn - 1) };
          showFile(column + 1, uri, range, !!options.transient);
          if (state.activation && options.activation === 1 && options.preserveFocus) activate(state.groups[column]);
          else syncActiveEditor();
        }
        if (id === 'runCommands') {
          return args[0].commands.reduce((before, c) => before.then(() => (typeof c === 'string'
            ? vscode.commands.executeCommand(c) : vscode.commands.executeCommand(c.command, ...c.args))), Promise.resolve());
        }
        const fn = state.registered.get(id);
        return Promise.resolve().then(() => (fn ? fn(...args) : undefined));
      },
    },
  };
  return { vscode, state };
}

/**
 * Starts the extension in a fresh "window" and runs `body` with it. `link`: what the plugin's link file holds for
 * this window's folder (null: none). `settings`: user settings, by full key. `before(state, vscode)`: what VS Code
 * restored from last time. Waits of 1.5 s and more (VS Code restoring its editors, a link, Claude Code starting) take
 * no time here. `openAWhile`: the window started ten seconds ago, so files opened in it are no longer taken for
 * what VS Code restores at start-up.
 */
async function inWindow({ link = LINK, claude = null, onTool, settings = {}, before, openAWhile = false, remembered = {}, rememberedHere = {} }, body) {
  const { vscode, state } = fakeVsCode(claude, {
    'vscodeEmbed.showEditor': false, 'vscodeEmbed.openFilesInIntelliJ': true, 'vscodeEmbed.followIntelliJEditor': false,
    'vscodeEmbed.mcpUrl': '', ...settings,
  });
  if (before) before(state, vscode);
  const server = fakeServer(onTool);
  const real = { load: Module._load, fetch: global.fetch, read: ideLink.read, setTimeout: global.setTimeout, now: Date.now };
  Module._load = (request, ...rest) => (request === 'vscode' ? vscode : real.load(request, ...rest));
  global.fetch = server.fetch;
  ideLink.read = (projectPath) => (projectPath === PROJECT ? link : null);
  global.setTimeout = (fn, ms, ...rest) => real.setTimeout(fn, ms >= 1500 ? 30 : ms, ...rest);
  delete require.cache[require.resolve('../extension')];
  const memento = (entries) => {
    const stored = new Map(Object.entries(entries));
    return { get: (k, d) => (stored.has(k) ? stored.get(k) : d), update: async (k, v) => { stored.set(k, v); } };
  };
  // globalState: for every folder; workspaceState: for this window's folder
  const context = { subscriptions: [], globalState: memento(remembered), workspaceState: memento(rememberedHere) };
  try {
    require('../extension').activate(context);
    if (openAWhile) Date.now = () => real.now() + 10000;
    await body({ state, server, context, vscode });
  } finally {
    Date.now = real.now;
    context.subscriptions.forEach((s) => s.dispose()); // stops the long-poll
    await sleep(60);
    Module._load = real.load;
    global.fetch = real.fetch;
    ideLink.read = real.read;
    global.setTimeout = real.setTimeout;
  }
}

const NOTHING_NEW = '{"mentions":[],"commands":[],"editor":null}';
/** A plugin with nothing to say. */
const quietPlugin = async (args) => {
  if (args.op === 'events') { await sleep(20); return NOTHING_NEW; }
  return 'ok';
};

/** The tabs' labels, group by group. */
const tabsOf = (state) => state.groups.map((g) => g.tabs.map((t) => t.label));
/** The views the plugin was told, and the editor layouts VS Code was given, in order. */
const viewsOf = (server) => server.seen.toolCalls.filter((a) => a.op === 'view').map((a) => a.mode);
const layoutsOf = (state) => state.executed.filter(([id]) => id === 'vscode.setEditorLayout').map(([, layout]) => layout);
const STARTED_MS = 150; // the start-up layout is done by then

test('the extension talks to its own IDE and project, and acts on the IDE\'s news', async () => {
  const results = [];
  let polls = 0;
  const onTool = async (args) => {
    if (args.op === 'result') { results.push(args); return 'ok'; }
    if (args.op === 'events' && ++polls === 1) {
      return JSON.stringify({
        mentions: [{ path: `${PROJECT}/A.kt`, startLine: 0, endLine: 0 }],
        commands: [{ id: 7, command: 'vscodeEmbed.dev.state', args: [] }],
        editor: null,
      });
    }
    return quietPlugin(args);
  };
  await inWindow({ onTool }, async ({ state, server }) => {
    // until the IDE's command has run, a second poll has started, and the start-up layout is done
    for (let i = 0; i < 100 && (results.length === 0 || polls < 2 || viewsOf(server).length === 0); i++) await sleep(10);

    const calls = server.seen.toolCalls;
    assert.ok(calls.length >= 4, `only ${calls.length} calls`);
    assert.ok(server.seen.urls.every((u) => u === LINK.mcpUrl), 'not the linked IDE\'s address');
    assert.ok(calls.every((a) => a.key === KEY), 'a call without the key');
    assert.ok(calls.every((a) => a.projectPath === PROJECT), 'a call without this window\'s project');
    assert.ok(calls.some((a) => a.op === 'links' && a.toIde === true), 'the plugin wasn\'t told where links open');
    // no Claude Code here: nothing to cover, and VS Code's editor groups are left as they are
    assert.deepEqual(viewsOf(server), ['split']);
    assert.deepEqual(layoutsOf(state), []);
    assert.ok(calls.some((a) => a.op === 'events' && a.sinceEditor === 0 && a.timeoutSeconds === 15), 'no long-poll');

    // the command from the IDE ran, and its result went back under its id
    assert.equal(results.length, 1);
    assert.equal(results[0].id, 7);
    const answer = JSON.parse(results[0].resultJson).value;
    assert.deepEqual(answer.ide, { name: 'Test IDE', mcpUrl: LINK.mcpUrl, linked: true });
    assert.ok(!results[0].resultJson.includes(KEY), 'the key leaked into dev.state');

    // the mention from the IDE reached Claude Code's command
    const added = state.executed.find(([id]) => id === 'claude-vscode.addToChat');
    assert.ok(added, 'addToChat was not run');
    assert.equal(added[1].fsPath, `${PROJECT}/A.kt`);
    assert.deepEqual(state.warnings, []);
    assert.ok(state.logs.some((l) => l.includes('linked to Test IDE')), state.logs.join('\n'));
    assert.ok(!state.logs.some((l) => l.startsWith('WARN')), state.logs.join('\n'));

    for (const id of ['vscodeEmbed.openInIntelliJ', 'vscodeEmbed.relayout', 'vscodeEmbed.showEditor',
      'vscodeEmbed.hideEditor', 'vscodeEmbed.newClaudeTab', 'vscodeEmbed.makeRoom', 'vscodeEmbed.toggleOpenInIntelliJ',
      'vscodeEmbed.dev.state']) {
      assert.ok(state.registered.has(id), `${id} isn't registered`);
    }
  });
});

test('in a folder no IDE is linked to, the extension waits instead of calling another IDE', async () => {
  const onTool = () => { throw { tool: 'vscodeembed_bridge is internal' }; };
  await inWindow({ link: null, onTool }, async ({ state, server }) => {
    await sleep(120);
    assert.ok(state.logs.some((l) => l.includes('no IDE is linked to this folder')), state.logs.join('\n'));
    assert.ok(!server.seen.toolCalls.some((a) => a.op === 'events'), 'it polled an IDE it isn\'t linked to');
  });
});

test('a Claude Code that still has the commands the bridge uses raises no warning', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state }) => {
    await sleep(120);
    assert.deepEqual(state.warnings, []);
    assert.ok(state.logs.some((l) => l.includes('Claude Code 9.9.9: all 5 commands')), state.logs.join('\n'));
  });
});

test('a Claude Code update that renamed a command is reported, naming the command', async () => {
  const claude = { version: '10.0.0', commands: CLAUDE_COMMANDS.filter((c) => c !== 'claude-vscode.insertAtMention') };
  await inWindow({ claude, onTool: quietPlugin }, async ({ state }) => {
    await sleep(120);
    assert.equal(state.warnings.length, 1, state.warnings.join('\n'));
    assert.match(state.warnings[0], /Claude Code 10\.0\.0 changed something .*claude-vscode\.insertAtMention/);
    assert.ok(!state.warnings[0].includes('addToChat'), 'named a command that is still there');
  });
});

// ---- The layout: Claude Code's tabs, and the editor under or beside them ----

const { SETTINGS, STACKED, SIDE_BY_SIDE } = require('../lib/layout');
const ACTIVITY_BAR = 'workbench.activityBar.location'; // VS Code's own setting: "hidden" hides the activity bar

test('at start-up Claude Code opens, and the editor goes under it', async () => {
  const before = (state, vscode) => state.addTab(1, 'Old.kt', new vscode.TabInputText(vscode.Uri.file(`${PROJECT}/Old.kt`)));
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, before }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    // a plain file VS Code restored went to the IDE last time: closed, so it isn't Claude Code's context
    assert.deepEqual(state.closed, ['Old.kt']);
    assert.deepEqual(state.groups[0].tabs.map((t) => t.label), ['Claude Code']);
    assert.deepEqual(viewsOf(server), ['claude']);
    assert.deepEqual(layoutsOf(state), [STACKED]);
    // the few settings it needs: nothing of VS Code is hidden with a setting (see the test of that below)
    for (const [key, value] of Object.entries(SETTINGS)) assert.equal(state.settings[key], value, key);
    assert.deepEqual(state.warnings, []);
  });
});

test('Show Editor puts the editor beside Claude Code and remembers it; Hide Editor puts it back under', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    await state.registered.get('vscodeEmbed.showEditor')();
    assert.deepEqual(viewsOf(server), ['claude', 'editor']);
    assert.deepEqual(layoutsOf(state), [STACKED, SIDE_BY_SIDE]);
    assert.equal(state.settings['vscodeEmbed.showEditor'], true);

    await state.registered.get('vscodeEmbed.hideEditor')();
    assert.deepEqual(viewsOf(server), ['claude', 'editor', 'claude']);
    assert.deepEqual(layoutsOf(state), [STACKED, SIDE_BY_SIDE, STACKED]);
    assert.equal(state.settings['vscodeEmbed.showEditor'], false);
  });
});

test('a folder opened for the first time, not trusted yet, starts with the editor showing, and keeps it until you hide it', async () => {
  const before = (state) => { state.trusted = false; };
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, before }, async ({ state, server, context }) => {
    await sleep(10);
    // Restricted Mode, from the start: all of VS Code, its activity bar too, and Show Editor pressed
    assert.ok(!(ACTIVITY_BAR in state.settings), 'the activity bar is hidden in Restricted Mode');
    assert.deepEqual(viewsOf(server), ['editor']);
    await sleep(STARTED_MS);
    // and VS Code's Workspace Trust page, nothing covered
    assert.deepEqual(tabsOf(state), [['Workspace Trust']]);
    assert.deepEqual(viewsOf(server), ['editor']);
    assert.deepEqual(layoutsOf(state), []);

    state.trust();
    await sleep(STARTED_MS);
    // trusted: Claude Code opens, with the editor beside it and VS Code's activity bar
    assert.deepEqual(tabsOf(state)[0], ['Claude Code']);
    assert.deepEqual(viewsOf(server), ['editor', 'editor']);
    assert.deepEqual(layoutsOf(state), [SIDE_BY_SIDE]);
    assert.ok(!(ACTIVITY_BAR in state.settings), 'the activity bar is hidden');

    // Show Editor, pressed again: Claude Code only, from now on in this folder
    await state.registered.get('vscodeEmbed.hideEditor')();
    assert.deepEqual(viewsOf(server), ['editor', 'editor', 'claude']);
    assert.deepEqual(layoutsOf(state), [SIDE_BY_SIDE, STACKED]);
    assert.equal(context.workspaceState.get('vscodeEmbed.showEditorHere'), false);
  });
});

test('a new folder you trust in VS Code\'s own prompt, before its Workspace Trust page would open, starts with the editor too', async () => {
  const before = (state) => { state.trusted = false; };
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, before }, async ({ state, server }) => {
    await sleep(5);
    state.trust(); // "Yes, I trust the authors", in the prompt VS Code shows when it opens the folder
    await sleep(STARTED_MS);
    assert.deepEqual(tabsOf(state)[0], ['Claude Code']);
    assert.ok(!tabsOf(state).flat().includes('Workspace Trust'), 'the Workspace Trust page opened in a trusted folder');
    assert.deepEqual(layoutsOf(state), [SIDE_BY_SIDE]);
    assert.equal(viewsOf(server).at(-1), 'editor');
    assert.ok(!viewsOf(server).includes('claude'), 'the editor was covered');
    assert.ok(!(ACTIVITY_BAR in state.settings), 'the activity bar is hidden');
  });
});

test('Show Editor in Restricted Mode: the button shows your choice, which holds once the folder is trusted', async () => {
  const before = (state) => { state.trusted = false; };
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, before }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    await state.registered.get('vscodeEmbed.hideEditor')();
    assert.deepEqual(viewsOf(server), ['editor', 'split']); // nothing covered: the trust page stays in sight
    assert.deepEqual(layoutsOf(state), []);

    state.trust();
    await sleep(STARTED_MS);
    assert.deepEqual(viewsOf(server), ['editor', 'split', 'claude']);
    assert.deepEqual(layoutsOf(state), [STACKED]);
  });
});

test('a folder that isn\'t trusted, but where you hid the editor before, is not a new one', async () => {
  const before = (state) => { state.trusted = false; };
  const rememberedHere = { 'vscodeEmbed.showEditorHere': false };
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, before, rememberedHere }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    assert.deepEqual(viewsOf(server), ['split']);
    state.trust();
    await sleep(STARTED_MS);
    assert.deepEqual(viewsOf(server), ['split', 'claude']);
    assert.deepEqual(layoutsOf(state), [STACKED]);
  });
});

test('each folder keeps the view you chose in it; a trusted folder you never chose in follows what you chose last', async () => {
  // the editor shown here earlier, and hidden since in another folder (the setting)
  const rememberedHere = { 'vscodeEmbed.showEditorHere': true };
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, rememberedHere }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    assert.deepEqual(viewsOf(server), ['editor']);
    assert.ok(!(ACTIVITY_BAR in state.settings), 'the activity bar is hidden');
  });
  // never chosen here, shown last in another folder
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, settings: { 'vscodeEmbed.showEditor': true } }, async ({ server }) => {
    await sleep(STARTED_MS);
    assert.deepEqual(viewsOf(server), ['editor']);
  });
});

test('nothing of VS Code is set or closed to hide it, whatever the view: the plugin draws Claude Code over it', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    await state.registered.get('vscodeEmbed.showEditor')();
    await state.registered.get('vscodeEmbed.hideEditor')();
    assert.deepEqual(viewsOf(server), ['claude', 'editor', 'claude']);
    assert.deepEqual(Object.keys(state.settings).filter((key) => !key.startsWith('vscodeEmbed.')).sort(), Object.keys(SETTINGS).sort());
    const closing = state.executed.map(([id]) => id).filter((id) => /close(Sidebar|AuxiliaryBar|Panel)|toggle.*Visibility/.test(id));
    assert.deepEqual(closing, []);
    // the plugin is told the view, and nothing about VS Code's bars
    assert.ok(server.seen.toolCalls.filter((a) => a.op === 'view').every((a) => !('showActivityBar' in a)));
  });
});

test('when the plugin says Claude Code has no room, VS Code\'s side bars and bottom panel are closed, and nothing else', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state }) => {
    await sleep(STARTED_MS);
    const before = state.executed.length;
    await state.registered.get('vscodeEmbed.makeRoom')();
    assert.deepEqual(state.executed.slice(before).map(([id]) => id),
      ['workbench.action.closeSidebar', 'workbench.action.closeAuxiliaryBar', 'workbench.action.closePanel']);
    assert.deepEqual(Object.keys(state.settings).filter((key) => !key.startsWith('vscodeEmbed.')).sort(), Object.keys(SETTINGS).sort());
  });
});

test('an activity bar setting of your own is left alone, whatever the editor does', async () => {
  const settings = { [ACTIVITY_BAR]: 'top' };
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, settings }, async ({ state }) => {
    await sleep(STARTED_MS);
    assert.equal(state.settings[ACTIVITY_BAR], 'top');
    await state.registered.get('vscodeEmbed.showEditor')();
    await state.registered.get('vscodeEmbed.hideEditor')();
    assert.equal(state.settings[ACTIVITY_BAR], 'top');
  });
});

test('without Claude Code, VS Code keeps its activity bar', async () => {
  await inWindow({ onTool: quietPlugin }, async ({ state }) => {
    await sleep(STARTED_MS);
    assert.ok(!(ACTIVITY_BAR in state.settings));
  });
});

test('the editor shows by itself while it has something to look at, and goes back under after', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state, server, vscode }) => {
    await sleep(STARTED_MS);
    const relayout = state.registered.get('vscodeEmbed.relayout');

    // a plain file on its way to the IDE: nothing to look at
    state.addTab(2, 'A.kt', new vscode.TabInputText(vscode.Uri.file(`${PROJECT}/A.kt`)));
    await relayout();
    assert.deepEqual(viewsOf(server).slice(1), ['claude']);

    // Claude's proposed edit
    const diff = state.addTab(2, 'A.kt ↔ A.kt', new vscode.TabInputTextDiff());
    await relayout();
    assert.deepEqual(viewsOf(server).slice(2), ['split']);
    assert.deepEqual(layoutsOf(state).slice(-1), [SIDE_BY_SIDE]);

    // accepted or rejected: the tab closes
    await vscode.window.tabGroups.close(diff);
    await relayout();
    assert.deepEqual(viewsOf(server).slice(3), ['claude']);
    assert.deepEqual(layoutsOf(state).slice(-1), [STACKED]);
  });
});

test('Claude Code\'s other webviews, such as a plan\'s preview, show beside the conversation', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state, server, vscode }) => {
    await sleep(STARTED_MS);
    state.addTab(2, 'Plan', new vscode.TabInputWebview('mainThreadWebview-claudePlanPreview'));
    await state.registered.get('vscodeEmbed.relayout')();
    assert.deepEqual(viewsOf(server), ['claude', 'split']);
    assert.deepEqual(state.groups.map((g) => g.tabs.map((t) => t.label)), [['Claude Code'], ['Plan']]);
  });
});

test('with files opening in VS Code, a file you open shows beside Claude Code', async () => {
  const settings = { 'vscodeEmbed.openFilesInIntelliJ': false };
  const before = (state, vscode) => state.addTab(2, 'Mine.kt', new vscode.TabInputText(vscode.Uri.file(`${PROJECT}/Mine.kt`)));
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin, settings, before }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    assert.deepEqual(state.closed, []); // your file from last time stays
    assert.ok(server.seen.toolCalls.some((a) => a.op === 'links' && a.toIde === false), 'links still go to the IDE');
    assert.deepEqual(viewsOf(server), ['split']);
    assert.deepEqual(layoutsOf(state), [SIDE_BY_SIDE]);
  });
});

test('New Claude Code Tab runs Claude Code\'s own command, from Claude Code\'s group', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state }) => {
    await sleep(STARTED_MS);
    await state.registered.get('vscodeEmbed.newClaudeTab')();
    const ids = state.executed.map(([id]) => id);
    const opened = ids.lastIndexOf('claude-vscode.editor.open');
    assert.ok(opened > 0, 'Claude Code\'s Open in New Tab wasn\'t run');
    assert.equal(ids[opened - 1], 'workbench.action.focusFirstEditorGroup');
    assert.deepEqual(state.groups[0].tabs.map((t) => t.label), ['Claude Code', 'Claude Code']);
  });
});

test('after the last Claude Code tab is closed, nothing is covered and VS Code\'s layout is left alone', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state, server, vscode }) => {
    await sleep(STARTED_MS);
    await vscode.window.tabGroups.close(state.groups[0].tabs);
    await state.registered.get('vscodeEmbed.relayout')();
    assert.deepEqual(viewsOf(server), ['claude', 'split']);
    assert.deepEqual(layoutsOf(state), [STACKED]);
  });
});

test('Claude Code Only with no Claude Code tab open opens one, and covers the editor again', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state, server, vscode }) => {
    await sleep(STARTED_MS);
    await vscode.window.tabGroups.close(state.groups[0].tabs);
    await state.registered.get('vscodeEmbed.relayout')();
    const before = state.executed.length;
    await state.registered.get('vscodeEmbed.hideEditor')();
    const ids = state.executed.slice(before).map(([id]) => id);
    const opened = ids.indexOf('claude-vscode.editor.openLast');
    assert.ok(opened > 0, `Claude Code's last conversation wasn't opened: ${ids}`);
    assert.equal(ids[opened - 1], 'workbench.action.focusFirstEditorGroup');
    assert.equal(viewsOf(server).at(-1), 'claude');
  });
});

test('Claude Code Only with a Claude Code tab open opens no other', async () => {
  await inWindow({ claude: CLAUDE_CODE, onTool: quietPlugin }, async ({ state }) => {
    await sleep(STARTED_MS);
    const before = state.executed.length;
    await state.registered.get('vscodeEmbed.hideEditor')();
    const ids = state.executed.slice(before).map(([id]) => id);
    assert.ok(!ids.some((id) => id.startsWith('claude-vscode.')), `${ids}`);
  });
});

// ---- The copy of the IDE's file, for Claude Code's context ----

const FOLLOW = { 'vscodeEmbed.followIntelliJEditor': true };

/** A plugin that reports the IDE's editor (`news.editor`: { version, path, startLine, endLine }) once it is set or changes. */
const pluginWithEditor = (news, onOpen = () => {}) => async (args) => {
  if (args.filePath) onOpen(args);
  if (args.op === 'events' && news.editor && args.sinceEditor < news.editor.version) {
    return JSON.stringify({ mentions: [], commands: [], editor: news.editor });
  }
  return quietPlugin(args);
};
const idsOf = (state) => state.executed.map(([id]) => id);
const FOLLOWED_MS = 150; // the IDE's news has arrived and the copy shows it by then

test('the IDE\'s file and selection reach Claude Code in one command to VS Code, and the keyboard focus never moves', async () => {
  const news = {};
  await inWindow({ claude: CLAUDE_CODE, onTool: pluginWithEditor(news), settings: FOLLOW }, async ({ state }) => {
    await sleep(STARTED_MS);
    news.editor = { version: 1, path: `${PROJECT}/A.kt`, startLine: 3, endLine: 5 };
    await sleep(FOLLOWED_MS);

    // the copy is in the editor group, and Claude Code's group is the active one
    assert.deepEqual(tabsOf(state), [['Claude Code'], ['A.kt']]);
    assert.equal(state.groups[0].isActive, true);
    // what Claude Code was told: the file with its selection as the active editor, then no active editor (it keeps what it read)
    assert.deepEqual(state.activeEditors, [`${PROJECT}/A.kt:3-5`, '(none)']);
    // one command: the file opens in the copy's tab with its selection, then the copy's group becomes the active
    // one without the focus, and Claude Code's again
    const runs = state.executed.filter(([id]) => id === 'runCommands');
    assert.equal(runs.length, 1);
    const [open, activate, home] = runs[0][1].commands;
    const copy = { preserveFocus: true, transient: true, override: 1 };
    assert.equal(open.command, '_workbench.open');
    assert.equal(open.args[0].fsPath, `${PROJECT}/A.kt`);
    assert.deepEqual(open.args[1], [1, {
      ...copy, selection: { startLineNumber: 3, startColumn: 1, endLineNumber: 5, endColumn: 15 }, selectionRevealType: 1,
    }]);
    assert.equal(activate.command, '_workbench.open');
    assert.equal(activate.args[0].fsPath, `${PROJECT}/A.kt`);
    assert.deepEqual(activate.args[1], [1, { ...copy, activation: 1 }]);
    assert.equal(home, 'workbench.action.focusFirstEditorGroup');
    assert.ok(!idsOf(state).includes('workbench.action.focusSecondEditorGroup'), 'the editor group got the focus');

    // another selection in the IDE: the same again
    news.editor = { version: 2, path: `${PROJECT}/A.kt`, startLine: 10, endLine: 10 };
    await sleep(FOLLOWED_MS);
    assert.deepEqual(state.activeEditors.slice(2), [`${PROJECT}/A.kt:10-10`, '(none)']);
    assert.ok(!idsOf(state).includes('workbench.action.focusSecondEditorGroup'), 'the editor group got the focus');
    assert.ok(!state.logs.some((l) => l.startsWith('WARN')), state.logs.join('\n'));
  });
});

test('when the IDE moves on to another file, it takes the copy\'s tab in place: never two tabs, nothing to close', async () => {
  const news = {};
  await inWindow({ claude: CLAUDE_CODE, onTool: pluginWithEditor(news), settings: FOLLOW }, async ({ state }) => {
    await sleep(STARTED_MS);
    news.editor = { version: 1, path: `${PROJECT}/A.kt`, startLine: 3, endLine: 5 };
    await sleep(FOLLOWED_MS);
    news.editor = { version: 2, path: `${PROJECT}/B.kt`, startLine: 0, endLine: 0 };
    await sleep(FOLLOWED_MS);

    assert.deepEqual(tabsOf(state), [['Claude Code'], ['B.kt']]);
    assert.deepEqual(state.replaced, ['A.kt']);
    assert.deepEqual(state.closed, [], 'B.kt got a second tab, and A.kt\'s was closed after');
    assert.equal(state.groups[0].isActive, true);
    assert.deepEqual(state.activeEditors, [`${PROJECT}/A.kt:3-5`, '(none)', `${PROJECT}/B.kt:1-1`, '(none)']);
    assert.ok(!state.logs.some((l) => l.startsWith('WARN')), state.logs.join('\n'));
  });
});

test('an editor that still holds the keyboard focus from earlier: Claude Code\'s group is the active one again each time', async () => {
  const news = {};
  const before = (state) => { state.staleFocus = true; };
  await inWindow({ claude: CLAUDE_CODE, onTool: pluginWithEditor(news), settings: FOLLOW, before }, async ({ state }) => {
    await sleep(STARTED_MS);
    news.editor = { version: 1, path: `${PROJECT}/A.kt`, startLine: 3, endLine: 5 };
    await sleep(FOLLOWED_MS);
    assert.equal(state.groups[0].isActive, true, 'the editor group stayed the active one');
    assert.deepEqual(state.activeEditors, [`${PROJECT}/A.kt:3-5`, '(none)']);

    // the focus made A.kt's tab an ordinary one, so B.kt gets a tab of its own, and A.kt's closes after
    news.editor = { version: 2, path: `${PROJECT}/B.kt`, startLine: 0, endLine: 0 };
    await sleep(FOLLOWED_MS);
    assert.equal(state.groups[0].isActive, true, 'the editor group stayed the active one');
    assert.deepEqual(tabsOf(state), [['Claude Code'], ['B.kt']]);
    assert.deepEqual(state.closed, ['A.kt']);
    assert.deepEqual(state.activeEditors.slice(2), [`${PROJECT}/B.kt:1-1`, '(none)']);
    assert.equal(idsOf(state).filter((id) => id === 'runCommands').length, 2); // one command each time, no other focus commands
    assert.ok(!idsOf(state).includes('workbench.action.focusSecondEditorGroup'), 'the editor group got the focus');
    assert.ok(!state.logs.some((l) => l.startsWith('WARN')), state.logs.join('\n'));
  });
});

test('in a VS Code without that option the copy still reaches Claude Code, with the focus, and the log says so once', async () => {
  const news = {};
  const before = (state) => { state.activation = false; };
  await inWindow({ claude: CLAUDE_CODE, onTool: pluginWithEditor(news), settings: FOLLOW, before }, async ({ state }) => {
    await sleep(STARTED_MS);
    news.editor = { version: 1, path: `${PROJECT}/A.kt`, startLine: 3, endLine: 5 };
    await sleep(FOLLOWED_MS);
    assert.deepEqual(state.activeEditors, [`${PROJECT}/A.kt:3-5`, '(none)']);
    assert.equal(state.groups[0].isActive, true);
    assert.equal(idsOf(state).filter((id) => id === 'workbench.action.focusSecondEditorGroup').length, 1);

    news.editor = { version: 2, path: `${PROJECT}/A.kt`, startLine: 10, endLine: 10 };
    await sleep(FOLLOWED_MS);
    assert.deepEqual(state.activeEditors.slice(2), [`${PROJECT}/A.kt:10-10`, '(none)']);
    assert.equal(idsOf(state).filter((id) => id === 'runCommands').length, 1, 'tried the option again');
    assert.equal(state.logs.filter((l) => l.startsWith('WARN') && l.includes('without the keyboard focus')).length, 1, state.logs.join('\n'));
  });
});

test('a file Claude Code opens beside its tabs goes to the IDE and stays as the copy; Claude Code\'s group is active again first', async () => {
  const news = {};
  const seen = {};
  const onOpen = () => { seen.claudeActive = seen.state.groups[0].isActive; };
  await inWindow({ claude: CLAUDE_CODE, onTool: pluginWithEditor(news, onOpen), settings: FOLLOW, openAWhile: true }, async ({ state, server }) => {
    seen.state = state;
    await sleep(STARTED_MS);
    state.open(2, `${PROJECT}/B.kt`, 12); // Claude Code, for a file you clicked in it
    assert.equal(state.groups[1].isActive, true);
    await sleep(300);

    const opened = server.seen.toolCalls.filter((a) => a.filePath);
    assert.deepEqual(opened.map((a) => [a.filePath, a.line]), [[`${PROJECT}/B.kt`, 12]]);
    assert.equal(seen.claudeActive, true, 'the IDE was asked while the editor group was still the active one');
    assert.equal(state.groups[0].isActive, true);
    assert.deepEqual(state.closed, [], 'the tab was closed');
    assert.deepEqual(tabsOf(state), [['Claude Code'], ['B.kt']]);

    // it is the copy now: when the IDE moves on to another file, that one takes its place
    news.editor = { version: 1, path: `${PROJECT}/C.kt`, startLine: 0, endLine: 0 };
    await sleep(FOLLOWED_MS);
    assert.deepEqual(tabsOf(state), [['Claude Code'], ['C.kt']]);
    assert.deepEqual(state.closed, ['B.kt']);
    assert.deepEqual(state.warnings, []);
  });
});

test('a file opened among Claude Code\'s tabs closes once the IDE has it; the copy the IDE\'s news made of it meanwhile stays', async () => {
  const news = {};
  const plugin = async (args) => {
    if (!args.filePath) return pluginWithEditor(news)(args);
    news.editor = { version: 1, path: args.filePath, startLine: args.line, endLine: args.line }; // the IDE shows it
    await sleep(150); // and its news reaches VS Code before its answer does
    return 'ok';
  };
  await inWindow({ claude: CLAUDE_CODE, onTool: plugin, settings: FOLLOW, openAWhile: true }, async ({ state }) => {
    await sleep(STARTED_MS);
    state.open(1, `${PROJECT}/B.kt`, 12);
    await sleep(600);
    assert.deepEqual(tabsOf(state), [['Claude Code'], ['B.kt']]);
    assert.deepEqual(state.closed, ['B.kt'], 'the copy was closed too, which leaves the editor group empty');
    assert.deepEqual(state.warnings, []);
  });
});

test('with no Claude Code tab, a file opened in VS Code goes to the IDE and its tab closes', async () => {
  await inWindow({ onTool: quietPlugin, settings: FOLLOW, openAWhile: true }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    state.open(1, `${PROJECT}/B.kt`, 4);
    await sleep(300);
    assert.deepEqual(server.seen.toolCalls.filter((a) => a.filePath).map((a) => [a.filePath, a.line]), [[`${PROJECT}/B.kt`, 4]]);
    assert.deepEqual(state.closed, ['B.kt']);
  });
});

// ---- What changed on disk: VS Code web → the IDE, and the IDE → VS Code web ----

const changedOf = (server) => server.seen.toolCalls.filter((a) => a.op === 'changed').map((a) => a.paths);
const CHANGES_SENT_MS = 250; // changes wait 100 ms for the ones that come with them

test('a file saved in VS Code, or written in the folder by anything, is reported to the IDE: once, with the others', async () => {
  await inWindow({ onTool: quietPlugin }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    state.save(`${PROJECT}/A.kt`);
    state.changeOnDisk(`${PROJECT}/A.kt`);      // the watcher sees the save too
    state.changeOnDisk(`${PROJECT}/src/New.kt`); // Claude Code wrote a file
    state.changeOnDisk('/some/output', 'output'); // not a file on disk
    await sleep(CHANGES_SENT_MS);
    assert.deepEqual(changedOf(server), [`${PROJECT}/A.kt\n${PROJECT}/src/New.kt`]);
    const call = server.seen.toolCalls.find((a) => a.op === 'changed');
    assert.equal(call.key, KEY);
    assert.equal(call.projectPath, PROJECT);

    state.changeOnDisk(`${PROJECT}/B.kt`);
    await sleep(CHANGES_SENT_MS);
    assert.deepEqual(changedOf(server), [`${PROJECT}/A.kt\n${PROJECT}/src/New.kt`, `${PROJECT}/B.kt`]);
  });
});

test('more changes than can be listed (a build) are reported as one "many": no paths', async () => {
  await inWindow({ onTool: quietPlugin }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    for (let i = 0; i < 500; i++) state.changeOnDisk(`${PROJECT}/build/classes/C${i}.class`);
    await sleep(CHANGES_SENT_MS);
    assert.deepEqual(changedOf(server), ['']);
  });
});

test('in a folder no IDE is linked to, changes are reported to nobody', async () => {
  await inWindow({ link: null, onTool: quietPlugin }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    state.save(`${PROJECT}/A.kt`);
    await sleep(CHANGES_SENT_MS);
    assert.deepEqual(changedOf(server), []);
  });
});

test('an IDE that doesn\'t know about changes yet (an older plugin) is no trouble', async () => {
  const onTool = async (args) => {
    if (args.op === 'changed') throw { tool: 'Unknown op: changed' };
    return quietPlugin(args);
  };
  await inWindow({ onTool }, async ({ state, server }) => {
    await sleep(STARTED_MS);
    state.save(`${PROJECT}/A.kt`);
    await sleep(CHANGES_SENT_MS);
    state.save(`${PROJECT}/B.kt`);
    await sleep(CHANGES_SENT_MS);
    assert.deepEqual(changedOf(server), [`${PROJECT}/A.kt`, `${PROJECT}/B.kt`]);
    assert.ok(!state.logs.some((l) => l.startsWith('WARN')), state.logs.join('\n'));
    assert.deepEqual(state.warnings, []);
  });
});

test('lines of a file the IDE saved just now are selected once VS Code has read the file again, not before', async () => {
  const news = {};
  await inWindow({ claude: CLAUDE_CODE, onTool: pluginWithEditor(news), settings: FOLLOW }, async ({ state }) => {
    await sleep(STARTED_MS);
    state.lines.set(`${PROJECT}/A.kt`, 10);
    news.editor = { version: 1, path: `${PROJECT}/A.kt`, startLine: 0, endLine: 0, savedAt: 0 };
    await sleep(FOLLOWED_MS);
    assert.deepEqual(state.activeEditors, [`${PROJECT}/A.kt:1-1`, '(none)']);

    // five lines typed at the end in the IDE and selected: it saves the file, and says so
    news.editor = { version: 2, path: `${PROJECT}/A.kt`, startLine: 11, endLine: 15, savedAt: Date.now() };
    await sleep(FOLLOWED_MS);
    assert.deepEqual(state.activeEditors.slice(2), [], 'selected in the old text, which has no such lines');
    state.readAgain(`${PROJECT}/A.kt`, 15);
    await sleep(FOLLOWED_MS);
    assert.deepEqual(state.activeEditors.slice(2), [`${PROJECT}/A.kt:11-15`, '(none)']);
  });
});

test('a file VS Code had not loaded is read as the IDE saved it: nothing to wait for', async () => {
  const news = {};
  await inWindow({ claude: CLAUDE_CODE, onTool: pluginWithEditor(news), settings: FOLLOW }, async ({ state }) => {
    await sleep(STARTED_MS);
    news.editor = { version: 1, path: `${PROJECT}/A.kt`, startLine: 3, endLine: 5, savedAt: Date.now() };
    await sleep(FOLLOWED_MS);
    assert.deepEqual(state.activeEditors, [`${PROJECT}/A.kt:3-5`, '(none)']);
  });
});

test('a save that changed nothing VS Code would read again holds the selection up for a second at most', async () => {
  const news = {};
  await inWindow({ claude: CLAUDE_CODE, onTool: pluginWithEditor(news), settings: FOLLOW }, async ({ state }) => {
    await sleep(STARTED_MS);
    news.editor = { version: 1, path: `${PROJECT}/A.kt`, startLine: 0, endLine: 0, savedAt: 0 };
    await sleep(FOLLOWED_MS);
    news.editor = { version: 2, path: `${PROJECT}/A.kt`, startLine: 3, endLine: 5, savedAt: Date.now() };
    await sleep(1000 + FOLLOWED_MS + 200);
    assert.deepEqual(state.activeEditors.slice(2), [`${PROJECT}/A.kt:3-5`, '(none)']);
  });
});
