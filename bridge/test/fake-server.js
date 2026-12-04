'use strict';

/**
 * A stand-in for the IDE's MCP server. `onTool(args, callNumber)` answers each tools/call: return text for a result,
 * throw `{ tool: 'message' }` for a tool error, `{ http: 500 }` for a broken connection.
 */
function fakeServer(onTool) {
  const seen = { initialize: 0, toolCalls: [], urls: [], sessions: [] };
  let sessions = 0;
  const reply = (status, body, headers = {}) => ({
    ok: status >= 200 && status < 300,
    status,
    headers: { get: (name) => headers[name.toLowerCase()] || null },
    text: async () => body,
  });
  const fetch = async (url, init) => {
    const message = JSON.parse(init.body);
    seen.urls.push(url);
    if (message.method === 'initialize') {
      seen.initialize++;
      return reply(200, JSON.stringify({ jsonrpc: '2.0', id: message.id, result: {} }), { 'mcp-session-id': `s${++sessions}` });
    }
    if (message.method === 'notifications/initialized') return reply(202, '');
    seen.sessions.push(init.headers['Mcp-Session-Id']);
    seen.toolCalls.push(message.params.arguments);
    try {
      const text = await onTool(message.params.arguments, seen.toolCalls.length);
      // the IDE answers as an event stream
      const result = { jsonrpc: '2.0', id: message.id, result: { content: [{ type: 'text', text }] } };
      return reply(200, `event: message\ndata: ${JSON.stringify(result)}\n\n`);
    } catch (e) {
      if (e.http) return reply(e.http, '');
      const result = { jsonrpc: '2.0', id: message.id, result: { isError: true, content: [{ type: 'text', text: e.tool }] } };
      return reply(200, JSON.stringify(result));
    }
  };
  return { fetch, seen };
}

module.exports = { fakeServer };
