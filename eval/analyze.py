"""Aggregate a graded batch into case means, paired case comparisons, variation and judge agreement.

Usage: python3 eval/analyze.py <runs-root> [--seed S] [--bootstrap 10000]

Reads every <run>/out/record.json with its judge-<pass>.json and retrieval.json and writes analysis.json and
analysis.md into the runs root. Per run, judge values are the median over the graded passes. Per question and
case, the mean over repetitions; per case, the mean over questions (each question weighs the same).
Failed and timed out runs stay in with score 0 and completion 0 (judge status no_answer).
A planned run (batch.json) without a usable record is left out and listed first; the result is then incomplete.
"""

import argparse
import json
import random
import re
import statistics
from collections import defaultdict
from pathlib import Path

from run_batch import environment_failure

PAIRS = [("3", "1"), ("3", "2"), ("2", "1"), ("4", "1"), ("4", "3"), ("Bp", "B")]

# Metric name -> judge file field; per run the median over passes
JUDGE_METRICS = {
    "required_score": "required_score",
    "content_score": "content_score",
    "citation_support_ratio": "citation_support_ratio",
    "unverifiable_ratio": "unverifiable_ratio",
    "version_mixing_count": "version_mixing_count",
    "critical_count": "critical_count",
}


# Sentence patterns for hedged and handed-back statements (P3-7 human review); counted outside code blocks
UNVERIFIED = re.compile(
    r"확인하지\s*(?:못|않|는\s*않)|확인되지\s*않|확인\s*못|미확인|찾지\s*못|나오지\s*않았|일반\s*지식|기억으로는|추론"
    r"|not\s+(?:been\s+)?(?:confirmed|verified)|could\s*(?:not|n't)\s+(?:confirm|verify)",
    re.IGNORECASE,
)
DEFERRAL = re.compile(
    r"확인해\s*(?:보세요|주세요|두세요|야\s*합니다)|확인하세요|검토(?:하세요|해야|해\s*보세요)"
    r"|(?:직접|따로|별도로)\s*(?:확인|검토)(?!했)|확인할\s*(?:점|것|항목)"
)
# A deferral counts only when the sentence is about docs or an unverified claim, not about the user's own environment
DOCS = re.compile(r"문서|레퍼런스|릴리스\s*노트|공식|docs|documentation|reference", re.IGNORECASE)
CODE_BLOCK = re.compile(r"```.*?```", re.DOTALL)
SENTENCE_END = re.compile(r"(?<=[.!?。])\s+|\n")


def hedge_counts(answer):
    """Sentences that leave a claim unverified and sentences that hand a docs check back to the user"""
    if answer is None:
        return None, None
    sentences = SENTENCE_END.split(CODE_BLOCK.sub("", answer))
    return (
        sum(bool(UNVERIFIED.search(sentence)) for sentence in sentences),
        sum(
            bool(DEFERRAL.search(sentence))
            and bool(DOCS.search(sentence) or UNVERIFIED.search(sentence))
            for sentence in sentences
        ),
    )


def median_or_none(values):
    values = [value for value in values if value is not None]
    return statistics.median(values) if values else None


def mean_or_none(values):
    values = [value for value in values if value is not None]
    return statistics.fmean(values) if values else None


def input_tokens(usage):
    if not usage or None in (usage.get(k) for k in ("input_tokens", "cache_creation_input_tokens")):
        return None
    return usage["input_tokens"] + usage["cache_creation_input_tokens"] + (usage.get("cache_read_input_tokens") or 0)


def seconds(ms):
    return ms / 1000 if ms is not None else None


def run_metrics(record, judges, retrieval, answer=None):
    """One row of metrics for a run; None where the value is missing"""
    graded = [judge for judge in judges if judge["status"] in ("ok", "no_answer")]
    row = {name: median_or_none([judge.get(field) for judge in graded]) for name, field in JUDGE_METRICS.items()}
    row["completion"] = median_or_none(
        [1.0 if judge.get("completion") in ("answered", "clarified") else 0.0 for judge in graded]
    )
    timing = record.get("timing") or {}
    main = record.get("main_loop_usage") or {}
    calls = record.get("tool_calls") or []
    row |= {
        "wall_s": seconds(record.get("wall_ms")),
        "first_tool_call_s": seconds(timing.get("first_tool_call_ms")),
        "tool_wait_s": seconds(timing.get("tool_wait_ms")),
        "model_s": seconds(timing.get("model_ms")),
        "mcp_ready_s": seconds(timing.get("mcp_ready_ms")),
        "main_input_tokens": input_tokens(main),
        "main_output_tokens": main.get("output_tokens"),
        "total_input_tokens": input_tokens(record.get("model_usage_total")),
        "cost_usd_estimate": record.get("total_cost_usd_estimate"),
        "api_calls": (record.get("input_breakdown") or {}).get("calls"),
        "tool_calls": len(calls),
        "tool_result_chars": sum(call.get("result_chars") or 0 for call in calls),
        "retrieval_hit_ratio": (retrieval or {}).get("hit_ratio"),
        "final_answer_guard_blocks": (record.get("final_answer_guard") or {}).get("blocks"),
    }
    row["unverified_sentences"], row["deferral_sentences"] = hedge_counts(answer)
    return row


