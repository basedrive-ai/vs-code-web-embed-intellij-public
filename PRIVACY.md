# Privacy policy for Claude Code GUI: VS Code Embed

*Basedrive Technologies. Effective 3 December 2026.*

Claude Code GUI: VS Code Embed is an IntelliJ plugin that shows VS Code web, running on your own computer, inside an IntelliJ tool
window.

**What the plugin collects: nothing.** It has no telemetry, analytics, crash reporting, accounts or advertising, and
it sends no data to Basedrive Technologies or anyone else.

**What it does on your computer:**

- It starts VS Code web (`code serve-web`) from your Visual Studio Code installation, listening only on `127.0.0.1`.
  The random access token it creates is kept in `~/.vscode-embed/token`, readable only by your user account.
- It installs a small bridge extension into VS Code web. The bridge talks only to IntelliJ's MCP server on
  `127.0.0.1`, to open files in IntelliJ and to pass along the file and lines you have selected there.
- The tool window loads only pages from your own computer (plus the frames VS Code uses for extension panels, which
  come from Microsoft's `vscode-cdn.net`). Other pages are blocked and offered to your system browser instead.
- Logs stay on your computer: `~/.vscode-embed/serve-web.log`, `~/.vscode-embed/bridge-install.log` and IntelliJ's
  own log.

**Other software.** Claude Code, Visual Studio Code / VS Code Server and IntelliJ IDEA are made by Anthropic, Microsoft
and JetBrains. What they collect or send is governed by their own settings and privacy policies, not this one.
VS Code web may download its server and extensions from Microsoft; Claude Code talks to Anthropic as it does in
desktop VS Code.

**Questions:** basedrivetechnologies@gmail.com
