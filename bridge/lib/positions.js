'use strict';
// Paths, lines and selections, as the IDE's tools want them. No dependency on VS Code: selections and positions are
// read through the fields VS Code's own objects have (isEmpty, active, start, end; line, character).
const fs = require('fs');

/**
 * A folder's path as the IDE writes project paths. The same on macOS and Linux; on Windows VS Code's fsPath is
 * c:\dir\sub, the IDE's C:/dir/sub.
 */
function projectPath(fsPath, platform = process.platform) {
  return platform === 'win32' ? fsPath.replace(/\\/g, '/').replace(/^[a-z]:/, (drive) => drive.toUpperCase()) : fsPath;
}

/** 1-based line for a Claude Code file location ({startLine} | {searchText} | {heading}); 0 = no particular line. */
function lineFor(filePath, location) {
  if (!location) return 0;
  if (location.startLine) return location.startLine;
  if (location.searchText === undefined && !location.heading) return 0;
  let text;
  try {
    text = fs.readFileSync(filePath, 'utf8');
  } catch {
    return 0;
  }
  const lineAt = (index) => (index < 0 ? 0 : text.slice(0, index).split('\n').length);
  if (location.searchText !== undefined) {
    const lf = String(location.searchText).replace(/\r\n/g, '\n');
    const i = text.indexOf(lf);
    return lineAt(i >= 0 ? i : text.indexOf(lf.replace(/\n/g, '\r\n')));
  }
  const wanted = String(location.heading).trim().toLowerCase();
  const lines = text.split(/\r?\n/);
  const n = lines.findIndex((l) => /^#{1,6}\s/.test(l) && l.replace(/^#{1,6}\s+/, '').trim().toLowerCase() === wanted);
  return n >= 0 ? n + 1 : 0;
}

/**
 * Tool arguments for a VS Code selection: a range (as Claude Code selects one: from the start line down to column 0
 * of the line after the last) becomes line..endLine; a caret becomes line:column.
 */
function positionOf(sel) {
  if (sel.isEmpty) {
    const p = sel.active;
    return { line: p.line + 1, column: p.character + 1 }; // a link to a file without a line: its top, as in VS Code
  }
  const { start, end } = sel;
  const last = end.character === 0 && end.line > start.line ? end.line : end.line + 1; // 1-based last line
  return last > start.line + 1
    ? { line: start.line + 1, column: 1, endLine: last }
    : { line: start.line + 1, column: start.character + 1 };
}

/** `path#L3-6`, `path#L3` or `path`, for the log. */
const describe = (m) =>
  m.startLine > 0 ? `${m.path}#L${m.startLine}${m.endLine > m.startLine ? `-${m.endLine}` : ''}` : m.path;

module.exports = { projectPath, lineFor, positionOf, describe };
