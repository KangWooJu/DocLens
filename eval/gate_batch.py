"""Run a Phase 6 gate stage one run at a time: answer, grade, then seal (confirm) or keep (dev).

Usage: python3 eval/gate_batch.py <stage> <questions.jsonl> --split split-seed.txt --cases B,Bp --repetitions 1
           --seed S --judge "<judge.py options>" [--confirm-run-ids ids.txt] [--ids ...] [other run_case.py options]

Stages (design §3.4): pilot (dev and confirm questions; confirm runs sealed in sealed/gate/pilot-confirm),
strawman (dev questions only), gate-confirm (confirm questions only, once; sealed in sealed/gate/confirm).
A run id ending in -rerun<n> is a rerun of an invalid run and is sealed below rerun-<n>/.

Usage limit (subscription limit, 429, rate limit): no run is recorded and the batch exits 75. An answer run that hit it
is removed from active/ and runs again on resume; a run whose Judge hit it stays ungraded in active/ and is graded on
resume. Run the same command again once the limit resets.

Output routing (design §3.7): for a confirm run, run_case and judge output, scores and answers stay in the run's
sealed folder; this process prints and logs only the run id and the exit codes.
"""

import argparse
import json
import random
import re
import shlex
import shutil
import subprocess
import sys
from pathlib import Path

import seal
from run_case import GATE_ROOT, USAGE_LIMIT, USAGE_LIMIT_EXIT, child_env
from run_batch import load_questions, run_case_args

HERE = Path(__file__).resolve().parent
RUN_CASE = HERE / "run_case.py"
JUDGE = HERE / "judge.py"
# In harness/<run_id> while the run's answer is kept and its grading waits for the usage limit to reset
JUDGE_PENDING = "JUDGE-PENDING"
LIMIT_NOTICE = re.compile(r"hit your (?:\w+ )*limit|usage limit reached|API Error: 429", re.IGNORECASE)

STAGES = {
    # stage: (question halves allowed, sealed stage folder for confirm runs, dev folder)
    "pilot": ({"dev", "confirm"}, "gate/pilot-confirm", "gate/pilot-dev"),
    "strawman": ({"dev"}, None, "gate/strawman"),
    "gate-confirm": ({"confirm"}, "gate/confirm", None),
}


def halves(split_path):
    split = json.loads(Path(split_path).read_text())
    return set(split["confirm"]), set(split["dev"])


def plan(questions, cases, repetitions, seed):
    order = [
        {"run_id": f"{q['question_id']}-c{case}-r{rep}", "question_id": q["question_id"], "case": case, "repetition": rep}
        for q in questions
        for case in cases
        for rep in range(1, repetitions + 1)
    ]
    random.Random(seed).shuffle(order)
    return order


def check_stage(stage, order, questions, confirm_families, gate_root, confirm_run_ids=None):
    """Raises SystemExit when the stage may not run these runs (once-only and list guards)"""
    allowed, sealed_stage, _ = STAGES[stage]
    for entry in order:
        family = questions[entry["question_id"]]["family_id"]
        half = "confirm" if family in confirm_families else "dev"
        if half not in allowed:
            sys.exit(f"{entry['run_id']}: {half} question in stage {stage}; refused")
    if stage == "gate-confirm":
        if confirm_run_ids is None:
            sys.exit("gate-confirm needs --confirm-run-ids, the run id list frozen in freeze-gate.md")
        listed = set(confirm_run_ids)
        unlisted = [entry["run_id"] for entry in order if seal.RERUN_ID.sub("", entry["run_id"]) not in listed]
        if unlisted:
            sys.exit(f"run ids not in the frozen confirm list: {', '.join(unlisted[:5])}; refused")
        for entry in order:
            # A closed folder takes no more runs: the stage index blocks first runs, rerun-<n> index blocks rerun n
            index = seal.sealed_path(Path(gate_root) / "sealed", sealed_stage, entry["run_id"]).parent / seal.INDEX
            if index.exists():
                sys.exit(f"{index} exists: {entry['run_id']} belongs to a closed folder; refused")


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


def stop_on_limit(entry, log, text):
    log(f"{entry['run_id']} {text}; batch stopped (exit {USAGE_LIMIT_EXIT}), run the same command again after the reset")
    raise SystemExit(USAGE_LIMIT_EXIT)


