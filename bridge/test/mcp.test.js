'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { mcpClient, textOf } = require('../lib/mcp');
const { fakeServer } = require('./fake-server');

const client = (server, url = () => 'http://127.0.0.1:1/stream') => mcpClient({ url, version: '0.0.0', fetch: server.fetch });

test('connects once, then calls tools in that session', async () => {
  const server = fakeServer(() => 'ok');
  const mcp = client(server);
  assert.equal(textOf(await mcp.callTool('t', { a: 1 })), 'ok');
  assert.equal(textOf(await mcp.callTool('t', { a: 2 })), 'ok');
  assert.equal(server.seen.initialize, 1);
  assert.deepEqual(server.seen.sessions, ['s1', 's1']);
  assert.deepEqual(server.seen.toolCalls, [{ a: 1 }, { a: 2 }]);
});

test('a broken connection is reconnected once and the call repeated', async () => {
  const server = fakeServer((args, n) => {
    if (n === 1) throw { http: 404 }; // the session is gone: the IDE restarted
    return 'ok';
  });
  const mcp = client(server);
  assert.equal(textOf(await mcp.callTool('t', { projectPath: '/p' })), 'ok');
  assert.equal(server.seen.initialize, 2);
  assert.deepEqual(server.seen.sessions, ['s1', 's2']);
});

test('a tool error is reported without reconnecting', async () => {
  const server = fakeServer(() => { throw { tool: 'File not found: /p/x' }; });
  const mcp = client(server);
  await assert.rejects(mcp.callTool('t', { filePath: '/p/x' }), /File not found/);
  assert.equal(server.seen.initialize, 1);
  assert.equal(server.seen.toolCalls.length, 1);
});

test('calls for this window\'s project never fall back to another project', async () => {
  const server = fakeServer((args) => {
    if (args.projectPath) throw { tool: 'No project at /p' };
    return 'events of some other project';
  });
  const mcp = client(server);
  await assert.rejects(mcp.callTool('vscodeembed_bridge', { op: 'events', projectPath: '/p' }), /No project/);
  assert.ok(server.seen.toolCalls.every((a) => a.projectPath === '/p'), 'projectPath was dropped');

  // the same when the connection is what fails
  const down = fakeServer(() => { throw { http: 500 }; });
  await assert.rejects(client(down).callTool('vscodeembed_bridge', { op: 'events', projectPath: '/p' }), /HTTP 500/);
  assert.ok(down.seen.toolCalls.every((a) => a.projectPath === '/p'), 'projectPath was dropped');
});

test('opening a file may fall back to whichever project the IDE picks', async () => {
  const server = fakeServer((args) => {
    if (args.projectPath) throw { tool: 'No project at /elsewhere' };
    return 'Opened /elsewhere/A.kt';
  });
  const mcp = client(server);
  const result = await mcp.callTool('open', { filePath: '/elsewhere/A.kt', projectPath: '/elsewhere' }, { anyProject: true });
  assert.equal(textOf(result), 'Opened /elsewhere/A.kt');
  assert.deepEqual(server.seen.toolCalls, [
    { filePath: '/elsewhere/A.kt', projectPath: '/elsewhere' },
    { filePath: '/elsewhere/A.kt' },
  ]);
});

test('when the IDE moves to another address the client connects there', async () => {
  const server = fakeServer(() => 'ok');
  let address = 'http://127.0.0.1:64342/stream';
  const mcp = client(server, () => address);
  await mcp.callTool('t', {});
  address = 'http://127.0.0.1:64343/stream'; // a new link file: the IDE restarted on another port
  await mcp.callTool('t', {});
  assert.equal(server.seen.initialize, 2);
  assert.equal(server.seen.urls.at(-1), 'http://127.0.0.1:64343/stream');
});

test('textOf joins a result\'s text and survives an empty result', () => {
  assert.equal(textOf({ content: [{ text: 'a' }, { type: 'image' }, { text: 'b' }] }), 'ab');
  assert.equal(textOf(null), '');
  assert.equal(textOf({}), '');
});
