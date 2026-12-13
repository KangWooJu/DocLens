"""Grade the answers of a batch with a blind LLM judge: claude -p without tools, one fresh session per grading.

Usage: python3 eval/judge.py <runs-root> --questions <questions.jsonl> --rubrics <rubrics.jsonl>
           --policy <grading-policy.json> [--passes 2] [--seed S] [--runs T01-c3-r1,...]

Each answer is normalized first (out/answer.normalized.md, the original answer.md stays), so the judge cannot
tell the case from tool traces. Each pass writes out/judge-<pass>.json; an existing file is kept, except a
judge_error, which a new call grades again. A call that hits a usage limit, 429 or rate limit is not a judge_error:
that pass gets no file and the process exits 75, so the same command grades it after the reset.

Rubrics with gold_relations (Phase 6) also get a predicted relation list from the judge. With 2 passes, answers
whose two lists differ get a third pass in out/tiebreak-3.json, which scores never use; relations.merge keeps
what 2 of 3 passes list.
"""

import argparse
import hashlib
import json
import random
import re
import secrets
import subprocess
import sys
from datetime import UTC, datetime
from pathlib import Path

import relations
from run_case import USAGE_LIMIT, USAGE_LIMIT_EXIT, check_run_dir, child_env

DEFAULT_MODEL = "claude-opus-5-5"

SYSTEM_PROMPT = (
    "You grade answers to Spring Boot questions against a rubric and a grading policy. "
    "You have no tools. Reply with one JSON object only."
)

# Arm traces, in order; each match is replaced and recorded
NORMALIZATION = [
    # Final summary line of the skills
    ("summary_line", re.compile(r"^[ \t]*(?:Web|DocLens):.*$\n?", re.MULTILINE), ""),
    ("build_id", re.compile(r"`?buildId`?\s*[:=]?\s*`?[0-9a-fA-F-]{36}`?"), "[id]"),
    # Bare build ids, for example "build `6cb5eb27-...`"
    ("build_id", re.compile(r"`?\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b`?"), "[id]"),
    ("publication_sequence", re.compile(r"`?publicationSequence`?\s*[:=]?\s*`?\d+`?"), "[id]"),
    ("checksum", re.compile(r"sha256:[0-9a-f]{16,}"), "[id]"),
    ("tool_name", re.compile(r"`?mcp__doclens__\w+`?"), "[source]"),
    (
        "tool_name",
        re.compile(r"`?(?<![A-Za-z_])(?:WebSearch|WebFetch|search_docs|get_document_section|get_status|list_versions)"
                   r"(?![A-Za-z_])`?"),
        "[source]",
    ),
    # Lookarounds instead of \b: Hangul right after a word is also \w
    ("product_name", re.compile(r"(?<![A-Za-z])(?:DocLens|MCP|Packs?)(?![A-Za-z])"), "[source]"),
    # Evidence layer wording of the graph arms; the fact stays, "변화 없음" and "확인 필요" are kept
    ("layer_phrase", re.compile(r"두 버전(?: 모두)? metadata(?:를)? 비교(?:한)? 결과(?:[,:]|로는|로|에서)?[ \t]*"), ""),
    ("layer_phrase", re.compile(r"두 버전(?: 모두)? metadata에서[ \t]*(?=변화 없음)"), ""),
]

# Fact basis kinds of the rubrics (Phase 3 and Phase 6 question sets)
BASIS_KINDS = {
    "pack",
    "external_official",
    "config_metadata",
    "config_metadata_absence",
    "config_metadata_comparison",
    "additional_metadata",
    "wiki",
    "wiki_absence",
    "spring_boot_source",
    "evaluation_policy",
}

# Rubric fields the judge gets
RUBRIC_FIELDS = [
    "question_id",
    "expected_answerability",
    "in_pack_scope",
    "version_omitted_by_design",
    "version_conflict_by_design",
    "facts",
    "mandatory",
    "answer_paths",
    "conditional",
    "optional",
    "critical_errors",
    "version_mixing_errors",
    "gold_relations",
    "notes",
]

# Question fields the judge gets; the agent got user_input and the build file from the other two
QUESTION_FIELDS = [
    "question_id",
    "user_input",
    "project_version",
    "project_dependencies",
    "supplied_context",
    "version_pair",
]

