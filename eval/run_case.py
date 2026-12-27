"""Prepare one isolated evaluation run, call claude -p and write the run record.

Case 1: /web-research, WebSearch and WebFetch only
Case 2: Case 1 plus the PreToolUse call cap hook
Case 3: /spring-research with the DocLens MCP server (the P3-6 frozen skill)
Case 4: Case 3 with the current skill, which may check unconfirmed claims on official web pages (1 search, 2 fetches)
Case B: Phase 6 gate arm B, the product skill with tag-source-only web, hybrid search on the 4.1.2 Pack, 6 calls
Case Bp: Phase 6 gate arm B', B plus the version pair rules, Packs 3.5.16, 4.0.9 and 4.1.2, 8 calls

Cases B and Bp get one hook for DocLens and web caps and the WebFetch URL allowlist (no WebSearch), and a
fixed MCP server environment: hybrid search, the model dir, telemetry off, updates off (no S3 or channel).

Every case gets the same Stop hook that blocks a progress-note ending once (--no-final-answer-guard turns it off).

See eval/README.md for the one-time config dir setup.
"""

import argparse
import contextlib
import hashlib
import json
import os
import re
import secrets
import shlex
import signal
import subprocess
import sys
import threading
import time
from datetime import UTC, datetime
from pathlib import Path

from summarize import summarize

REPO = Path(__file__).resolve().parents[1]
HOOK = REPO / "eval" / "hooks" / "cap_web_calls.py"
GUARD = REPO / "eval" / "hooks" / "final_answer_guard.py"
DEFAULT_RUNS_ROOT = Path("/private/tmp/doclens-eval/runs")

# Isolated Claude Code config dir with its own login, CLAUDE_CONFIG_DIR overrides it
DEFAULT_CONFIG_DIR = Path("~/doclens-ops/eval/claude-config")

# Subscription usage limit, 429 or rate limit: no measurement, the gate batch stops and the run runs again on resume
USAGE_LIMIT = re.compile(
    r"hit your (?:\w+ )*limit|usage limit|spend limit|out of (?:extra )?usage|usage credits|credit balance (?:is )?too low"
    r"|rate[ _-]?limit|too many requests|API Error: 429|\b429\b",
    re.IGNORECASE,
)
USAGE_LIMIT_EXIT = 75
LIMIT_NOTICE = re.compile(r"hit your (?:\w+ )*limit|usage limit reached|API Error: 429", re.IGNORECASE)

# Project file the skills read the Spring Boot version from
BUILD_FILE = 'plugins {{\n    id("org.springframework.boot") version "{version}"\n}}\n'

# Starters the question says the project already has, managed by the Spring Boot BOM
DEPENDENCIES_BUILD_FILE = """plugins {{
    java
    id("org.springframework.boot") version "{version}"
}}

dependencies {{
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
{dependencies}}}
"""


def build_file(version, dependencies):
    if not dependencies:
        return BUILD_FILE.format(version=version)
    lines = "".join(f'    implementation("org.springframework.boot:{name}")\n' for name in dependencies)
    return DEPENDENCIES_BUILD_FILE.format(version=version, dependencies=lines)

# Read, Glob and Grep only for the version lookup in the run's project; reads outside it are not allowed
CASES = {
    "1": {
        "method": "web-research",
        "skill": "web-research",
        "skill_dir": REPO / "eval" / "skills" / "web-research",
        "tools": ["WebSearch", "WebFetch", "Skill", "Read", "Glob", "Grep"],
        "allowed": ["WebSearch", "WebFetch", "Skill"],
        "mcp_servers": [],
    },
    "2": {
        "method": "web-research-capped",
        "skill": "web-research",
        "skill_dir": REPO / "eval" / "skills" / "web-research",
        "tools": ["WebSearch", "WebFetch", "Skill", "Read", "Glob", "Grep"],
        "allowed": ["WebSearch", "WebFetch", "Skill"],
        "mcp_servers": [],
    },
    "3": {
        "method": "doclens-mcp",
        "skill": "spring-research",
        "skill_dir": REPO / "eval" / "skills" / "spring-research-p36",
        "tools": ["Skill", "Read", "Glob", "Grep"],
        "allowed": ["Skill", "mcp__doclens"],
        "mcp_servers": ["doclens"],
    },
    "4": {
        "method": "doclens-mcp-gap-web",
        "skill": "research",
        "skill_dir": REPO / "plugin" / "skills" / "research",
        "tools": ["Skill", "Read", "Glob", "Grep", "WebSearch", "WebFetch"],
        "allowed": [
            "Skill",
            "mcp__doclens",
            "WebSearch",
            "WebFetch(domain:raw.githubusercontent.com)",
            "WebFetch(domain:github.com)",
            "WebFetch(domain:docs.spring.io)",
        ],
        "mcp_servers": ["doclens"],
    },
}

