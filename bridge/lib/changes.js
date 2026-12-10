'use strict';
// Files that changed on disk, handed on a few at a time: a save is one file, a build is thousands. No dependency on
// VS Code.

/**
 * Collects paths and passes them to `send` in batches: the first change waits `delayMs` for the ones that come with
 * it, and nothing is sent while a `send` is still under way. More than `maxPaths` at once are not listed: `send` gets
 * an empty list, which means "many files, look at all of them", and the next batch waits `manyDelayMs`.
 *
 * @param {{ send: (paths: string[]) => Promise<unknown>, delayMs?: number, maxPaths?: number, manyDelayMs?: number,
 *           setTimer?: (fn: () => void, ms: number) => unknown }} options
 */
function changeBatcher({ send, delayMs = 100, maxPaths = 200, manyDelayMs = 1000, setTimer = setTimeout }) {
  const pending = new Set();
  let many = false;    // more than maxPaths since the last send
  let busy = false;    // a timer is running or a send is under way
  let nextDelay = delayMs;

  function schedule() {
    busy = true;
    setTimer(flush, nextDelay);
  }

  async function flush() {
    const paths = many ? [] : [...pending];
    nextDelay = many ? manyDelayMs : delayMs;
    pending.clear();
    many = false;
    try {
      await send(paths);
    } catch {
      // whoever sends reports what went wrong; the next change is sent as usual
    }
    if (pending.size || many) schedule(); else busy = false;
  }

  /** A file or folder was changed, created or deleted. */
  function add(filePath) {
    if (!many) {
      pending.add(filePath);
      if (pending.size > maxPaths) {
        many = true;
        pending.clear();
      }
    }
    if (!busy) schedule();
  }

  return { add };
}

module.exports = { changeBatcher };