def load_runs(runs_root):
    runs = []
    for record_path in sorted(Path(runs_root).glob("*/out/record.json")):
        out = record_path.parent
        record = json.loads(record_path.read_text())
        judges = [json.loads(path.read_text()) for path in sorted(out.glob("judge-*.json"))]
        retrieval_path = out / "retrieval.json"
        retrieval = json.loads(retrieval_path.read_text()) if retrieval_path.is_file() else None
        answer_path = out / "answer.normalized.md"
        answer = answer_path.read_text() if answer_path.is_file() else None
        runs.append(
            {
                "run_id": record["run_id"],
                "question_id": record["question_id"],
                "case": record["case"],
                "repetition": record.get("repetition"),
                "status": record["status"],
                "judge_passes": [judge["status"] for judge in judges],
                "metrics": run_metrics(record, judges, retrieval, answer),
                "tool_refusals": record.get("tool_refusals"),
                "unknown_events": record.get("unknown_events"),
                "judges": judges,
            }
        )
    return runs


def missing_runs(runs_root, runs):
    """Planned runs that are not or not fully in the result, with the reason; None without a plan"""
    batch_path = Path(runs_root) / "batch.json"
    if not batch_path.is_file():
        return None
    loaded = {run["run_id"]: run for run in runs}
    missing = []
    for entry in json.loads(batch_path.read_text())["order"]:
        run_dir = Path(runs_root) / entry["run_id"]
        if entry["run_id"] in loaded:
            failure = environment_failure(run_dir)
            if failure:
                reason = f"environment failure ({failure}), counted as a failed run until it runs again"
            elif not {"ok", "no_answer"} & set(loaded[entry["run_id"]]["judge_passes"]):
                reason = "not graded, no scores"
            else:
                continue
        elif (run_dir / "out" / "run.json").is_file():
            reason = "recording failed, the answer is kept"
        elif run_dir.is_dir():
            reason = "not finished"
        else:
            reason = "not run"
        missing.append({key: entry[key] for key in ("run_id", "question_id", "case")} | {"reason": reason})
    return missing


def refusal_counts(runs):
    """Refused tool calls and the runs that had them, per case, tool and reason"""
    groups = defaultdict(list)
    for run in runs:
        for refusal in run["tool_refusals"] or []:
            groups[(run["case"], str(refusal["tool"]), str(refusal["reason"]))].append(run["run_id"])
    return [
        {"case": case, "tool": tool, "reason": reason, "calls": len(ids), "runs": len(set(ids))}
        for (case, tool, reason), ids in sorted(groups.items())
    ]


def unknown_counts(runs):
    """Skipped event shapes over all runs"""
    counts = defaultdict(int)
    for run in runs:
        for difference, seen in (run["unknown_events"] or {}).items():
            counts[difference] += seen["count"]
    return dict(sorted(counts.items()))


def coverage(runs_root, runs):
    missing = missing_runs(runs_root, runs)
    return {
        "complete": None if missing is None else not missing,
        "missing_runs": missing,
        "runs_without_refusal_record": sum(run["tool_refusals"] is None for run in runs),
        "tool_refusals": refusal_counts(runs),
        "unknown_events": unknown_counts(runs),
    }


def coverage_lines(analysis):
    """Top of analysis.md: what is missing comes before any number"""
    missing = analysis["missing_runs"]
    if missing is None:
        return ["No batch.json: the plan is unknown, so missing runs cannot be listed.", ""]
    if not missing:
        return ["Complete: every planned run is recorded and graded.", ""]
    return [
        f"**INCOMPLETE RESULT: {len(missing)} planned runs are missing. Do not decide pass or fail from it.** "
        "Missing runs are not a random part of the plan, so the averages below can be off.",
        "",
        "| Missing run | Question | Case | Reason |",
        "|---|---|---|---|",
        *(f"| {run['run_id']} | {run['question_id']} | {run['case']} | {run['reason']} |" for run in missing),
        "",
    ]


