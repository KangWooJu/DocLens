"""Run questions x cases x repetitions through run_case.py in a seeded random order, one at a time.

Usage: python3 eval/run_batch.py <questions.jsonl> --ids T01,T05 --cases 1,2,3 --repetitions 3 --seed 7
           --runs-root /private/tmp/doclens-eval/p3-1 [--jar ...] [other run_case.py options]

Options it does not know are passed to every run_case.py call unchanged (Case 3 MCP options, --timeout, caps).
The same command resumes an interrupted batch. A run with a record is skipped, unless it failed on the environment
(usage limit, API error, MCP connection): then it runs again. A finished run without a record gets its record from the
saved stream, without calling claude.
"""

import argparse
import json
import random
import subprocess
import sys
from datetime import UTC, datetime
from pathlib import Path

from run_case import answer_limited, child_env, sha256, write_record
from validity import classify

RUN_CASE = Path(__file__).resolve().with_name("run_case.py")

# validity.py reasons that come from the environment, not from the answer or the harness
ENVIRONMENT_FAILURES = ("api_error", "mcp_not_connected", "mcp_closed")


def load_questions(path, ids):
    questions = {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if line.strip():
            question = json.loads(line)
            questions[question["question_id"]] = question
    if not ids:
        return list(questions.values())
    missing = [question_id for question_id in ids if question_id not in questions]
    if missing:
        sys.exit(f"question ids not in {path}: {', '.join(missing)}")
    return [questions[question_id] for question_id in ids]


def plan(questions, cases, repetitions, seed):
    """Shuffled (question, case, repetition) list; the same arguments give the same order"""
    order = [
        {
            "run_id": f"{question['question_id']}-c{case}-r{repetition}",
            "question_id": question["question_id"],
            "case": case,
            "repetition": repetition,
        }
        for question in questions
        for case in cases
        for repetition in range(1, repetitions + 1)
    ]
    random.Random(seed).shuffle(order)
    return order


def run_case_args(question, entry, runs_root, passthrough):
    args = [
        "--case",
        entry["case"],
        "--question",
        question["user_input"],
        "--question-id",
        question["question_id"],
        "--repetition",
        str(entry["repetition"]),
        "--run-id",
        entry["run_id"],
        "--runs-root",
        str(runs_root),
        # No build file for questions that leave the version out on purpose
        "--boot-version",
        question.get("project_version") or "none",
    ]
    for name in question.get("project_dependencies") or []:
        args += ["--dependency", name]
    pair = question.get("version_pair")
    if pair:
        args += ["--version-pair", f"{pair['from']},{pair['to']}"]
    return args + passthrough


def command_output(cmd, env=None):
    """stdout and stderr of a local command, or None when it is not there (for example sysctl on Linux)"""
    try:
        done = subprocess.run(cmd, capture_output=True, text=True, timeout=60, env=env)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return (done.stdout + done.stderr).strip() or None


def environment(args, env):
    return {
        "captured_at": datetime.now(UTC).isoformat(),
        "machine": command_output(["sysctl", "machdep.cpu.brand_string", "hw.memsize", "hw.ncpu"]),
        "macos": command_output(["sw_vers", "-productVersion"]),
        "java": command_output(["java", "-version"]),
        "claude": command_output([args.claude, "--version"], env),
        "model": args.model,
        "jar": args.jar,
        "jar_sha256": sha256(args.jar) if args.jar and {"3", "4", "B", "Bp"} & set(args.cases) else None,
    }


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("questions", type=Path, help="questions JSONL with question_id and user_input")
    parser.add_argument("--ids", help="comma separated question ids, all questions when left out")
    parser.add_argument("--cases", default="1,2,3")
    parser.add_argument("--repetitions", type=int, default=1)
    parser.add_argument("--seed", type=int, required=True)
    parser.add_argument("--runs-root", type=Path, required=True)
    parser.add_argument("--model", default="claude-sonnet-5-5")
    parser.add_argument("--jar", help="Case 3 and 4 MCP server jar, passed to run_case.py")
    parser.add_argument("--claude", default="claude")
    args, passthrough = parser.parse_known_args(argv)
    args.ids = [part.strip() for part in args.ids.split(",")] if args.ids else []
    args.cases = [part.strip() for part in args.cases.split(",")]
    if not set(args.cases) <= {"1", "2", "3", "4", "B", "Bp"}:
        parser.error("--cases takes 1, 2, 3, 4, B and Bp")
    if {"3", "4", "B", "Bp"} & set(args.cases) and not args.jar:
        parser.error("Cases 3, 4, B and Bp need --jar")
    if args.jar:
        args.jar = str(Path(args.jar).expanduser().resolve())
        passthrough += ["--jar", args.jar]
    args.passthrough = passthrough + ["--model", args.model, "--claude", args.claude]
    return args


def log(runs_root, text):
    print(text, flush=True)
    with open(runs_root / "batch.log", "a") as file:
        file.write(text + "\n")


def environment_failure(run_dir):
    """Why a recorded run says nothing about the method and may run again, or None"""
    if answer_limited(run_dir):
        return "usage_limit"
    reasons = classify(json.loads((run_dir / "out" / "record.json").read_text()))["reasons"]
    return next((reason for reason in reasons if reason in ENVIRONMENT_FAILURES), None)


def log_unknown(runs_root, prefix, shapes):
    for difference, seen in (shapes or {}).items():
        log(runs_root, f"{prefix} skipped {seen['count']}x, first on line {seen['first_line']}: {difference}")


def main(argv=None):
    args = parse_args(argv)
    questions = {q["question_id"]: q for q in load_questions(args.questions, args.ids)}
    order = plan(list(questions.values()), args.cases, args.repetitions, args.seed)
    # Stops here when the config dir is missing or ANTHROPIC_API_KEY is set
    env = child_env()
    args.runs_root.mkdir(parents=True, exist_ok=True)
    batch_path = args.runs_root / "batch.json"
    batch = {
        "seed": args.seed,
        "questions": str(args.questions),
        "questions_sha256": sha256(args.questions),
        "ids": list(questions),
        "cases": args.cases,
        "repetitions": args.repetitions,
        "passthrough": args.passthrough,
        "order": order,
        "environment": environment(args, env),
        "resumed": [],
    }
    if batch_path.exists():
        previous = json.loads(batch_path.read_text())
        if any(previous[key] != batch[key] for key in ("order", "questions_sha256", "passthrough")):
            sys.exit(f"{batch_path} has another order, dataset or run options; use a new runs root")
        previous["resumed"].append(batch["environment"])
        batch = previous
    batch_path.write_text(json.dumps(batch, indent=2, ensure_ascii=False) + "\n")

    for index, entry in enumerate(order, start=1):
        prefix = f"[{index}/{len(order)}] {entry['run_id']}"
        run_dir = args.runs_root / entry["run_id"]
        if (run_dir / "out" / "record.json").exists():
            failure = environment_failure(run_dir)
            if not failure:
                log(args.runs_root, f"{prefix} skipped, record exists")
                continue
            # One level deeper than a run, so judge.py, retrieval.py and analyze.py do not read it
            aside = args.runs_root / ".environment-failures" / f"{entry['run_id']}-{datetime.now(UTC):%Y%m%dT%H%M%SZ}"
            aside.parent.mkdir(exist_ok=True)
            run_dir.rename(aside)
            log(args.runs_root, f"{prefix} {failure}, moved to {aside.relative_to(args.runs_root)} and runs again")
        elif (run_dir / "out" / "run.json").exists():
            try:
                record = write_record(run_dir)
            except Exception as error:  # the next runs do not depend on this one
                log(args.runs_root, f"{prefix} no record, the answer is kept: {error!r}")
                continue
            log(args.runs_root, f"{prefix} {record['status']} record rebuilt from the saved stream")
            log_unknown(args.runs_root, prefix, record["unknown_events"])
            continue
        elif run_dir.exists():
            # Interrupted before its record; kept for inspection, run_case.py needs a fresh dir
            aside = run_dir.with_name(f"{entry['run_id']}.incomplete-{datetime.now(UTC):%Y%m%dT%H%M%SZ}")
            run_dir.rename(aside)
            log(args.runs_root, f"{prefix} moved incomplete dir to {aside.name}")
        cmd = [
            sys.executable,
            str(RUN_CASE),
            *run_case_args(questions[entry["question_id"]], entry, args.runs_root, args.passthrough),
        ]
        done = subprocess.run(cmd, capture_output=True, text=True)
        if done.returncode != 0:
            log(args.runs_root, f"{prefix} run_case exit {done.returncode}: {done.stderr.strip()[-300:]}")
            continue
        try:
            summary = json.loads(done.stdout.splitlines()[0])
        except (IndexError, ValueError):
            # --dry-run prints files and the command instead of a summary
            log(args.runs_root, f"{prefix} no run summary; run_case printed {len(done.stdout)} chars")
            continue
        log(
            args.runs_root,
            f"{prefix} {summary['status']} wall_ms={summary['wall_ms']} "
            f"cost_estimate={summary['total_cost_usd_estimate']}",
        )
        log_unknown(args.runs_root, prefix, summary.get("unknown_events"))


if __name__ == "__main__":
    main()