def run_one(entry, question, half, stage, args, gate_root, log):
    active = gate_root / "active"
    run_dir = active / entry["run_id"]
    _, sealed_stage, dev_stage = STAGES[stage]
    confirm = half == "confirm"
    target = (
        seal.sealed_path(gate_root / "sealed", sealed_stage, entry["run_id"])
        if confirm
        else gate_root / "dev" / dev_stage / entry["run_id"]
    )
    if target.exists():
        log(f"{entry['run_id']} skipped, done")
        return
    harness = gate_root / "harness" / entry["run_id"]
    pending = harness / JUDGE_PENDING
    if run_dir.exists() and not pending.exists():
        sys.exit(f"{run_dir} is left from an interrupted run; move it away first")
    if pending.exists():
        # Answer kept from the batch that stopped on a usage limit while grading; only the grading runs again
        answer_code = int(pending.read_text())
    else:
        others = [path.name for path in active.iterdir() if path.is_dir() and not path.name.startswith(".")] if active.exists() else []
        if others:
            sys.exit(f"another run is active ({others[0]}); runs go one at a time")
        harness.mkdir(parents=True, exist_ok=True)
        cmd = [sys.executable, str(RUN_CASE), *run_case_args(question, entry, active, args.passthrough)]
        with open(harness / "run_case.out", "w") as out, open(harness / "run_case.err", "w") as err:
            answer_code = subprocess.run(cmd, stdout=out, stderr=err).returncode
        if run_dir.exists() and answer_limited(run_dir):
            # Not a measurement: nothing is recorded, moved or sealed, and the run runs again on resume
            shutil.rmtree(run_dir)
            shutil.rmtree(harness)
            stop_on_limit(entry, log, "answer hit a usage limit; run removed from active/")
    judge_code = None
    if answer_code == 0:
        cmd = [sys.executable, str(JUDGE), str(active), "--runs", entry["run_id"], *shlex.split(args.judge)]
        with open(harness / "judge.out", "a") as out, open(harness / "judge.err", "a") as err:
            judge_code = subprocess.run(cmd, stdout=out, stderr=err).returncode
        if judge_code == USAGE_LIMIT_EXIT:
            pending.write_text(str(answer_code))
            stop_on_limit(entry, log, "Judge hit a usage limit; run left ungraded in active/")
    pending.unlink(missing_ok=True)
    if run_dir.exists():
        # Harness output goes with the run, so a confirm run's scores never stay outside its seal
        shutil.move(str(harness), str(run_dir / "harness"))
        if confirm:
            seal.seal(run_dir, gate_root / "sealed", sealed_stage)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(run_dir), str(target))
    line = f"{entry['run_id']} run_case exit {answer_code}, judge exit {judge_code}"
    summary = target / "harness" / "run_case.out"
    if not confirm and summary.exists():
        # Dev runs print as usual: the run summary line of run_case.py
        line += " " + " ".join(summary.read_text().splitlines()[:1])
    log(line)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("stage", choices=STAGES)
    parser.add_argument("questions", type=Path)
    parser.add_argument("--split", type=Path, required=True, help="split-seed.txt")
    parser.add_argument("--ids", help="comma separated question ids, all questions of the stage's half when left out")
    parser.add_argument("--cases", default="B,Bp")
    parser.add_argument("--repetitions", type=int, default=1)
    parser.add_argument("--seed", type=int, required=True)
    parser.add_argument("--judge", required=True, help="judge.py options: --questions --rubrics --policy ...")
    parser.add_argument("--confirm-run-ids", type=Path, help="frozen confirm run id list, one per line")
    parser.add_argument("--rerun", type=int, help="rerun number: run ids get -rerun<n>")
    parser.add_argument("--gate-root", type=Path, default=GATE_ROOT)
    args, passthrough = parser.parse_known_args(argv)
    args.ids = [part.strip() for part in args.ids.split(",")] if args.ids else []
    args.cases = [part.strip() for part in args.cases.split(",")]
    args.passthrough = passthrough
    return args


def main(argv=None):
    args = parse_args(argv)
    confirm_families, dev_families = halves(args.split)
    questions = {q["question_id"]: q for q in load_questions(args.questions, args.ids)}
    allowed = STAGES[args.stage][0]
    if not args.ids:
        questions = {
            qid: q
            for qid, q in questions.items()
            if ("confirm" if q["family_id"] in confirm_families else "dev") in allowed
        }
    order = plan(list(questions.values()), args.cases, args.repetitions, args.seed)
    if args.rerun:
        for entry in order:
            entry["run_id"] += f"-rerun{args.rerun}"
    listed = args.confirm_run_ids.read_text().split() if args.confirm_run_ids else None
    check_stage(args.stage, order, questions, confirm_families, args.gate_root, listed)
    child_env()
    gate_root = seal.ensure_root(args.gate_root)
    log_path = gate_root / f"{args.stage}.log"

    def log(text):
        print(text, flush=True)
        with open(log_path, "a") as file:
            file.write(text + "\n")

    for entry in order:
        question = questions[entry["question_id"]]
        half = "confirm" if question["family_id"] in confirm_families else "dev"
        run_one(entry, question, half, args.stage, args, gate_root, log)


if __name__ == "__main__":
    main()
