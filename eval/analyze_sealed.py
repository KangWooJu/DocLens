"""Aggregates of sealed gate runs, never per-question rows (design §3.7). The only reader of sealed folders.

Usage:
  python3 eval/analyze_sealed.py <stage> --rubrics rubrics.jsonl --freeze freeze.json [--sigma-d 0.30]
      [--gate-report] [--gate-root /Users/Shared/doclens-eval]
  python3 eval/analyze_sealed.py <stage> --rescore --questions q.jsonl --rubrics rubrics.jsonl --policy policy.json
      --freeze freeze.json [--judge-option=--model=...]

<stage> is a folder below sealed/, for example gate/pilot-confirm or gate/confirm. Every run's SEALED.sha256 (and
the stage's SEALED-INDEX.sha256, when written) is checked first; a broken seal stops the analysis.

Output (stdout, JSON): per arm the run count, invalid runs by reason before and after reruns, search fallbacks by
reason, hook denials and other agent-caused counts, and cost; for gate/confirm the §3.5 gate statistics, decision
and A/A metrics; with --gate-report also the pilot-confirm descriptive statistics (B' before the fix, B).
--rescore grades the stored answers again into a new sealed folder <stage>-rescore-<n> and prints its aggregates.
"""

import argparse
import hashlib
import json
import shutil
import statistics
import subprocess
import sys
from collections import Counter
from pathlib import Path

import gate
import seal
from run_case import GATE_ROOT
from validity import classify

JUDGE = Path(__file__).resolve().with_name("judge.py")


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def check_seals(stage_dir):
    runs = seal.sealed_runs(stage_dir)
    broken = [run.name for run in runs if not seal.verify(run)]
    if broken:
        sys.exit(f"{len(broken)} sealed runs fail their SEALED.sha256; analysis stopped")
    if seal.check_indexes(stage_dir):
        sys.exit("a SEALED-INDEX.sha256 does not match its sealed runs; analysis stopped")
    return runs


def load_run(run_dir, freeze):
    out = run_dir / "out"
    record_path = out / "record.json"
    if not record_path.exists():
        return None
    record = json.loads(record_path.read_text())
    judges = [json.loads((out / f"judge-{n}.json").read_text()) for n in (1, 2) if (out / f"judge-{n}.json").exists()]
    graded = [judge for judge in judges if judge["status"] in ("ok", "no_answer")]
    validity = classify(record, freeze)
    return {
        "run_id": record["run_id"],
        "base_id": seal.RERUN_ID.sub("", record["run_id"]),
        "rerun": bool(seal.RERUN_ID.search(record["run_id"])),
        "question_id": record["question_id"],
        "case": record["case"],
        "repetition": record["repetition"],
        "valid": validity["valid"] and bool(graded),
        "reasons": validity["reasons"] if graded else [*validity["reasons"], "not_graded"],
        "agent": validity["agent"],
        "fallbacks": record.get("fallbacks") or {},
        "m": statistics.fmean(judge["required_score"] for judge in graded) if graded else None,
        # Per run the median over passes, as analyze.py does; any version mixing then counts
        "v": float(statistics.median(judge.get("version_mixing_count") or 0 for judge in graded) > 0) if graded else None,
        "judge_scores": [judge.get("required_score") for judge in graded],
        "cost": (record.get("total_cost_usd_estimate") or 0)
        + sum(judge.get("cost_usd_estimate") or 0 for judge in judges),
    }


def final_runs(runs):
    """One run per base id: the original when valid, else its latest rerun"""
    chosen = {}
    for run in sorted(runs, key=lambda r: (r["base_id"], r["rerun"], r["run_id"])):
        current = chosen.get(run["base_id"])
        if current is None or not current["valid"]:
            chosen[run["base_id"]] = run
    return list(chosen.values())


