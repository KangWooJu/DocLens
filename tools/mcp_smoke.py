"""Starts the DocLens MCP server over STDIO, waits for the Pack update to end and runs one search when a Pack is ready.

usage:
    python3 tools/mcp_smoke.py [--require-ready] -- <command> [<arg>...]
    python3 tools/mcp_smoke.py [--require-ready] --mcp-json plugin/.mcp.json
The second form starts the server the way Claude Code does: command, args and env from .mcp.json, with
${CLAUDE_PLUGIN_DATA} and ${CLAUDE_PLUGIN_ROOT} taken from the environment and ${user_config.*} from the
defaults in plugin.json next to it.

Prints one JSON line. Exit 1 when the server does not answer, READY is required but not reached, the search fails,
or the server exits non-zero. Standard library only.
"""

import json
import os
import subprocess
import sys
import time
from pathlib import Path

WAITING = ("STARTING", "CHECKING", "DOWNLOADING", "VERIFYING")


def from_mcp_json(path):
    manifest = json.loads((Path(path).parent / ".claude-plugin/plugin.json").read_text(encoding="utf-8"))
    values = {name: os.environ[name] for name in ("CLAUDE_PLUGIN_DATA", "CLAUDE_PLUGIN_ROOT")}
    values |= {f"user_config.{key}": option["default"] for key, option in manifest.get("userConfig", {}).items()}

    def expand(text):
        for name, value in values.items():
            text = text.replace("${" + name + "}", value)
        return text

    server = next(iter(json.load(open(path, encoding="utf-8"))["mcpServers"].values()))
    env = {key: expand(value) for key, value in server.get("env", {}).items()}
    return [expand(server["command"])] + [expand(arg) for arg in server.get("args", [])], env


def main(argv):
    require_ready = "--require-ready" in argv
    if "--mcp-json" in argv:
        command, extra_env = from_mcp_json(argv[argv.index("--mcp-json") + 1])
    else:
        command, extra_env = argv[argv.index("--") + 1:], {}
    started = time.monotonic()
    server = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, env={**os.environ, **extra_env})
    ids = iter(range(1, 1_000_000))

    def call(method, params=None):
        request = {"jsonrpc": "2.0", "id": next(ids), "method": method, "params": params or {}}
        server.stdin.write(json.dumps(request) + "\n")
        server.stdin.flush()
        # notifications such as resources/list_changed carry no id; the answer is the next line with one
        while True:
            line = server.stdout.readline()
            if not line:
                raise SystemExit(f"no answer to {method}; server exit code {server.wait(30)}")
            message = json.loads(line)
            if "id" in message:
                return message

    def tool(name, arguments):
        return call("tools/call", {"name": name, "arguments": arguments})["result"]["structuredContent"]

    call("initialize", {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "smoke", "version": "1"}})
    initialized = time.monotonic() - started
    server.stdin.write(json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n")
    server.stdin.flush()
    for _ in range(3000):
        status = tool("get_status", {})
        if status["readiness"] not in WAITING:
            break
        time.sleep(0.1)
    attributes = status["results"][0]["attributes"]
    result = {
        "initializeSeconds": round(initialized, 2),
        "readySeconds": round(time.monotonic() - started, 2),
        "readiness": status["readiness"],
        "updateStatus": attributes.get("updateStatus"),
        "installedBuilds": len(attributes.get("installedBuilds") or []),
    }
    failed = require_ready and status["readiness"] != "READY"
    if attributes.get("installedBuilds"):
        build = attributes["installedBuilds"][0]
        # includeProvenance always returns retrieval (requested and used mode); without it only a fallback does
        search = tool("search_docs", {"query": "server port", "project": build["packId"].rsplit("-", 1)[0], "exactVersion": build["exactVersion"], "topK": 2, "includeProvenance": True})
        result["search"] = {"status": search["status"], "results": len(search.get("results") or []), "retrieval": search.get("retrieval")}
        failed |= search["status"] != "OK" or not search.get("results")
    server.stdin.close()
    result["exitCode"] = server.wait(60)
    print(json.dumps(result))
    return 1 if failed or result["exitCode"] != 0 else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