# Phase 6 gate arms (design §3.2 and §3.8): Packs, DocLens caps (calls, estimated tokens)
ARMS = {
    "B": {
        "method": "doclens-arm-b",
        "skill_dir": REPO / "eval" / "skills" / "research-b",
        "packs": "spring-boot-4.1.2",
        "caps": (6, 24000),
    },
    "Bp": {
        "method": "doclens-arm-b-prime",
        "skill_dir": REPO / "eval" / "skills" / "research-bp",
        "packs": "spring-boot-3.5.16,spring-boot-4.0.9,spring-boot-4.1.2",
        "caps": (8, 32000),
    },
}
for arm, spec in ARMS.items():
    CASES[arm] = spec | {
        "skill": "research",
        "tools": ["Skill", "Read", "Glob", "Grep", "WebFetch"],
        "allowed": [
            "Skill",
            "mcp__doclens",
            "WebFetch(domain:raw.githubusercontent.com)",
            "WebFetch(domain:github.com)",
        ],
        "mcp_servers": ["doclens"],
    }

# Web call caps the cap hook enforces; Case 2 takes them from the command line
GAP_WEB_CAPS = {"4": (1, 2), "B": (0, 2), "Bp": (0, 2)}

# Server settings passed through to the MCP server; names and paths only, the key stays in ~/.aws
MCP_ENV = ["DOCLENS_S3_BUCKET", "DOCLENS_S3_REGION", "DOCLENS_S3_PROFILE", "DOCLENS_PACKS", "DOCLENS_CACHE"]

# Gate runs root and sealed folder (design §3.7); arm runs may not read the sealed folder, /private/tmp or home
GATE_ROOT = Path("/Users/Shared/doclens-eval")
SEALED_ROOT = GATE_ROOT / "sealed"

FETCH_PREFIXES = [
    "raw.githubusercontent.com/spring-projects/spring-boot/v{version}/",
    "github.com/spring-projects/spring-boot/blob/v{version}/",
]


def fetch_prefixes(case, args):
    """WebFetch URL prefixes of a gate arm run: B the 4.1.2 tag, Bp both tags of the question's version pair"""
    versions = ["4.1.2"] if case == "B" else list(dict.fromkeys(args.version_pair))
    return [prefix.format(version=version) for version in versions for prefix in FETCH_PREFIXES]


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def check_run_dir(run_dir):
    run_dir = run_dir.resolve()
    if run_dir.is_relative_to(Path.home().resolve()):
        sys.exit(f"run dir {run_dir} is under the home directory; its AGENTS.md or CLAUDE.md would load")
    for parent in run_dir.parents:
        for name in ("CLAUDE.md", "AGENTS.md", "CLAUDE.local.md"):
            if (parent / name).exists():
                sys.exit(f"{parent / name} would load as project instructions; choose another runs root")
    if run_dir.exists():
        sys.exit(f"run dir {run_dir} already exists; every run needs a fresh one")
    return run_dir


