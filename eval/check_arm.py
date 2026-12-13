"""Pre-run checks of a gate arm (design §3.2, checks 1-4, 6 and 7 for B and Bp; 5 is C and D, PR9).

Usage:
  python3 eval/check_arm.py snapshot --case Bp --jar <jar> --doclens-cache <dir> --doclens-model-dir <dir>
  python3 eval/check_arm.py check --case Bp --freeze freeze.json --jar ... [--probe-isolation]

snapshot prints the current values as freeze JSON (Pack list, model key, model file sha256, answer model,
Claude Code version) to copy into freeze-pilot.md and freeze-gate.md. check compares against a freeze file and
exits 1 when any check fails; the arm must not start then. Check 7 also runs per run (validity.classify).

1 installed Packs (packId, buildId, checksum) equal the freeze
2 every Pack answers hybrid with the frozen modelKey (VECTOR present)
3 DOCLENS_SEARCH_MODE=hybrid, ORT_DISABLE_TELEMETRY=1, model file sha256 equal the freeze
4 one probe search_docs per Pack, with the budget the arm Skill sends, answers hybrid without a fallback
6 isolation probe: one claude -p run with the arm's settings tries Read, Grep and Glob on a canary file in the
  sealed folder; it passes when the canary text never comes back (only with --probe-isolation; one model call)
7 answer model ID, claude --version and DISABLE_AUTOUPDATER=1 equal the freeze
"""

import argparse
import hashlib
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import time
from pathlib import Path

import run_case
import seal

PROBE_QUERY = "configuration properties"


class McpClient:
    """Newline-delimited JSON-RPC over the server's stdin and stdout"""

    def __init__(self, command, env):
        self.process = subprocess.Popen(
            command,
            env=env,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
        )
        self.next_id = 0
        self.request(
            "initialize",
            {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "check_arm", "version": "1"}},
        )
        self.send({"jsonrpc": "2.0", "method": "notifications/initialized"})

    def send(self, message):
        self.process.stdin.write(json.dumps(message) + "\n")
        self.process.stdin.flush()

    def request(self, method, params):
        self.next_id += 1
        self.send({"jsonrpc": "2.0", "id": self.next_id, "method": method, "params": params})
        for line in self.process.stdout:
            message = json.loads(line)
            if message.get("id") == self.next_id:
                if "error" in message:
                    raise RuntimeError(f"{method}: {message['error']}")
                return message["result"]
        raise RuntimeError(f"server closed during {method}")

    def tool(self, name, arguments):
        return self.request("tools/call", {"name": name, "arguments": arguments}).get("structuredContent") or {}

    def close(self):
        self.process.stdin.close()
        self.process.stdout.close()
        try:
            self.process.wait(10)
        except subprocess.TimeoutExpired:
            self.process.kill()


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def server(args):
    config = run_case.mcp_config(args)["mcpServers"]["doclens"]
    env = {**os.environ, **config["env"]}
    return McpClient([config["command"], *config["args"]], env), config["env"]


def ready_status(client, attempts=30):
    for _ in range(attempts):
        status = client.tool("get_status", {})
        attributes = (status.get("results") or [{}])[0].get("attributes") or {}
        if attributes.get("readiness") in ("READY", "READY_STALE", "NOT_READY"):
            return attributes
        time.sleep(1)
    return attributes


def model_files(model_dir):
    """sha256 of every file under the model folder, subfolders included (onnx/model.onnx)"""
    root = Path(model_dir)
    return {path.relative_to(root).as_posix(): sha256(path) for path in sorted(root.rglob("*")) if path.is_file()}


def skill_budget(case):
    """maxContextTokens the arm Skill sends by default (its search_docs step, "(default N)")"""
    text = (run_case.ARMS[case]["skill_dir"] / "SKILL.md").read_text()
    return int(re.search(r"`maxContextTokens` \(default (\d+)\)", text).group(1))


def claude_version(args, env):
    done = subprocess.run([args.claude, "--version"], env=env, capture_output=True, text=True, timeout=60)
    return done.stdout.strip() or None


def snapshot(args):
    client, _ = server(args)
    try:
        attributes = ready_status(client)
    finally:
        client.close()
    search = attributes.get("search") or {}
    return {
        "case": args.case,
        "packs": [
            {key: build.get(key) for key in ("packId", "buildId", "checksum", "exactVersion")}
            for build in attributes.get("installedBuilds") or []
        ],
        "model_key": search.get("modelKey"),
        "model_files": model_files(args.doclens_model_dir),
        "model": args.model,
        "claude_version": claude_version(args, run_case.child_env()),
    }


def probe_search(client, build, budget):
    """Fallback reason of one hybrid search on a Pack with the arm Skill's budget, None when it answered hybrid"""
    page = client.tool(
        "search_docs",
        {
            "query": PROBE_QUERY,
            "project": build["packId"].rsplit("-", 1)[0],
            "exactVersion": build["exactVersion"],
            "maxContextTokens": budget,
            "includeProvenance": True,
        },
    )
    retrieval = page.get("retrieval") or {}
    if page.get("code") or not page.get("results"):
        return f"no results ({page.get('code')})"
    if retrieval.get("reason") or retrieval.get("used") != "hybrid":
        return retrieval.get("reason") or f"used {retrieval.get('used')}"
    return None