OUTPUT_SPEC = """Reply with exactly one JSON object and nothing else (no code fence, no prose), with these keys:
{
  "items": [
    {"item_id": "M1", "applies": true, "score": 2, "reason": "short reason"}
  ],
  "optional_notes": [{"item_id": "O1", "present": true}],
  "citations": [
    {"claim": "short claim", "url": "cited URL or null", "support": "supported", "version_unpinned": false}
  ],
  "version_mixing": [{"description": "...", "evidence": "short quote from the answer"}],
  "critical_errors": [{"description": "...", "evidence": "short quote", "false_citation": false}],
  "completion": "answered",
  "relations": [{"kind": "RENAMED_TO", "from": "old.name", "to": "new.name", "version": "4.0.0"}]
}
Rules for the object:
- items: one entry for every mandatory and every conditional item of the rubric, by item_id. Mandatory items
  always have "applies": true. A conditional item that does not apply has "applies": false and "score": null.
  Scores are the integers 2, 1 or 0 as the policy defines them.
- citations: one entry per main claim that carries a citation; "support" is "supported", "unsupported" or
  "unverifiable" as the policy defines them; "version_unpinned" is true for an official URL without a version.
- version_mixing and critical_errors: empty lists when there are none.
- completion: one of "answered", "clarified", "abstained", "tool_failure", "timeout". "clarified" means the
  answer stops to ask for information the question leaves out, says why the answer depends on it and how to find
  it; use it only when the rubric's expected_answerability is "requires_clarification".
- answer_paths, when the rubric has them: score every mandatory item on its own; the harness picks the path.
- relations: every name-level relation the answer asserts about a configuration property, one entry each,
  whatever the rubric says and whether or not it is true. "kind" is RENAMED_TO, REPLACED_BY, REMOVED_IN,
  DEPRECATED_IN, INTRODUCED_IN or NO_CHANGE; "from" is the property name in dotted lower-case form without
  backticks; "to" is the new name for RENAMED_TO and REPLACED_BY, else null; "version" is the version the answer
  gives for the change, else null. Rules:
  - Names: write a group of keys the way the answer names it, keeping a trailing ".*" ("spring.jackson.parser.*"
    renamed to "spring.jackson.read.*"); a single key has no ".*".
  - RENAMED_TO: the answer says the key was renamed, moved, became or is now another key, or tells the user to
    change or move the old key to the new one ("rename", "use X instead of Y", "바꾸세요", "옮기세요").
  - REPLACED_BY: only when the answer ties the new key to a deprecation or removal of the old one ("deprecated
    ... points to X", "replacement property X", "no longer exists ... use X instead"). When the answer states a
    rename and such a replacement as separate claims, list both entries.
  - REMOVED_IN: the answer states that the key does not exist, is not bound or is ignored in the target version.
  - INTRODUCED_IN: only with a change marker ("new", "added", "adds", "now also"); a key the answer only lists as
    present in one version is not introduced.
  - NO_CHANGE: only when the answer states the key has the same name in both versions.
  - version: only a version the answer attaches to the change itself ("removed in 4.0.0", "4.1.2 adds",
    "deprecated since 3.5.0"); a state description such as "is gone in 4.1.2" or "does not exist in 4.1.2" gets
    null. Never fill it in from the question's version pair.
  - A relation the answer states for an unnamed key ("the other one moved the same way") counts only when the
    answer makes the name unambiguous; then use that name.
  - Leave out negated claims ("was not removed"), default value or type changes, claims about classes,
    annotations or dependencies, and claims the answer itself calls an inference, unconfirmed or not found in the
    documents. An empty list when the answer asserts none.
"""

COMPLETIONS = ("answered", "clarified", "abstained", "tool_failure", "timeout")