def settings(case, args, out):
    # Home holds the private questions, rubrics and credentials
    config = {"permissions": {"deny": ["Read(~/**)"]}}
    if case in ARMS:
        # Absolute paths start with // in permission rules; Read rules also cover Grep and Glob
        config["permissions"]["deny"] += [
            f"Read(/{SEALED_ROOT}/**)",
            "Read(//private/tmp/**)",
            "Read(//tmp/**)",
            f"Read(/{out}/**)",
        ]
        hook = out.parent / "project" / ".claude" / "hooks" / HOOK.name
        calls, tokens = CASES[case]["caps"]
        command = " ".join(
            [
                f"DOCLENS_EVAL_CAP_DIR={shlex.quote(str(out / 'hook-state'))}",
                "DOCLENS_EVAL_MAX_SEARCHES=0",
                f"DOCLENS_EVAL_MAX_FETCHES={GAP_WEB_CAPS[case][1]}",
                f"DOCLENS_EVAL_FETCH_PREFIXES={shlex.quote(','.join(fetch_prefixes(case, args)))}",
                f"DOCLENS_EVAL_MAX_DOCLENS_CALLS={calls}",
                f"DOCLENS_EVAL_MAX_DOCLENS_TOKENS={tokens}",
                "python3",
                shlex.quote(str(hook)),
            ]
        )
        config["hooks"] = {
            "PreToolUse": [
                {"matcher": "WebSearch|WebFetch|mcp__doclens__.*", "hooks": [{"type": "command", "command": command}]}
            ],
            "PostToolUse": [{"matcher": "mcp__doclens__.*", "hooks": [{"type": "command", "command": command}]}],
        }
    if case in ("2", "4"):
        searches, fetches = GAP_WEB_CAPS.get(case, (args.max_searches, args.max_fetches))
        hook = out.parent / "project" / ".claude" / "hooks" / HOOK.name
        command = " ".join(
            [
                f"DOCLENS_EVAL_CAP_DIR={shlex.quote(str(out / 'hook-state'))}",
                f"DOCLENS_EVAL_MAX_SEARCHES={searches}",
                f"DOCLENS_EVAL_MAX_FETCHES={fetches}",
                "python3",
                shlex.quote(str(hook)),
            ]
        )
        config.setdefault("hooks", {})["PreToolUse"] = [
            {"matcher": "WebSearch|WebFetch", "hooks": [{"type": "command", "command": command}]}
        ]
    if args.final_answer_guard:
        guard = out.parent / "project" / ".claude" / "hooks" / GUARD.name
        command = " ".join(
            [
                f"DOCLENS_EVAL_GUARD_DIR={shlex.quote(str(out / 'guard-state'))}",
                f"DOCLENS_EVAL_GUARD_MIN_CHARS={args.guard_min_chars}",
                f"DOCLENS_EVAL_GUARD_MAX_BLOCKS={args.guard_max_blocks}",
                "python3",
                shlex.quote(str(guard)),
            ]
        )
        config.setdefault("hooks", {})["Stop"] = [{"hooks": [{"type": "command", "command": command}]}]
    return config


def caps(args):
    """Web call caps the run's hook enforces, None for cases without the hook"""
    if args.case not in ("2", "4", *ARMS):
        return None
    searches, fetches = GAP_WEB_CAPS.get(args.case, (args.max_searches, args.max_fetches))
    if args.case in ARMS:
        calls, tokens = CASES[args.case]["caps"]
        return {"WebSearch": searches, "WebFetch": fetches, "DocLensCalls": calls, "DocLensTokens": tokens}
    return {"WebSearch": searches, "WebFetch": fetches}


def hook_state(out):
    """Counts and URLs the cap hook wrote for the run's session, None when it never ran"""
    states = [json.loads(path.read_text()) for path in sorted((out / "hook-state").glob("*.json"))]
    if not states:
        return None
    return states[0] if len(states) == 1 else {"sessions": states}


def guard_state(out):
    """Counts the final answer guard wrote for the run's session, None when it never ran"""
    states = [json.loads(path.read_text()) for path in sorted((out / "guard-state").glob("*.json"))]
    if not states:
        return None
    state = states[-1] if len(states) == 1 else {"sessions": states}
    errors = out / "guard-state" / "errors.log"
    if errors.exists():
        state["error_log"] = errors.read_text().strip()
    return state


def mcp_config(args):
    if args.case in ARMS:
        # Fixed for the gate arms: no update source, so only the installed Packs in the cache count
        env = {
            "DOCLENS_CACHE": args.doclens_cache,
            "DOCLENS_PACKS": CASES[args.case]["packs"],
            "DOCLENS_SEARCH_MODE": "hybrid",
            "DOCLENS_MODEL_DIR": args.doclens_model_dir,
            "ORT_DISABLE_TELEMETRY": "1",
        }
        return {"mcpServers": {"doclens": {"type": "stdio", "command": "java", "args": ["-jar", args.jar], "env": env}}}
    env = {name: getattr(args, name.lower()) for name in MCP_ENV if getattr(args, name.lower())}
    return {"mcpServers": {"doclens": {"type": "stdio", "command": "java", "args": ["-jar", args.jar], "env": env}}}


