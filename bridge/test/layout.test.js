'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const {
  viewFor, isSpecial, settingsPlan, SETTINGS, STACKED, SIDE_BY_SIDE,
} = require('../lib/layout');

test('the editor is under Claude Code unless it has something to show, or you asked for it', () => {
  assert.deepEqual(viewFor({ claude: true, showEditor: false, special: false }), { mode: 'claude', layout: STACKED });
  assert.deepEqual(viewFor({ claude: true, showEditor: false, special: true }), { mode: 'split', layout: SIDE_BY_SIDE });
  assert.deepEqual(viewFor({ claude: true, showEditor: true, special: false }), { mode: 'editor', layout: SIDE_BY_SIDE });
  assert.deepEqual(viewFor({ claude: true, showEditor: true, special: true }), { mode: 'editor', layout: SIDE_BY_SIDE });
});

test('with no Claude Code tab nothing is covered, and VS Code\'s own layout stays', () => {
  assert.deepEqual(viewFor({ claude: false, showEditor: false, special: false }), { mode: 'split', layout: null });
  assert.deepEqual(viewFor({ claude: false, showEditor: true, special: true }), { mode: 'editor', layout: null });
});

test('stacked: Claude Code\'s group on top, the editor a strip below; side by side otherwise', () => {
  assert.equal(STACKED.orientation, 1);
  assert.ok(STACKED.groups[0].size > STACKED.groups[1].size);
  assert.equal(SIDE_BY_SIDE.orientation, 0);
  assert.equal(SIDE_BY_SIDE.groups.length, 2);
});

test('what counts as something to look at in the editor group', () => {
  assert.equal(isSpecial({ kind: 'none', toIde: true, mirror: false }), false);
  assert.equal(isSpecial({ kind: 'claude', toIde: true, mirror: false }), false);
  assert.equal(isSpecial({ kind: 'other', toIde: true, mirror: false }), true); // a diff, a preview, Settings
  // a plain file: on its way to the IDE, or the copy of the IDE's file: no
  assert.equal(isSpecial({ kind: 'file', toIde: true, mirror: false }), false);
  assert.equal(isSpecial({ kind: 'file', toIde: false, mirror: true }), false);
  // files stay in VS Code: it's what you opened
  assert.equal(isSpecial({ kind: 'file', toIde: false, mirror: false }), true);
});

const valuesOf = (settings) => (key) => settings[key];

test('settings: the needed ones are set, except where you set that key yourself', () => {
  assert.deepEqual(settingsPlan([], valuesOf({})).set, Object.entries(SETTINGS));
  const user = { 'claudeCode.preferredLocation': 'sidebar', 'workbench.startupEditor': 'none' };
  // preferredLocation is yours; startupEditor already holds the value
  assert.deepEqual(settingsPlan([], valuesOf(user)).set, [['workbench.editor.useModal', 'off']]);
  // …unless this extension set it earlier (Claude Code changes preferredLocation itself when it opens in a side bar)
  assert.deepEqual(settingsPlan(['claudeCode.preferredLocation'], valuesOf(user)).set,
    [['claudeCode.preferredLocation', 'panel'], ['workbench.editor.useModal', 'off']]);
  // what it set stays on record; a key that is no longer one of the needed settings drops off it
  assert.deepEqual(settingsPlan(['claudeCode.preferredLocation', 'editor.fontSize'], valuesOf(user)).keep, ['claudeCode.preferredLocation']);
});