def arm_counts(runs):
    finals = final_runs(runs)
    first = [run for run in runs if not run["rerun"]]
    return {
        "runs": len(first),
        "reruns": len(runs) - len(first),
        "invalid_before_rerun": sum(1 for run in first if not run["valid"]),
        "invalid_after_rerun": sum(1 for run in finals if not run["valid"]),
        "invalid_share_after_rerun": sum(1 for run in finals if not run["valid"]) / len(finals) if finals else None,
        "invalid_reasons": dict(Counter(reason for run in runs for reason in run["reasons"])),
        "fallbacks": dict(sum((Counter(run["fallbacks"]) for run in runs), Counter())),
        "hook_denials": sum(run["agent"]["hook_denials"] for run in runs),
        "tool_errors": sum(run["agent"]["tool_errors"] for run in runs),
        "web_fetch_errors": sum(run["agent"]["web_fetch_errors"] for run in runs),
        "timeouts": sum(1 for run in runs if run["agent"]["timeout"]),
        "cost_usd_estimate": round(sum(run["cost"] for run in runs), 4),
    }


def item_values(runs, key, minimum_valid):
    """question id -> mean of key over valid final runs, None when fewer than minimum_valid"""
    reps = {}
    for run in final_runs(runs):
        reps.setdefault(run["question_id"], []).append(run[key] if run["valid"] else None)
    return {question_id: gate.item_mean(values, minimum_valid) for question_id, values in reps.items()}


def repetition_values(runs, repetition):
    return {
        run["question_id"]: (run["m"] if run["valid"] else None)
        for run in final_runs(runs)
        if run["repetition"] == repetition
    }


def descriptive(groups, m_values):
    group_m = gate.group_means(groups, {k: v for k, v in m_values.items() if v is not None})
    headroom = {k: 1 - v for k, v in m_values.items() if v is not None}
    mo = gate.group_means(groups, headroom, lambda item: item["metadata_only"])
    non_mo = gate.group_means(groups, headroom, lambda item: not item["metadata_only"])
    return {
        "groups": len(group_m),
        "mean_m": statistics.fmean(group_m.values()) if group_m else None,
        "h_MO": statistics.fmean(mo.values()) if mo else None,
        "h_nonMO": statistics.fmean(non_mo.values()) if non_mo else None,
    }


def analyze(stage, gate_root, rubrics, freeze, sigma_d=None, gate_report=False):
    stage_dir = Path(gate_root) / "sealed" / stage
    runs = [run for run in (load_run(path, freeze) for path in check_seals(stage_dir)) if run]
    groups = gate.load_groups(rubrics)
    by_arm = {}
    for run in runs:
        by_arm.setdefault(run["case"], []).append(run)
    result = {
        "stage": stage,
        "sealed_runs": len(runs),
        "arms": {arm: arm_counts(arm_runs) for arm, arm_runs in sorted(by_arm.items())},
    }
    # A rescore folder reports like its source stage
    base_stage = stage.split("-rescore-")[0]
    confirm = base_stage.endswith("confirm") and not base_stage.endswith("pilot-confirm")
    if confirm and "Bp" in by_arm:
        if sigma_d is None:
            sys.exit("gate statistics need --sigma-d from freeze-gate.md")
        bprime = by_arm["Bp"]
        aa = gate.aa_metrics(
            repetition_values(bprime, 1),
            repetition_values(bprime, 2),
            groups,
            pass_pairs=[tuple(run["judge_scores"]) for run in final_runs(bprime) if len(run["judge_scores"]) == 2],
        )
        sigma = gate.sigma_d(sigma_d, aa["s_AA"] if aa["s_AA"] and aa["s_AA"] > sigma_d else None)
        stats = gate.gate_statistics(
            groups,
            item_values(bprime, "m", minimum_valid=2),
            item_values(bprime, "v", minimum_valid=2),
            sigma,
            bca_seed=freeze.get("bca_seed"),
        )
        shares = {arm: counts["invalid_share_after_rerun"] for arm, counts in result["arms"].items()}
        result |= {"gate": stats, "decision": gate.decide(stats, aa=aa, invalid_shares=shares), "aa": aa}
    if gate_report:
        pilot = [run for run in (load_run(p, freeze) for p in check_seals(Path(gate_root) / "sealed" / "gate" / "pilot-confirm")) if run]
        result["pilot_confirm"] = {
            arm: descriptive(groups, item_values([run for run in pilot if run["case"] == arm], "m", minimum_valid=1))
            for arm in sorted({run["case"] for run in pilot})
        }
    return result