def prepare(case, args, run_dir):
    """Files of the run as {path: text}, written only for a real run"""
    project = run_dir / "project"
    out = run_dir / "out"
    spec = CASES[case]
    files = {
        project / ".claude" / "skills" / spec["skill"] / "SKILL.md": (spec["skill_dir"] / "SKILL.md").read_text(),
        project / ".claude" / "settings.json": json.dumps(settings(case, args, out), indent=2) + "\n",
    }
    # No build file for questions that leave the version out on purpose
    if args.boot_version != "none":
        files[project / "build.gradle.kts"] = build_file(args.boot_version, args.dependency)
    if case in ("2", "4", *ARMS):
        files[project / ".claude" / "hooks" / HOOK.name] = HOOK.read_text()
    if args.final_answer_guard:
        files[project / ".claude" / "hooks" / GUARD.name] = GUARD.read_text()
    if spec["mcp_servers"]:
        files[out / "mcp.json"] = json.dumps(mcp_config(args), indent=2) + "\n"
    return files


def command(case, args, run_dir):
    spec = CASES[case]
    cmd = [
        args.claude,
        "-p",
        f"/{spec['skill']} {args.question}",
        "--model",
        args.model,
        "--setting-sources",
        "project",
        "--strict-mcp-config",
        "--output-format",
        "stream-json",
        "--verbose",
        "--permission-mode",
        "dontAsk",
        "--no-session-persistence",
        "--tools",
        ",".join(spec["tools"]),
        "--allowedTools",
        ",".join(spec["allowed"]),
    ]
    if spec["mcp_servers"]:
        cmd += ["--mcp-config", str(run_dir / "out" / "mcp.json")]
    if args.max_budget_usd:
        cmd += ["--max-budget-usd", args.max_budget_usd]
    return cmd


def child_env():
    config_dir = Path(os.environ.get("CLAUDE_CONFIG_DIR") or DEFAULT_CONFIG_DIR).expanduser()
    if config_dir.resolve() == (Path.home() / ".claude").resolve():
        sys.exit("CLAUDE_CONFIG_DIR points at ~/.claude; the run would load the user's global setup")
    if not config_dir.is_dir():
        sys.exit(f"config dir {config_dir} does not exist; set up the isolated config dir first (eval/README.md)")
    if os.environ.get("ANTHROPIC_API_KEY"):
        sys.exit("ANTHROPIC_API_KEY is set and would take precedence over the subscription login; unset it")
    return {
        **os.environ,
        "CLAUDE_CONFIG_DIR": str(config_dir),
        "CLAUDE_CODE_DISABLE_AUTO_MEMORY": "1",
        # The CLI version is frozen for the gate (design §3.5)
        "DISABLE_AUTOUPDATER": "1",
    }


def copy_lines(source, stream, times, started):
    """Each stdout line unchanged into stream, its receive time in ms since process start into times"""
    for number, line in enumerate(iter(source.readline, b""), start=1):
        t_ms = round((time.monotonic() - started) * 1000)
        stream.write(line)
        stream.flush()
        times.write(json.dumps({"line": number, "t_ms": t_ms}) + "\n")
        times.flush()


def run(cmd, cwd, env, out, timeout):
    """Wall time, timeout flag and exit code; the whole process group is killed on timeout"""
    started = time.monotonic()
    with (
        open(out / "stream.jsonl", "wb") as stream,
        open(out / "stream-times.jsonl", "w") as times,
        open(out / "stderr.txt", "w") as stderr,
    ):
        process = subprocess.Popen(
            cmd,
            cwd=cwd,
            env=env,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=stderr,
            start_new_session=True,
        )
        reader = threading.Thread(target=copy_lines, args=(process.stdout, stream, times, started))
        reader.start()
        try:
            code = process.wait(timeout)
            timed_out = False
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGTERM)
            try:
                code = process.wait(10)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                code = process.wait()
            timed_out = True
        # A leftover process of the group can hold stdout open after claude exits
        reader.join(30)
        if reader.is_alive():
            with contextlib.suppress(ProcessLookupError):
                os.killpg(process.pid, signal.SIGKILL)
            reader.join()
        process.stdout.close()
    return round((time.monotonic() - started) * 1000), timed_out, code


