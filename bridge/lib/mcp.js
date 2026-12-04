'use strict';
// A small client of the IDE's MCP server (streamable HTTP), with its own session. No dependency on VS Code.

/**
 * @param {{ url: () => string, version: string, fetch?: typeof fetch }} options
 *   url: where the IDE's MCP server is now (asked before every call: the IDE can restart on another port)
 */
function mcpClient({ url, version, fetch: fetchImpl = fetch }) {
  let session = null;
  let connectedTo = null;
  let rpcId = 0;

  async function post(target, payload, timeoutMs = 10000) {
    const headers = { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' };
    if (session) headers['Mcp-Session-Id'] = session;
    const res = await fetchImpl(target, { method: 'POST', headers, body: JSON.stringify(payload), signal: AbortSignal.timeout(timeoutMs) });
    if (!res.ok) throw new Error(`MCP server answered HTTP ${res.status}`);
    session = res.headers.get('mcp-session-id') || session;
    const body = await res.text();
    const data = body.split(/\r?\n/).filter((l) => l.startsWith('data:')).map((l) => l.slice(5).trim());
    const raw = data.length ? data[data.length - 1] : body.trim();
    return raw ? JSON.parse(raw) : null;
  }

  async function rpc(target, method, params, timeoutMs) {
    const res = await post(target, { jsonrpc: '2.0', id: ++rpcId, method, params: params || {} }, timeoutMs);
    if (res && res.error) throw new Error(res.error.message || JSON.stringify(res.error));
    return res && res.result;
  }

  async function connect(target) {
    session = null;
    connectedTo = target;
    await rpc(target, 'initialize', {
      protocolVersion: '2025-06-18',
      capabilities: {},
      clientInfo: { name: 'vscode-embed-bridge', version },
    });
    await post(target, { jsonrpc: '2.0', method: 'notifications/initialized' });
  }

  /**
   * Calls a tool. When the connection fails (session expired, IDE restarted) it reconnects once and tries again. A
   * tool that answers with an error is not a connection problem: no reconnect.
   *
   * anyProject: for tools that are fine in whichever project the IDE picks (opening a file). If the call fails with
   * args.projectPath (the VS Code folder isn't an open IDE project), it's tried once more without it. Never set it for
   * calls that must reach this window's own project (its events, its panel).
   *
   * @param {string} name
   * @param {Record<string, unknown>} args
   * @param {{ timeoutMs?: number, anyProject?: boolean }} [options]
   */
  async function callTool(name, args, { timeoutMs, anyProject = false } = {}) {
    const target = url();
    if (target !== connectedTo) session = null; // the IDE moved
    const call = async (a) => {
      const result = await rpc(target, 'tools/call', { name, arguments: a }, timeoutMs);
      if (result && result.isError) {
        const error = new Error((result.content || []).map((c) => c.text).join(' ') || 'tool failed');
        error.fromTool = true;
        throw error;
      }
      return result;
    };
    const elsewhere = async (error) => {
      if (!anyProject || !args.projectPath) throw error;
      const { projectPath, ...rest } = args;
      return call(rest);
    };
    if (!session) await connect(target);
    try {
      return await call(args);
    } catch (first) {
      if (first.fromTool) return elsewhere(first);
      await connect(target);
      try {
        return await call(args);
      } catch (second) {
        return elsewhere(second);
      }
    }
  }

  return { connect, rpc, callTool };
}

/** The text of a tool result. */
const textOf = (result) => ((result && result.content) || []).map((c) => c.text || '').join('');

module.exports = { mcpClient, textOf };
