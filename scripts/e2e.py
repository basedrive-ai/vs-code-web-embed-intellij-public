#!/usr/bin/env python3
"""End-to-end check of the plugin (Claude Code GUI: VS Code Embed), driven through IntelliJ's MCP server; nothing to click.

Needs the IDE running with the plugin and its MCP server on, the plugin's panel open on the project to test in
(default: the current directory), and the IDE's registry key vscodeembed.dev.tools on (Help | Find Action |
Registry...): the checks that look inside VS Code web use the plugin's development tools. For each case it asks the
IDE to add something to Claude Code, then waits for the bridge's log (VS Code web's "VS Code Embed" output channel)
to confirm it.

    scripts/e2e.py [projectDir]
"""
import glob, hashlib, json, os, sys, time, urllib.request

PROJECT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.getcwd())


def mcp_url():
    """The IDE's MCP server, from the link file the plugin writes for the project (as the bridge finds it)."""
    name = hashlib.sha256(PROJECT.encode()).hexdigest()[:16] + ".json"
    try:
        with open(os.path.join(os.path.expanduser("~/.vscode-embed/ide"), name), encoding="utf-8") as f:
            return json.load(f)["mcpUrl"]
    except (OSError, ValueError, KeyError):
        return "http://127.0.0.1:64342/stream"  # no panel open on the project: the IDE's default


MCP = mcp_url()
LOGS = os.path.expanduser("~/.vscode-server/data/logs")


class Mcp:
    def __init__(self):
        self.session, self.id = None, 0
        self.rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                "clientInfo": {"name": "vscode-embed-e2e", "version": "1"}})
        self.post({"jsonrpc": "2.0", "method": "notifications/initialized"})

    def post(self, payload):
        headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
        if self.session:
            headers["Mcp-Session-Id"] = self.session
        req = urllib.request.Request(MCP, json.dumps(payload).encode(), headers)
        with urllib.request.urlopen(req, timeout=30) as res:
            self.session = res.headers.get("mcp-session-id") or self.session
            body = res.read().decode()
        data = [l[5:].strip() for l in body.splitlines() if l.startswith("data:")]
        raw = data[-1] if data else body.strip()
        return json.loads(raw) if raw else None

    def rpc(self, method, params):
        self.id += 1
        res = self.post({"jsonrpc": "2.0", "id": self.id, "method": method, "params": params})
        if res and res.get("error"):
            raise RuntimeError(res["error"].get("message"))
        return res["result"]

    def tool(self, name, **args):
        result = self.rpc("tools/call", {"name": name, "arguments": {**args, "projectPath": PROJECT}})
        text = " ".join(c.get("text", "") for c in result.get("content", []))
        if result.get("isError"):
            raise RuntimeError(text)
        return text


def bridge_log():
    """The newest log of the bridge's output channel, or None."""
    found = sorted(glob.glob(f"{LOGS}/*/exthost*/**/*VS Code Embed*.log", recursive=True), key=os.path.getmtime)
    return found[-1] if found else None


def wait_for_log(expected, since, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        log = bridge_log()
        if log:
            lines = open(log, encoding="utf-8").read().splitlines()[since.get(log, 0):]
            for line in lines:
                if "couldn't add" in line:
                    return False, line
                if expected in line and "added to Claude Code" in line:
                    return True, line
        time.sleep(0.5)
    return False, "nothing in the bridge log within %ss" % timeout


def log_positions():
    log = bridge_log()
    return {log: len(open(log, encoding="utf-8").read().splitlines())} if log else {}


def main():
    mcp = Mcp()
    files = sorted(f for f in os.listdir(PROJECT) if os.path.isfile(os.path.join(PROJECT, f)) and not f.startswith("."))
    folders = sorted(d for d in os.listdir(PROJECT) if os.path.isdir(os.path.join(PROJECT, d)) and not d.startswith("."))
    if not files:
        sys.exit(f"No files to test with in {PROJECT}")
    f = os.path.join(PROJECT, files[0])
    cases = [
        ("line range", dict(filePath=f, startLine=3, endLine=6), f"{f}#L3-6"),
        ("single line", dict(filePath=f, startLine=2), f"{f}#L2"),
        ("whole file", dict(filePath=f), f),
    ]
    if folders:
        d = os.path.join(PROJECT, folders[0])
        cases.append(("folder", dict(filePath=d), d))
    cases.append(("editor selection", "select", f"{f}#L4-7"))

    if not bridge_log():
        print("note: no bridge log yet (VS Code web not started)")
    failures = 0
    for name, args, expected in cases:
        since = log_positions()
        if args == "select":  # select lines 4-7 in IntelliJ's editor, then add "the current editor"
            mcp.tool("vscodeembed_open_file_at_line", filePath=f, line=4, endLine=7)
            reply = mcp.tool("vscodeembed_add_to_claude_code")
        else:
            reply = mcp.tool("vscodeembed_add_to_claude_code", **args)
        ok, line = wait_for_log(expected, since)
        failures += not ok
        print(f"{'PASS' if ok else 'FAIL'}  {name:17} {reply}\n      {line.strip()}")
        time.sleep(1.5)  # line mentions briefly open the file in VS Code: let each finish
    # IntelliJ's current editor shows in VS Code web (where Claude Code reads it), and follows selection changes
    for name, (line, end) in (("follow selection", (4, 7)), ("follow new selection", (9, 11))):
        mcp.tool("vscodeembed_open_file_at_line", filePath=f, line=line, endLine=end)
        ok, seen = False, None
        deadline = time.time() + 10
        while time.time() < deadline and not ok:
            time.sleep(0.7)
            state = json.loads(mcp.tool("vscodeembed_vscode_command", command="vscodeEmbed.dev.state"))
            seen = state.get("value", state)
            ok = any(e and e["path"] == f and e["selection"] == [line, end] for e in seen.get("visibleEditors", []))
        failures += not ok
        print(f"{'PASS' if ok else 'FAIL'}  {name:17} lines {line}-{end}\n      VS Code web: {json.dumps(seen)[:300]}")
    print("\nall passed" if not failures else f"\n{failures} failed")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
