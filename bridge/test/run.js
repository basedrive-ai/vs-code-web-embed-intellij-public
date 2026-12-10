'use strict';
// Runs the bridge's tests: `node test/run.js` from bridge/ (or `./gradlew bridgeTest`). They cover the parts that
// don't need VS Code (the MCP client, the link file, paths and positions, the layout's rules), and the extension itself against a
// stand-in for VS Code and for the IDE.
require('./ide-link.test');
require('./positions.test');
require('./layout.test');
require('./changes.test');
require('./mcp.test');
require('./extension.test');