def refusal_lines(analysis):
    lines = ["## Refused tool calls", ""]
    if analysis["runs_without_refusal_record"]:
        lines += [f"Not recorded in {analysis['runs_without_refusal_record']} runs (older record format).", ""]
    if not analysis["tool_refusals"]:
        return lines + ["None recorded.", ""]
    return lines + [
        "Graded like every other run.",
        "",
        "| Case | Tool | Calls | Runs | Reason |",
        "|---|---|---|---|---|",
        *(
            f"| {row['case']} | {row['tool']} | {row['calls']} | {row['runs']} | "
            f"{' '.join(row['reason'].split()).replace('|', '/')} |"
            for row in analysis["tool_refusals"]
        ),
        "",
    ]


def coefficient_of_variation(values):
    values = [value for value in values if value is not None]
    if len(values) < 2 or statistics.fmean(values) == 0:
        return None
    return statistics.stdev(values) / abs(statistics.fmean(values))


def bootstrap_ci(diffs, rng, resamples):
    """Percentile 95% interval of the mean difference, resampling questions with replacement"""
    means = sorted(statistics.fmean(rng.choices(diffs, k=len(diffs))) for _ in range(resamples))
    return means[int(0.025 * resamples)], means[int(0.975 * resamples) - 1]


def wilcoxon_signed_rank(diffs):
    """Exact two-sided Wilcoxon signed-rank test

    Zero differences are dropped; tied absolute differences get their average rank. The null distribution of
    W+ counts all 2^n sign assignments (dynamic programming over doubled rank sums, exact for any n).
    Effect size: matched-pairs rank-biserial r = (W+ - W-) / (W+ + W-).
    """
    nonzero = [d for d in diffs if d != 0]
    n = len(nonzero)
    if n == 0:
        return {"n": 0, "w_plus": None, "w_minus": None, "p_value": None, "rank_biserial": None}
    ordered = sorted(range(n), key=lambda i: abs(nonzero[i]))
    ranks = [0.0] * n
    i = 0
    while i < n:
        j = i
        while j + 1 < n and abs(nonzero[ordered[j + 1]]) == abs(nonzero[ordered[i]]):
            j += 1
        for k in range(i, j + 1):
            ranks[ordered[k]] = (i + j) / 2 + 1
        i = j + 1
    w_plus = sum(rank for rank, d in zip(ranks, nonzero, strict=True) if d > 0)
    w_minus = sum(ranks) - w_plus
    # Doubled ranks are integers even with ties
    counts = {0: 1}
    for rank in ranks:
        step = round(rank * 2)
        new = defaultdict(int)
        for total, count in counts.items():
            new[total] += count
            new[total + step] += count
        counts = new
    observed = round(w_plus * 2)
    lower = sum(count for total, count in counts.items() if total <= observed)
    upper = sum(count for total, count in counts.items() if total >= observed)
    p_value = min(1.0, 2 * min(lower, upper) / 2**n)
    return {
        "n": n,
        "w_plus": w_plus,
        "w_minus": w_minus,
        "p_value": p_value,
        "rank_biserial": (w_plus - w_minus) / (w_plus + w_minus),
    }


def judge_agreement(runs):
    """Pass 1 against pass 2: exact item score agreement and mean absolute required score difference"""
    same, items, diffs = 0, 0, []
    for run in runs:
        passes = {judge["pass"]: judge for judge in run["judges"] if judge["status"] == "ok"}
        if 1 not in passes or 2 not in passes:
            continue
        second = {item["item_id"]: item for item in passes[2]["items"]}
        for item in passes[1]["items"]:
            other = second.get(item["item_id"])
            items += 1
            same += other is not None and (other["applies"], other["score"]) == (item["applies"], item["score"])
        diffs.append(abs(passes[1]["required_score"] - passes[2]["required_score"]))
    return {
        "answers": len(diffs),
        "items": items,
        "item_agreement": same / items if items else None,
        "required_score_mean_abs_diff": statistics.fmean(diffs) if diffs else None,
    }


