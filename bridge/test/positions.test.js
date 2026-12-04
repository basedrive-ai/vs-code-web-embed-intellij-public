'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { projectPath, lineFor, positionOf, describe } = require('../lib/positions');

const pos = (line, character) => ({ line, character });
const caret = (line, character) => ({ isEmpty: true, active: pos(line, character), start: pos(line, character), end: pos(line, character) });
const range = (l1, c1, l2, c2) => ({ isEmpty: false, active: pos(l2, c2), start: pos(l1, c1), end: pos(l2, c2) });

test('project paths are written the way the IDE writes them', () => {
  assert.equal(projectPath('/Users/me/app', 'darwin'), '/Users/me/app');
  assert.equal(projectPath('/home/me/app', 'linux'), '/home/me/app');
  assert.equal(projectPath('c:\\Users\\me\\app', 'win32'), 'C:/Users/me/app');
  assert.equal(projectPath('D:\\work', 'win32'), 'D:/work');
});

test('a caret becomes line and column, 1-based', () => {
  assert.deepEqual(positionOf(caret(0, 0)), { line: 1, column: 1 });
  assert.deepEqual(positionOf(caret(11, 4)), { line: 12, column: 5 });
});

test('a range of lines becomes line..endLine', () => {
  // as Claude Code selects lines 3-6: from line 3 down to column 0 of line 7
  assert.deepEqual(positionOf(range(2, 0, 6, 0)), { line: 3, column: 1, endLine: 6 });
  // a range that ends inside its last line includes that line
  assert.deepEqual(positionOf(range(2, 4, 5, 10)), { line: 3, column: 1, endLine: 6 });
});

test('a selection within one line is a position, not a range', () => {
  assert.deepEqual(positionOf(range(4, 2, 4, 9)), { line: 5, column: 3 });
  assert.deepEqual(positionOf(range(4, 0, 5, 0)), { line: 5, column: 1 }); // exactly one whole line
});

test('lineFor finds the line of a location in a file', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'vscode-embed-test-'));
  try {
    const lf = path.join(dir, 'lf.md');
    fs.writeFileSync(lf, '# Title\n\nfirst\n## Setup steps\nsecond line\nthird\n');
    assert.equal(lineFor(lf, undefined), 0);
    assert.equal(lineFor(lf, {}), 0);
    assert.equal(lineFor(lf, { startLine: 5 }), 5);
    assert.equal(lineFor(lf, { searchText: 'second line' }), 5);
    assert.equal(lineFor(lf, { searchText: 'second line\nthird' }), 5);
    assert.equal(lineFor(lf, { searchText: 'not there' }), 0);
    assert.equal(lineFor(lf, { heading: 'setup steps ' }), 4);
    assert.equal(lineFor(lf, { heading: 'Missing' }), 0);

    const crlf = path.join(dir, 'crlf.txt');
    fs.writeFileSync(crlf, 'one\r\ntwo\r\nthree\r\nfour\r\n');
    assert.equal(lineFor(crlf, { searchText: 'two\nthree' }), 2); // the text was copied with plain line ends
    assert.equal(lineFor(path.join(dir, 'none.txt'), { searchText: 'x' }), 0); // unreadable file
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('describe names a mention for the log', () => {
  assert.equal(describe({ path: '/p/A.kt', startLine: 0, endLine: 0 }), '/p/A.kt');
  assert.equal(describe({ path: '/p/A.kt', startLine: 3, endLine: 3 }), '/p/A.kt#L3');
  assert.equal(describe({ path: '/p/A.kt', startLine: 3, endLine: 6 }), '/p/A.kt#L3-6');
});