def answer_limited(run_dir):
    """True when the answer run failed on a usage limit, 429 or rate limit (result text, stderr or a short answer)"""
    out = run_dir / "out"
    record = json.loads((out / "record.json").read_text()) if (out / "record.json").exists() else {}
    if record.get("status") == "success":
        # Only the CLI's own limit notice returned as the answer: short, no link, never in a real answer
        answer = (out / "answer.md").read_text() if (out / "answer.md").exists() else ""
        return len(answer) < 400 and "http" not in answer and bool(LIMIT_NOTICE.search(answer))
    texts = [record.get("error_text") or ""]
    if (out / "stderr.txt").exists():
        texts.append((out / "stderr.txt").read_text(errors="replace"))
    return any(USAGE_LIMIT.search(text) for text in texts)


def write_record(run_dir):
    """out/record.json from out/run.json and the saved stream; never calls claude, so a failed recording can be redone"""
    out = Path(run_dir) / "out"
    base = json.loads((out / "run.json").read_text())
    summary = summarize(out / "stream.jsonl", CASES[base["case"]])
    if summary["recording_errors"]:
        raise ValueError(f"recording failed, the stream is kept: {'; '.join(summary['recording_errors'][:3])}")
    if base["timed_out"]:
        summary["status"] = "timeout"
    elif summary["status"] == "instrumentation_error":
        summary["status_detail"] = f"claude exit code {base['exit_code']}"
    record = {
        **base,
        **summary,
        "final_answer_guard": guard_state(out) if base["configuration"]["final_answer_guard"] else None,
        "hook_state": hook_state(out) if base["case"] in ARMS else None,
    }
    (out / "record.json").write_text(json.dumps(record, indent=2, ensure_ascii=False) + "\n")
    return record


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--case", choices=CASES, required=True)
    parser.add_argument("--question", required=True)
    parser.add_argument("--question-id")
    parser.add_argument("--repetition", type=int, default=1)
    parser.add_argument("--retry-of")
    parser.add_argument("--run-id")
    parser.add_argument("--runs-root", type=Path, help=f"default {DEFAULT_RUNS_ROOT}, for Cases B and Bp {GATE_ROOT}/active")
    parser.add_argument("--model", default="claude-sonnet-5-5")
    parser.add_argument("--timeout", type=int, default=600, help="wall time limit in seconds")
    parser.add_argument("--max-budget-usd", help="optional --max-budget-usd for claude (estimate based)")
    parser.add_argument(
        "--dependency",
        action="append",
        default=[],
        help="starter artifact id the project already has, repeatable",
    )
    parser.add_argument(
        "--boot-version",
        default="4.1.2",
        help="version in the run's build.gradle.kts, none for no build file",
    )
    parser.add_argument("--max-searches", type=int, default=3, help="Case 2 WebSearch cap")
    parser.add_argument("--max-fetches", type=int, default=3, help="Case 2 WebFetch cap")
    parser.add_argument(
        "--no-final-answer-guard",
        dest="final_answer_guard",
        action="store_false",
        help="no Stop hook against progress-note endings (runs before issue #132 had none)",
    )
    parser.add_argument(
        "--guard-min-chars",
        type=int,
        default=400,
        help="final messages shorter than this with no link count as progress notes",
    )
    parser.add_argument("--guard-max-blocks", type=int, default=1, help="guard blocks allowed per run")
    parser.add_argument("--jar", default=os.environ.get("DOCLENS_MCP_JAR"), help="Case 3 MCP server jar")
    for name in MCP_ENV:
        parser.add_argument(f"--{name.lower().replace('_', '-')}", default=os.environ.get(name))
    parser.add_argument("--doclens-model-dir", default=os.environ.get("DOCLENS_MODEL_DIR"), help="Case B and Bp")
    parser.add_argument(
        "--version-pair",
        help="from,to of the question's version pair; Case Bp fetches only below these two tags",
    )
    parser.add_argument("--claude", default="claude")
    parser.add_argument("--dry-run", action="store_true", help="print the command and files, call nothing")
    args = parser.parse_args(argv)
    if args.dependency and args.boot_version == "none":
        parser.error("--dependency needs a build file; drop --boot-version none")
    args.version_pair = [part.strip() for part in args.version_pair.split(",")] if args.version_pair else []
    if args.case in ARMS:
        if not (args.doclens_cache and args.doclens_model_dir):
            parser.error(f"Case {args.case} needs --doclens-cache and --doclens-model-dir (absolute paths)")
        if args.case == "Bp" and len(args.version_pair) != 2:
            parser.error("Case Bp needs --version-pair from,to")
        # The arms deny reads of /private/tmp, so their runs live below the gate root
        args.runs_root = args.runs_root or GATE_ROOT / "active"
        if not args.runs_root.resolve().is_relative_to(GATE_ROOT.resolve()) or SEALED_ROOT in args.runs_root.parents:
            parser.error(f"Case {args.case} runs below {GATE_ROOT}, outside {SEALED_ROOT}")
    args.runs_root = args.runs_root or DEFAULT_RUNS_ROOT
    if CASES[args.case]["mcp_servers"]:
        if not args.jar:
            parser.error(f"Case {args.case} needs --jar or DOCLENS_MCP_JAR")
        args.jar = str(Path(args.jar).expanduser().resolve())
        if not args.dry_run and not Path(args.jar).is_file():
            parser.error(f"jar {args.jar} not found")
    return args