def copy_answers(source, target):
    """Writable copy of a sealed run without its judge files, seal list and harness output"""
    for path in sorted(source.rglob("*")):
        relative = path.relative_to(source)
        skip = path.name in (seal.SEALED_LIST,) or path.name.startswith(("judge-", "tiebreak-")) or relative.parts[0] == "harness"
        if path.is_file() and not skip:
            (target / relative).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, target / relative)


def rescore(stage, gate_root, questions, rubrics, policy, judge_options):
    """Grades the stage's stored answers again into sealed/<stage>-rescore-<n>; the source seal is only read"""
    sealed_root = Path(gate_root) / "sealed"
    source = sealed_root / stage
    runs = check_seals(source)
    source_index = source / seal.INDEX
    before = {run: (run / seal.SEALED_LIST).read_text() for run in runs}
    number = 1
    while (sealed_root / f"{stage}-rescore-{number}").exists():
        number += 1
    target = sealed_root / f"{stage}-rescore-{number}"
    for run in runs:
        copy_answers(run, target / run.relative_to(source))
    log = target / "rescore-judge"
    options = ["--questions", str(questions), "--rubrics", str(rubrics), "--policy", str(policy), *judge_options]
    # judge.py reads <runs-root>/*/out/record.json, so a rerun folder is graded as its own root
    roots = sorted({path.parents[1].parent for path in target.rglob("out/record.json")})
    codes = []
    for root in roots:
        # Judge output (scores) stays in the new sealed folder
        with open(f"{log}.out", "a") as out, open(f"{log}.err", "a") as err:
            codes.append(subprocess.run([sys.executable, str(JUDGE), str(root), *options], stdout=out, stderr=err).returncode)
        shutil.rmtree(root / ".judge-work", ignore_errors=True)
    for run in runs:
        copy = target / run.relative_to(source)
        (copy / seal.SEALED_LIST).write_text(seal.file_list(copy))
        seal.read_only(copy)
    (target / "RESCORE.json").write_text(
        json.dumps(
            {
                "source_stage": stage,
                "source_index_sha256": sha256(source_index) if source_index.exists() else None,
                "judge_sha256": sha256(JUDGE),
                "judge_options": judge_options,
                "policy_sha256": sha256(policy),
                "gold_sha256": sha256(rubrics),
                "questions_sha256": sha256(questions),
                "judge_exit_codes": codes,
            },
            indent=2,
        )
        + "\n"
    )
    for path in (f"{log}.out", f"{log}.err"):
        if Path(path).exists():
            Path(path).chmod(0o444)
    (target / "RESCORE.json").chmod(0o444)
    index_sha = seal.write_index(target)
    unchanged = all((run / seal.SEALED_LIST).read_text() == text for run, text in before.items()) and all(
        seal.verify(run) for run in runs
    )
    if not unchanged:
        sys.exit("the source seal changed during the rescore")
    return target, index_sha


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("stage", help="folder below sealed/, for example gate/confirm")
    parser.add_argument("--rubrics", type=Path, required=True)
    parser.add_argument("--freeze", type=Path, required=True, help="JSON with model, claude_version, bca_seed")
    parser.add_argument("--sigma-d", type=float)
    parser.add_argument("--gate-report", action="store_true")
    parser.add_argument("--gate-root", type=Path, default=GATE_ROOT)
    parser.add_argument("--rescore", action="store_true")
    parser.add_argument("--questions", type=Path)
    parser.add_argument("--policy", type=Path)
    parser.add_argument("--judge-option", action="append", default=[], help="extra judge.py option, repeatable")
    args = parser.parse_args(argv)
    if args.rescore and not (args.questions and args.policy):
        parser.error("--rescore needs --questions and --policy")
    return args


def main(argv=None):
    args = parse_args(argv)
    freeze = json.loads(args.freeze.read_text())
    stage = args.stage
    if args.rescore:
        target, index_sha = rescore(stage, args.gate_root, args.questions, args.rubrics, args.policy, args.judge_option)
        stage = target.relative_to(Path(args.gate_root) / "sealed").as_posix()
    result = analyze(stage, args.gate_root, args.rubrics, freeze, args.sigma_d, args.gate_report)
    if args.rescore:
        result["rescore"] = {"folder": stage, "index_sha256": index_sha}
    print(json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
