'use strict';
// Where the bridge finds the IDE. For each project with a VS Code Embed panel the plugin writes
// ~/.vscode-embed/ide/<hash of the project path>.json: {mcpUrl, key, ide, project} (IdeLink.kt in the plugin).
//  - mcpUrl: the IDE's MCP server (its port isn't always the default, e.g. with two IDEs running)
//  - key:    what the plugin's internal tool vscodeembed_bridge asks for; new in every IDE run
//  - ide:    the IDE's name, for messages
const crypto = require('crypto');
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = path.join(os.homedir(), '.vscode-embed', 'ide');

/** `<first 16 hex digits of SHA-256(project path)>.json`; IdeLink.fileName in the plugin computes the same. */
function fileName(projectPath) {
  return crypto.createHash('sha256').update(projectPath, 'utf8').digest('hex').slice(0, 16) + '.json';
}

/** The link for a project path (as the IDE writes it), or null: no panel for it, or a file that isn't such a link. */
function read(projectPath, dir = DIR) {
  try {
    const link = JSON.parse(fs.readFileSync(path.join(dir, fileName(projectPath)), 'utf8'));
    return link && typeof link.mcpUrl === 'string' && typeof link.key === 'string' ? link : null;
  } catch {
    return null; // no file (yet), or half-written: the caller asks again
  }
}

module.exports = { DIR, fileName, read };