def main(argv=None):
    args = parse_args(argv)
    run_id = args.run_id or f"case{args.case}-{datetime.now(UTC):%Y%m%dT%H%M%SZ}-{secrets.token_hex(2)}"
    run_dir = check_run_dir(args.runs_root / run_id)
    files = prepare(args.case, args, run_dir)
    cmd = command(args.case, args, run_dir)

    if args.dry_run:
        for path, text in files.items():
            print(f"== {path}\n{text}")
        print(f"== cwd {run_dir / 'project'}")
        print(f"== CLAUDE_CONFIG_DIR {os.environ.get('CLAUDE_CONFIG_DIR') or DEFAULT_CONFIG_DIR}")
        print(shlex.join(cmd))
        return

    env = child_env()
    for path, text in files.items():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
    out = run_dir / "out"
    out.mkdir(parents=True, exist_ok=True)
    version = subprocess.run([args.claude, "--version"], env=env, capture_output=True, text=True, timeout=60)
    started_at = datetime.now(UTC).isoformat()
    wall_ms, timed_out, code = run(cmd, run_dir / "project", env, out, args.timeout)

    spec = CASES[args.case]
    configuration = {
        "model": args.model,
        "claude_version": version.stdout.strip() or None,
        "command": cmd,
        "cwd": str(run_dir / "project"),
        "skill": spec["skill"],
        "skill_sha256": sha256(spec["skill_dir"] / "SKILL.md"),
        "boot_version": args.boot_version,
        "dependencies": args.dependency,
        "caps": caps(args),
        "hook_sha256": sha256(HOOK) if args.case in ("2", "4", *ARMS) else None,
        "fetch_prefixes": fetch_prefixes(args.case, args) if args.case in ARMS else None,
        "version_pair": args.version_pair or None,
        "disable_autoupdater": env.get("DISABLE_AUTOUPDATER"),
        "final_answer_guard": {
            "min_chars": args.guard_min_chars,
            "max_blocks": args.guard_max_blocks,
            "sha256": sha256(GUARD),
        }
        if args.final_answer_guard
        else None,
        "mcp": mcp_config(args) if spec["mcp_servers"] else None,
        "jar_sha256": sha256(args.jar) if spec["mcp_servers"] else None,
        "timeout_s": args.timeout,
        "config_dir": env["CLAUDE_CONFIG_DIR"],
    }
    base = {
        "run_id": run_id,
        "question_id": args.question_id,
        "case": args.case,
        "method": spec["method"],
        "repetition": args.repetition,
        "retry_of": args.retry_of,
        "synthetic": False,
        "question": args.question,
        "configuration": configuration,
        "started_at": started_at,
        "wall_ms": wall_ms,
        "timed_out": timed_out,
        "exit_code": code,
        "paths": {
            "run_dir": str(run_dir),
            "stream": str(out / "stream.jsonl"),
            "stream_times": str(out / "stream-times.jsonl"),
            "stderr": str(out / "stderr.txt"),
        },
    }
    # Written before the stream is read: the answer is not asked for again when only the recording fails
    (out / "run.json").write_text(json.dumps(base, indent=2, ensure_ascii=False) + "\n")
    record = write_record(run_dir)
    keys = ("run_id", "status", "wall_ms", "total_cost_usd_estimate", "unknown_events")
    print(json.dumps({key: record[key] for key in keys}))
    print(out / "record.json")


if __name__ == "__main__":
    main()