def analyze(runs, seed, resamples):
    metrics = list(runs[0]["metrics"]) if runs else []
    groups = defaultdict(list)
    for run in runs:
        groups[(run["question_id"], run["case"])].append(run["metrics"])
    per_question = {
        key: {
            name: {
                "mean": mean_or_none([row[name] for row in rows]),
                "cv": coefficient_of_variation([row[name] for row in rows]),
                "n": sum(row[name] is not None for row in rows),
            }
            for name in metrics
        }
        for key, rows in groups.items()
    }
    cases = sorted({case for _, case in groups})
    questions = sorted({question for question, _ in groups})
    per_case = {}
    for case in cases:
        per_case[case] = {}
        for name in metrics:
            means = [per_question[(q, case)][name]["mean"] for q in questions if (q, case) in per_question]
            cvs = [per_question[(q, case)][name]["cv"] for q in questions if (q, case) in per_question]
            per_case[case][name] = {
                "mean": mean_or_none(means),
                "questions": sum(value is not None for value in means),
                "median_cv": median_or_none(cvs),
            }
    comparisons = []
    rng = random.Random(seed)
    for a, b in PAIRS:
        if a not in cases or b not in cases:
            continue
        for name in metrics:
            diffs = [
                per_question[(q, a)][name]["mean"] - per_question[(q, b)][name]["mean"]
                for q in questions
                if (q, a) in per_question
                and (q, b) in per_question
                and per_question[(q, a)][name]["mean"] is not None
                and per_question[(q, b)][name]["mean"] is not None
            ]
            row = {"pair": f"{a}v{b}", "metric": name, "questions": len(diffs), "mean_diff": None, "ci95": None}
            if diffs:
                row["mean_diff"] = statistics.fmean(diffs)
                row["ci95"] = bootstrap_ci(diffs, rng, resamples)
            comparisons.append(row | {"wilcoxon": wilcoxon_signed_rank(diffs)})
    return {
        "parameters": {"seed": seed, "bootstrap_resamples": resamples, "pairs": [f"{a}v{b}" for a, b in PAIRS]},
        "runs": [{key: value for key, value in run.items() if key != "judges"} for run in runs],
        "per_question_case": [
            {"question_id": q, "case": c, "metrics": values} for (q, c), values in sorted(per_question.items())
        ],
        "per_case": per_case,
        "comparisons": comparisons,
        "judge_agreement": judge_agreement(runs),
    }


def fmt(value):
    if value is None:
        return "-"
    if isinstance(value, float):
        return f"{value:.3f}" if abs(value) < 100 else f"{value:,.0f}"
    return str(value)


def markdown(analysis):
    cases = sorted(analysis["per_case"])
    metrics = list(next(iter(analysis["per_case"].values()))) if cases else []
    lines = [
        "# Batch analysis",
        "",
        *coverage_lines(analysis),
        f"Runs {len(analysis['runs'])}, bootstrap {analysis['parameters']['bootstrap_resamples']} resamples, "
        f"seed {analysis['parameters']['seed']}. Case value = mean over questions of the per-question mean over "
        "repetitions (n questions); CV = median over questions of the coefficient of variation across repetitions.",
        "",
        "| Metric | " + " | ".join(f"Case {case} mean (n) | CV" for case in cases) + " |",
        "|---|" + "---|---|" * len(cases),
    ]
    for name in metrics:
        cells = []
        for case in cases:
            value = analysis["per_case"][case][name]
            cells += [f"{fmt(value['mean'])} ({value['questions']})", fmt(value["median_cv"])]
        lines.append(f"| {name} | " + " | ".join(cells) + " |")
    lines += [
        "",
        "## Paired case comparisons",
        "",
        "| Pair | Metric | n | Mean diff | 95% CI | Wilcoxon p (n nonzero) | Rank-biserial |",
        "|---|---|---|---|---|---|---|",
    ]
    for row in analysis["comparisons"]:
        ci = row["ci95"]
        test = row["wilcoxon"]
        lines.append(
            f"| {row['pair']} | {row['metric']} | {row['questions']} | {fmt(row['mean_diff'])} | "
            f"{'-' if ci is None else f'[{fmt(ci[0])}, {fmt(ci[1])}]'} | "
            f"{fmt(test['p_value'])} ({test['n']}) | {fmt(test['rank_biserial'])} |"
        )
    agreement = analysis["judge_agreement"]
    lines += [
        "",
        "## Judge agreement (pass 1 against pass 2)",
        "",
        f"Answers {agreement['answers']}, items {agreement['items']}, exact item agreement "
        f"{fmt(agreement['item_agreement'])}, mean absolute required score difference "
        f"{fmt(agreement['required_score_mean_abs_diff'])}.",
        "",
        *refusal_lines(analysis),
    ]
    if analysis["unknown_events"]:
        lines += [
            "## Skipped log shapes",
            "",
            *(f"- {count}x {difference}" for difference, count in analysis["unknown_events"].items()),
            "",
        ]
    return "\n".join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("runs_root", type=Path)
    parser.add_argument("--seed", type=int, default=0, help="bootstrap seed")
    parser.add_argument("--bootstrap", type=int, default=10000, help="bootstrap resamples")
    args = parser.parse_args(argv)
    runs = load_runs(args.runs_root)
    analysis = analyze(runs, args.seed, args.bootstrap) | coverage(args.runs_root, runs)
    (args.runs_root / "analysis.json").write_text(json.dumps(analysis, indent=2, ensure_ascii=False) + "\n")
    (args.runs_root / "analysis.md").write_text(markdown(analysis))
    if analysis["missing_runs"]:
        print(f"INCOMPLETE: {len(analysis['missing_runs'])} planned runs are missing, listed in the file")
    print(args.runs_root / "analysis.md")


if __name__ == "__main__":
    main()
