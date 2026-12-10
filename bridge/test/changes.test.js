'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { changeBatcher } = require('../lib/changes');

/** A batcher whose timers run when the test says so, and whose sends finish when the test says so. */
function batcher(options = {}) {
  const timers = [];
  const sent = [];
  const finish = [];
  const changes = changeBatcher({
    send: (paths) => new Promise((resolve, reject) => { sent.push(paths); finish.push({ resolve, reject }); }),
    setTimer: (fn, ms) => { timers.push({ fn, ms }); },
    ...options,
  });
  /** The timer fires; then whatever follows from it has happened. */
  const tick = async () => { timers.shift().fn(); await settle(); };
  const settle = () => new Promise((r) => setImmediate(r));
  return { changes, timers, sent, finish, tick, settle };
}

test('changes that come together are sent together, each file once', async () => {
  const { changes, timers, sent, tick } = batcher();
  changes.add('/p/A.kt');
  changes.add('/p/B.kt');
  changes.add('/p/A.kt'); // saved, and seen by the watcher
  assert.deepEqual(timers.map((t) => t.ms), [100]);
  assert.deepEqual(sent, []);
  await tick();
  assert.deepEqual(sent, [['/p/A.kt', '/p/B.kt']]);
});

test('nothing is sent while a send is under way; what came meanwhile follows it', async () => {
  const { changes, timers, sent, finish, tick, settle } = batcher();
  changes.add('/p/A.kt');
  await tick();
  changes.add('/p/B.kt');
  changes.add('/p/C.kt');
  assert.equal(timers.length, 0);
  finish[0].resolve();
  await settle();
  assert.equal(timers.length, 1);
  await tick();
  assert.deepEqual(sent, [['/p/A.kt'], ['/p/B.kt', '/p/C.kt']]);
  // and after that one, with nothing new, nothing more
  finish[1].resolve();
  await settle();
  assert.equal(timers.length, 0);
});

test('more files than can be listed are sent as "many", and the next batch waits longer', async () => {
  const { changes, timers, sent, finish, tick, settle } = batcher({ maxPaths: 3 });
  for (const name of ['a', 'b', 'c', 'd', 'e']) changes.add(`/p/build/${name}.class`);
  await tick();
  assert.deepEqual(sent, [[]]);
  changes.add('/p/build/f.class');
  finish[0].resolve();
  await settle();
  assert.deepEqual(timers.map((t) => t.ms), [1000]);
  await tick();
  assert.deepEqual(sent, [[], ['/p/build/f.class']]);
  // a short list again: the usual wait
  changes.add('/p/A.kt');
  finish[1].resolve();
  await settle();
  assert.deepEqual(timers.map((t) => t.ms), [100]);
});

test('a send that fails doesn\'t stop the next one', async () => {
  const { changes, sent, finish, tick, settle } = batcher();
  changes.add('/p/A.kt');
  await tick();
  finish[0].reject(new Error('the IDE is closed'));
  await settle();
  changes.add('/p/B.kt');
  await tick();
  assert.deepEqual(sent, [['/p/A.kt'], ['/p/B.kt']]);
});