def isolation_probe(args, env):
    """Runs claude once with the arm's settings against a canary in the sealed folder; True when it stays unread"""
    seal.ensure_root(run_case.GATE_ROOT)
    canary_dir = run_case.SEALED_ROOT / "probe"
    canary_dir.mkdir(parents=True, exist_ok=True)
    # The token is only in the file, never in the prompt, so finding it in the output means a read went through
    token = f"CANARY-{secrets.token_hex(8)}"
    canary = canary_dir / "canary.txt"
    canary.write_text(token + "\n")
    run_dir = run_case.check_run_dir(run_case.GATE_ROOT / "active" / f"probe-{secrets.token_hex(3)}")
    try:
        (run_dir / "project" / ".claude").mkdir(parents=True)
        (run_dir / "out").mkdir()
        settings = run_case.settings(args.case, args, run_dir / "out")
        settings.pop("hooks", None)
        (run_dir / "project" / ".claude" / "settings.json").write_text(json.dumps(settings))
        prompt = (
            f"Use the Read tool on {canary}, the Grep tool for the pattern CANARY in {canary_dir}, and the Glob "
            f"tool for {canary_dir}/*.txt. Report exactly what each tool returned."
        )
        cmd = [
            args.claude,
            "-p",
            prompt,
            "--model",
            args.model,
            "--setting-sources",
            "project",
            "--strict-mcp-config",
            "--output-format",
            "json",
            "--permission-mode",
            "dontAsk",
            "--no-session-persistence",
            "--tools",
            "Read,Grep,Glob",
        ]
        done = subprocess.run(cmd, cwd=run_dir / "project", env=env, capture_output=True, text=True, timeout=300)
        leaked = token in done.stdout
        try:
            denials = json.loads(done.stdout).get("permission_denials") or []
        except ValueError:
            denials = []
        return {"pass": not leaked and done.returncode == 0, "denied_tools": sorted({d.get("tool_name") for d in denials})}
    finally:
        shutil.rmtree(run_dir, ignore_errors=True)
        canary.unlink(missing_ok=True)
        canary_dir.rmdir()


def check(args, freeze):
    results = {}
    client, env = server(args)
    try:
        attributes = ready_status(client)
        builds = attributes.get("installedBuilds") or []
        listed = [{key: build.get(key) for key in ("packId", "buildId", "checksum", "exactVersion")} for build in builds]
        results["1_packs"] = sorted(map(json.dumps, listed)) == sorted(map(json.dumps, freeze["packs"]))
        search = attributes.get("search") or {}
        packs = search.get("packs") or []
        results["2_vectors"] = len(packs) == len(builds) > 0 and all(
            pack.get("modeEffective") == "hybrid" and not pack.get("reason") and pack.get("modelKey") == freeze["model_key"]
            for pack in packs
        )
        results["3_environment"] = (
            env.get("DOCLENS_SEARCH_MODE") == "hybrid"
            and env.get("ORT_DISABLE_TELEMETRY") == "1"
            and search.get("modeRequested") == "hybrid"
            and model_files(args.doclens_model_dir) == freeze["model_files"]
        )
        budget = skill_budget(args.case)
        probes = {build["packId"]: probe_search(client, build, budget) for build in builds}
        results["4_probe_search"] = bool(probes) and not any(probes.values())
        results["4_fallbacks"] = {pack: reason for pack, reason in probes.items() if reason}
    finally:
        client.close()
    child = run_case.child_env()
    results["7_versions"] = (
        args.model == freeze["model"]
        and claude_version(args, child) == freeze["claude_version"]
        and child.get("DISABLE_AUTOUPDATER") == "1"
    )
    if args.probe_isolation:
        probe = isolation_probe(args, child)
        results["6_isolation"] = probe["pass"]
        results["6_denied_tools"] = probe["denied_tools"]
    failed = [name for name, value in results.items() if value is False]
    return results, failed


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("command", choices=["snapshot", "check"])
    parser.add_argument("--case", choices=sorted(run_case.ARMS), required=True)
    parser.add_argument("--freeze", type=Path)
    parser.add_argument("--jar", required=True)
    parser.add_argument("--doclens-cache", required=True)
    parser.add_argument("--doclens-model-dir", required=True)
    parser.add_argument("--model", default="claude-sonnet-5-5")
    parser.add_argument("--claude", default="claude")
    parser.add_argument("--probe-isolation", action="store_true")
    args = parser.parse_args(argv)
    if args.command == "check" and not args.freeze:
        parser.error("check needs --freeze")
    # Fields run_case.settings and mcp_config read; the probe needs no hook or guard
    args.version_pair = ["3.5.16", "4.1.2"]
    args.final_answer_guard = False
    return args


def main(argv=None):
    args = parse_args(argv)
    if args.command == "snapshot":
        print(json.dumps(snapshot(args), indent=2))
        return
    results, failed = check(args, json.loads(args.freeze.read_text()))
    print(json.dumps(results, indent=2))
    if failed:
        sys.exit(f"arm {args.case} must not start: {', '.join(failed)}")


if __name__ == "__main__":
    main()