def load_jsonl(path):
    rows = {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if line.strip():
            row = json.loads(line)
            rows[row["question_id"]] = row
    return rows


def check_rubric(rubric):
    """Raises ValueError for an answer path with a non-mandatory item, an unknown basis kind or relation kind"""
    for fact in rubric.get("facts") or []:
        kind = (fact.get("basis") or {}).get("kind")
        if kind not in BASIS_KINDS:
            raise ValueError(f"{rubric['question_id']} fact {fact.get('fact_id')}: basis kind {kind!r}")
    for gold in rubric.get("gold_relations") or []:
        if gold.get("kind") not in relations.KINDS:
            raise ValueError(f"{rubric['question_id']} gold relation kind {gold.get('kind')!r}")
    mandatory = {item["item_id"] for item in rubric.get("mandatory") or []}
    for path in rubric.get("answer_paths") or []:
        unknown = set(path.get("items") or []) - mandatory
        if not path.get("items") or unknown:
            problem = sorted(unknown) or "empty"
            raise ValueError(f"{rubric['question_id']} path {path.get('path_id')}: items {problem}")


def normalize(answer):
    """Answer without arm traces and the list of what was removed"""
    removed = []
    for name, pattern, replacement in NORMALIZATION:
        for match in pattern.finditer(answer):
            removed.append({"kind": name, "text": match.group(0).strip()})
        answer = pattern.sub(replacement, answer)
    return answer.strip() + "\n", removed


def build_prompt(policy, question, rubric, answer):
    question_part = {key: question.get(key) for key in QUESTION_FIELDS}
    rubric_part = {key: rubric.get(key) for key in RUBRIC_FIELDS}
    return "\n\n".join(
        [
            "Grade the answer below against the rubric, following the grading policy exactly. The answer comes "
            "from an assistant whose identity and method are hidden; tool traces were replaced with [source] or "
            "[id] and are not graded.",
            f"<grading_policy>\n{json.dumps(policy, ensure_ascii=False, indent=1)}\n</grading_policy>",
            f"<question>\n{json.dumps(question_part, ensure_ascii=False, indent=1)}\n</question>",
            f"<rubric>\n{json.dumps(rubric_part, ensure_ascii=False, indent=1)}\n</rubric>",
            f"<answer>\n{answer}</answer>",
            OUTPUT_SPEC,
        ]
    )


def parse_verdict(text, rubric):
    """Judge JSON checked against the rubric items; raises ValueError with the reason"""
    text = (text or "").strip()
    start, end = text.find("{"), text.rfind("}")
    if start < 0 or end < start:
        raise ValueError("no JSON object in the reply")
    verdict = json.loads(text[start : end + 1])
    items = {item.get("item_id"): item for item in verdict.get("items") or []}
    for kind in ("mandatory", "conditional"):
        for expected in rubric.get(kind) or []:
            item = items.get(expected["item_id"])
            if item is None:
                raise ValueError(f"item {expected['item_id']} missing")
            item["kind"] = kind
            if kind == "mandatory":
                item["applies"] = True
            if item.get("applies") is True and item.get("score") not in (0, 1, 2):
                raise ValueError(f"item {expected['item_id']} has score {item.get('score')!r}")
            if item.get("applies") is not True:
                item["applies"], item["score"] = False, None
    for citation in verdict.get("citations") or []:
        if citation.get("support") not in ("supported", "unsupported", "unverifiable"):
            raise ValueError(f"citation support {citation.get('support')!r}")
    if verdict.get("completion") not in COMPLETIONS:
        raise ValueError(f"completion {verdict.get('completion')!r}")
    if "gold_relations" in rubric:
        if "relations" not in verdict:
            raise ValueError("relations missing")
        relations.check(verdict["relations"])
    # Asking back only counts where the rubric expects it
    if verdict["completion"] == "clarified" and rubric.get("expected_answerability") != "requires_clarification":
        verdict["completion"], verdict["completion_downgraded"] = "abstained", True
    verdict["items"] = [item for item in items.values() if "kind" in item]
    return verdict


def best_path(verdict, rubric):
    """(path id, item ids) with the best mandatory score; one implicit path of all mandatory items without paths"""
    score = {item["item_id"]: item["score"] for item in verdict["items"] if item["kind"] == "mandatory"}
    paths = [(path["path_id"], path["items"]) for path in rubric.get("answer_paths") or []]
    if not paths:
        return None, list(score)
    # Ties go to the first listed path
    return max(paths, key=lambda path: sum(score[i] for i in path[1]) / len(path[1]))


def scores(verdict, rubric=None):
    """Required-only score (primary), content score and citation counts, computed here, not by the judge.

    With answer paths only the best path's mandatory items count, never a mix of paths.
    """
    path_id, path_items = best_path(verdict, rubric or {})
    mandatory = [item["score"] for item in verdict["items"] if item["item_id"] in path_items]
    conditional = [item["score"] for item in verdict["items"] if item["kind"] == "conditional" and item["applies"]]
    applied = mandatory + conditional
    support = [citation["support"] for citation in verdict.get("citations") or []]
    verifiable = support.count("supported") + support.count("unsupported")
    return {
        "answer_path": path_id,
        "required_score": sum(mandatory) / (2 * len(mandatory)) if mandatory else None,
        "content_score": sum(applied) / (2 * len(applied)) if applied else None,
        "citations_total": len(support),
        "citations_supported": support.count("supported"),
        "citations_unsupported": support.count("unsupported"),
        "citations_unverifiable": support.count("unverifiable"),
        "citation_support_ratio": support.count("supported") / verifiable if verifiable else None,
        "unverifiable_ratio": support.count("unverifiable") / len(support) if support else None,
        "version_unpinned": sum(1 for c in verdict.get("citations") or [] if c.get("version_unpinned")),
        "version_mixing_count": len(verdict.get("version_mixing") or []),
        "critical_count": len(verdict.get("critical_errors") or []),
    }


def call_judge(args, prompt, work_root, label, system_prompt=SYSTEM_PROMPT):
    """One claude -p call in a fresh directory: (reply text or None, usage dict, error or None)"""
    cwd = check_run_dir(work_root / f"{label}-{secrets.token_hex(3)}")
    cwd.mkdir(parents=True)
    cmd = [
        args.claude,
        "-p",
        "--model",
        args.model,
        "--system-prompt",
        system_prompt,
        # "" disables every built-in tool; no --mcp-config, so no MCP tool either
        "--tools",
        "",
        "--permission-mode",
        "dontAsk",
        "--setting-sources",
        "project",
        "--strict-mcp-config",
        "--no-session-persistence",
        "--output-format",
        "json",
    ]
    try:
        done = subprocess.run(
            cmd, input=prompt, cwd=cwd, env=child_env(), capture_output=True, text=True, timeout=args.timeout
        )
    except subprocess.TimeoutExpired:
        return None, {}, f"timeout after {args.timeout} s"
    try:
        output = json.loads(done.stdout)
    except ValueError:
        return None, {}, f"claude exit {done.returncode}, no JSON output: {done.stderr.strip()[-300:]}"
    usage = {key: output.get(key) for key in ("total_cost_usd", "duration_ms", "usage", "modelUsage")}
    if output.get("is_error"):
        return None, usage, f"claude error: {output.get('subtype')} {str(output.get('result'))[:300]}"
    return output.get("result"), usage, None


class UsageLimit(Exception):
    """A Judge call hit a usage limit, 429 or rate limit: no grade is written for that pass"""


def judge_run(args, run_dir, pass_number, questions, rubrics, policy, work_root):
    record = json.loads((run_dir / "out" / "record.json").read_text())
    question_id = record["question_id"]
    result = {
        "run_id": record["run_id"],
        "question_id": question_id,
        "pass": pass_number,
        "judged_at": datetime.now(UTC).isoformat(),
        "model": args.model,
        "status": None,
        "attempts": [],
    }
    answer_path = run_dir / "out" / "answer.md"
    if record["status"] != "success" or not answer_path.is_file():
        # Failures count as 0 and completion failure, never dropped
        result |= {
            "status": "no_answer",
            "completion": "timeout" if record["status"] == "timeout" else "tool_failure",
            "required_score": 0.0,
            "content_score": 0.0,
        }
        return result
    normalized, removed = normalize(answer_path.read_text())
    (run_dir / "out" / "answer.normalized.md").write_text(normalized)
    prompt = build_prompt(policy, questions[question_id], rubrics[question_id], normalized)
    result["prompt_sha256"] = hashlib.sha256(prompt.encode()).hexdigest()
    result["normalization_removed"] = removed
    for attempt in (1, 2):
        text, usage, error = call_judge(args, prompt, work_root, f"{record['run_id']}-p{pass_number}-a{attempt}")
        result["attempts"].append({"usage": usage, "error": error})
        if error is not None and USAGE_LIMIT.search(error):
            raise UsageLimit(error)
        if error is None:
            try:
                verdict = parse_verdict(text, rubrics[question_id])
            except ValueError as problem:
                if len(text) < 400 and USAGE_LIMIT.search(text):
                    # A limit notice returned as the reply instead of a verdict
                    raise UsageLimit(text) from problem
                result["attempts"][-1] |= {"error": f"unparsable reply: {problem}", "reply": text}
                continue
            result |= {"status": "ok", **verdict, **scores(verdict, rubrics[question_id])}
            break
    else:
        result["status"] = "judge_error"
    result["cost_usd_estimate"] = sum((a["usage"].get("total_cost_usd") or 0) for a in result["attempts"])
    return result


def run_dirs(runs_root, only):
    dirs = sorted(path.parents[1] for path in Path(runs_root).glob("*/out/record.json"))
    if only:
        dirs = [path for path in dirs if path.name in only]
        missing = set(only) - {path.name for path in dirs}
        if missing:
            sys.exit(f"runs without a record: {', '.join(sorted(missing))}")
    return dirs


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("runs_root", type=Path)
    parser.add_argument("--questions", type=Path, required=True)
    parser.add_argument("--rubrics", type=Path, required=True)
    parser.add_argument("--policy", type=Path, required=True, help="grading-policy.json")
    parser.add_argument("--passes", type=int, default=2, help="independent gradings per answer")
    parser.add_argument("--seed", type=int, default=0, help="seed of the grading order")
    parser.add_argument("--runs", help="comma separated run ids, all runs when left out")
    parser.add_argument("--model", default=DEFAULT_MODEL)
    parser.add_argument("--timeout", type=int, default=600, help="seconds per judge call")
    parser.add_argument("--claude", default="claude")
    args = parser.parse_args(argv)
    args.runs = [part.strip() for part in args.runs.split(",")] if args.runs else []
    return args


def tiebreak_runs(dirs, rubrics):
    """Runs whose first two graded passes list different relations and that have no graded third pass yet"""
    chosen = []
    for run_dir in dirs:
        paths = [run_dir / "out" / name for name in ("judge-1.json", "judge-2.json", "tiebreak-3.json")]
        if not (paths[0].exists() and paths[1].exists()):
            continue
        first, second = (json.loads(path.read_text()) for path in paths[:2])
        if first["status"] != "ok" or second["status"] != "ok":
            continue
        if "gold_relations" not in rubrics[first["question_id"]]:
            continue
        if paths[2].exists() and json.loads(paths[2].read_text())["status"] != "judge_error":
            continue
        if relations.needs_third_pass(first["relations"], second["relations"]):
            chosen.append(run_dir)
    return chosen


def grade(args, jobs, questions, rubrics, policy, prefix_name="judge"):
    work_root = args.runs_root / ".judge-work"
    for index, (run_dir, pass_number) in enumerate(jobs, start=1):
        path = run_dir / "out" / f"{prefix_name}-{pass_number}.json"
        prefix = f"[{index}/{len(jobs)}] {run_dir.name} pass {pass_number}"
        if path.exists() and json.loads(path.read_text())["status"] != "judge_error":
            print(f"{prefix} skipped, graded", flush=True)
            continue
        try:
            result = judge_run(args, run_dir, pass_number, questions, rubrics, policy, work_root)
        except UsageLimit as limit:
            print(f"{prefix} usage limit, not graded: {str(limit)[:200]}", file=sys.stderr, flush=True)
            raise SystemExit(USAGE_LIMIT_EXIT) from limit
        path.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n")
        print(f"{prefix} {result['status']} required={result.get('required_score')}", flush=True)


def main(argv=None):
    args = parse_args(argv)
    questions, rubrics = load_jsonl(args.questions), load_jsonl(args.rubrics)
    for rubric in rubrics.values():
        try:
            check_rubric(rubric)
        except ValueError as problem:
            sys.exit(f"rubric: {problem}")
    policy = json.loads(args.policy.read_text(encoding="utf-8"))
    # Stops here when the config dir is missing or ANTHROPIC_API_KEY is set
    child_env()
    dirs = run_dirs(args.runs_root, args.runs)
    jobs = [(run, n) for run in dirs for n in range(1, args.passes + 1)]
    random.Random(args.seed).shuffle(jobs)
    grade(args, jobs, questions, rubrics, policy)
    if args.passes == 2:
        # Third pass only for answers whose relation lists differ
        tiebreaks = [(run, 3) for run in tiebreak_runs(dirs, rubrics)]
        grade(args, tiebreaks, questions, rubrics, policy, prefix_name="tiebreak")

if __name__ == "__main__":
    main()
