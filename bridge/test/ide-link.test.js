'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const ideLink = require('../lib/ide-link');

test('the link file name is the same one the plugin computes', () => {
  // the same two cases are in the plugin's IdeLinkTest.kt: both sides must agree, or the bridge never finds the IDE
  assert.equal(ideLink.fileName('/Users/me/dev/my project'), '61f362c3458034a6.json');
  assert.equal(ideLink.fileName('C:/Users/me/dev/app'), 'e9d04f32c461a6ef.json');
});

test('reads the link the plugin wrote for a project', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'vscode-embed-test-'));
  try {
    const link = { mcpUrl: 'http://127.0.0.1:64999/stream', key: 'abc123', ide: 'PyCharm', project: '/p/app' };
    fs.writeFileSync(path.join(dir, ideLink.fileName('/p/app')), JSON.stringify(link));
    assert.deepEqual(ideLink.read('/p/app', dir), link);
    assert.equal(ideLink.read('/p/other', dir), null); // no panel for that project
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('a damaged or incomplete link file is no link', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'vscode-embed-test-'));
  try {
    fs.writeFileSync(path.join(dir, ideLink.fileName('/p/half')), '{"mcpUrl":"http://127.0');
    assert.equal(ideLink.read('/p/half', dir), null);
    fs.writeFileSync(path.join(dir, ideLink.fileName('/p/nokey')), JSON.stringify({ mcpUrl: 'http://127.0.0.1:1/stream' }));
    assert.equal(ideLink.read('/p/nokey', dir), null);
    fs.writeFileSync(path.join(dir, ideLink.fileName('/p/null')), 'null');
    assert.equal(ideLink.read('/p/null', dir), null);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
