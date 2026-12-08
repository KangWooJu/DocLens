"""Offline retrieval bench for search_docs: section-level nDCG, recall and MRR against rubric qrels, plus latency and heap.

Commands:
  queries  build a query set (original questions and the queries agents sent) with qrels from rubric files
  run      start one mcp-server jar over stdio, send every query, write rankings, metrics and timings
  compare  paired comparison of two runs on the same query set

Questions, rubrics and run streams stay outside the repository and are passed by path. Stdlib only.
"""

import argparse
import hashlib
import json
import math
import os
import platform
import random
import re
import statistics
import subprocess
import sys
import threading
import time
from datetime import datetime
from pathlib import Path

DEFAULT_OUT = Path.home() / "doclens-ops" / "bench" / "retrieval"
CATEGORIES = {
    "A": "feature discovery",
    "B": "exact API or property name",
    "C": "usage and configuration",
    "D": "conditions and exceptions",
    "E": "exact version difference",
    "F": "linked evidence",
    "G": "Korean symptom description",
    "H": "insufficient evidence",
}
QTYPES = {"B": "identifier", "G": "symptom"}
METRICS = ("ndcg@10", "recall@5", "recall@20", "mrr@10")
HANGUL = re.compile("[가-힣]")
READY = ("READY", "READY_STALE")


# Query set


def load_jsonl(path):
    return [json.loads(line) for line in Path(path).read_text().splitlines() if line.strip()]


def qrels(rubric):
    """Graded relevance per section: 2 for the basis of a mandatory item or of a fact it uses, 1 for any other basis"""
    grades = {}
    facts = {fact["fact_id"]: fact for fact in rubric.get("facts") or []}

    def add(basis, grade):
        if basis and basis.get("kind") == "pack" and basis.get("section_id"):
            grades[basis["section_id"]] = max(grade, grades.get(basis["section_id"], 0))

    for fact in facts.values():
        add(fact.get("basis"), 1)
    for kind in ("conditional", "optional"):
        for item in rubric.get(kind) or []:
            for basis in item.get("basis") or []:
                add(basis, 1)
    for item in rubric.get("mandatory") or []:
        for basis in item.get("basis") or []:
            add(basis, 2)
        for fact_id in item.get("fact_ids") or []:
            add((facts.get(fact_id) or {}).get("basis"), 2)
    return grades


def agent_queries(runs_dirs):
    """(question_id, query) pairs from search_docs calls of Case 3 and 4 runs"""
    pairs = []
    for root in runs_dirs:
        for record_path in sorted(Path(root).glob("*/out/record.json")):
            record = json.loads(record_path.read_text())
            if str(record.get("case")) not in ("3", "4"):
                continue
            stream = record_path.with_name("stream.jsonl")
            if not stream.exists():
                continue
            for line in stream.read_text().splitlines():
                content = (json.loads(line).get("message") or {}).get("content") if line.strip() else None
                for block in content if isinstance(content, list) else []:
                    if block.get("type") == "tool_use" and block.get("name", "").endswith("search_docs"):
                        query = (block.get("input") or {}).get("query")
                        if query:
                            pairs.append((record["question_id"], query))
    return pairs


def build_queries(questions, rubrics, pairs):
    """Query rows with qrels; questions without Pack qrels are left out and counted"""
    rows, seen, skipped = [], set(), set()
    candidates = [("orig", qid, question["user_input"]) for qid, question in questions.items()]
    candidates += [("agent", qid, query) for qid, query in pairs]
    for query_set, qid, query in candidates:
        if qid not in rubrics or qid not in questions or (query_set, qid, query) in seen:
            continue
        seen.add((query_set, qid, query))
        grades = qrels(rubrics[qid])
        if not grades:
            skipped.add(qid)
            continue
        category = questions[qid]["category"]
        rows.append(
            {
                "key": f"{query_set}:{qid}:{hashlib.sha256(query.encode()).hexdigest()[:12]}",
                "set": query_set,
                "question_id": qid,
                "category": category,
                "qtype": QTYPES.get(category, "other"),
                "lang": "ko" if HANGUL.search(query) else "en",
                "query": query,
                "qrels": grades,
            }
        )
    return rows, sorted(skipped)


def cmd_queries(args):
    questions, rubrics = {}, {}
    for path in args.questions:
        questions.update({row["question_id"]: row for row in load_jsonl(path)})
    for path in args.rubrics:
        rubrics.update({row["question_id"]: row for row in load_jsonl(path)})
    rows, skipped = build_queries(questions, rubrics, agent_queries(args.runs))
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text("".join(json.dumps(row, ensure_ascii=False) + "\n" for row in rows))
    counts = {}
    for row in rows:
        counts[f"{row['set']}/{row['qtype']}/{row['lang']}"] = counts.get(f"{row['set']}/{row['qtype']}/{row['lang']}", 0) + 1
    print(json.dumps({"queries": len(rows), "by_set_type_lang": counts, "no_qrels": skipped}, indent=2))


# Metrics


def sections_in_order(section_ids):
    """Section ids at their best rank, duplicates dropped"""
    seen, ordered = set(), []
    for section_id in section_ids:
        if section_id not in seen:
            seen.add(section_id)
            ordered.append(section_id)
    return ordered


def ndcg(ranked, grades, k):
    gain = sum((2 ** grades.get(s, 0) - 1) / math.log2(i + 2) for i, s in enumerate(ranked[:k]))
    ideal = sum((2**g - 1) / math.log2(i + 2) for i, g in enumerate(sorted(grades.values(), reverse=True)[:k]))
    return gain / ideal if ideal else 0.0


def recall(ranked, grades, k):
    return len(set(ranked[:k]) & set(grades)) / len(grades) if grades else 0.0


def mrr(ranked, grades, k):
    return next((1 / (i + 1) for i, s in enumerate(ranked[:k]) if s in grades), 0.0)


def query_metrics(section_ids, grades):
    ranked = sections_in_order(section_ids)
    return {
        "ndcg@10": ndcg(ranked, grades, 10),
        "recall@5": recall(ranked, grades, 5),
        "recall@20": recall(ranked, grades, 20),
        "mrr@10": mrr(ranked, grades, 10),
    }


def bootstrap_ci(values, seed, resamples=10000):
    if not values:
        return None
    rng = random.Random(seed)
    n = len(values)
    means = sorted(sum(values[rng.randrange(n)] for _ in range(n)) / n for _ in range(resamples))
    return [means[int(0.025 * resamples)], means[int(0.975 * resamples) - 1]]


def percentile(values, q):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, max(0, math.ceil(q * len(ordered)) - 1))] if ordered else None


def question_means(rows, metric, value=lambda row, metric: row["metrics"][metric]):
    """Mean per question, so questions with many agent queries weigh the same as the others"""
    by_question = {}
    for row in rows:
        by_question.setdefault(row["question_id"], []).append(value(row, metric))
    return [statistics.fmean(values) for values in by_question.values()]


def summarize(rows, seed):
    """Mean and bootstrap CI per metric for every group: all, each set, set x qtype, set x lang, set x category"""
    groups = {}
    for row in rows:
        for name in ("all", row["set"], f"{row['set']}/{row['qtype']}", f"{row['set']}/{row['lang']}",
                     f"{row['set']}/{row['category']}"):
            groups.setdefault(name, []).append(row)
    return {
        name: {
            "n": len(members),
            "questions": len({r["question_id"] for r in members}),
            **{
                metric: {
                    "mean": statistics.fmean(r["metrics"][metric] for r in members),
                    "ci95": bootstrap_ci([r["metrics"][metric] for r in members], seed),
                    "question_mean": statistics.fmean(question_means(members, metric)),
                    "question_ci95": bootstrap_ci(question_means(members, metric), seed),
                }
                for metric in METRICS
            },
        }
        for name, members in sorted(groups.items())
    }


# Server


class Server:
    """One mcp-server process over stdio JSON-RPC"""

    def __init__(self, java, jar, cache):
        env = {k: v for k, v in os.environ.items() if not k.startswith(("DOCLENS_", "AWS_"))}
        env["DOCLENS_CACHE"] = str(cache)
        self.process = subprocess.Popen(
            [java, "-jar", str(jar)], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            env=env, text=True, cwd=str(cache),
        )
        self.next_id = 0
        self.rss_max_kb = 0
        self._stop = threading.Event()
        threading.Thread(target=self._sample_rss, daemon=True).start()
        self.call({"method": "initialize", "params": {"protocolVersion": "2025-06-18", "capabilities": {},
                                                      "clientInfo": {"name": "retrieval-bench", "version": "1"}}})
        self._send({"jsonrpc": "2.0", "method": "notifications/initialized"})

    def _send(self, message):
        self.process.stdin.write(json.dumps(message) + "\n")
        self.process.stdin.flush()

    def call(self, message):
        self.next_id += 1
        self._send({"jsonrpc": "2.0", "id": self.next_id, **message})
        while True:
            line = self.process.stdout.readline()
            if not line:
                raise RuntimeError("mcp-server closed stdout")
            reply = json.loads(line)
            if reply.get("id") == self.next_id:
                if "error" in reply:
                    raise RuntimeError(f"JSON-RPC error {reply['error']}")
                return reply["result"]

    def tool(self, name, arguments):
        started = time.perf_counter()
        result = self.call({"method": "tools/call", "params": {"name": name, "arguments": arguments}})
        return result, (time.perf_counter() - started) * 1000

    def wait_ready(self, timeout=120):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            status = self.tool("get_status", {})[0].get("structuredContent") or {}
            if status.get("readiness") in READY:
                return status
            time.sleep(0.2)
        raise RuntimeError("no Pack became ready before the deadline")

    def heap_used_kb(self):
        out = subprocess.run(["jcmd", str(self.process.pid), "GC.heap_info"], capture_output=True, text=True).stdout
        match = re.search(r"used (\d+)K", out)
        return int(match.group(1)) if match else None

    def _sample_rss(self):
        while not self._stop.is_set() and self.process.poll() is None:
            out = subprocess.run(["ps", "-o", "rss=", "-p", str(self.process.pid)], capture_output=True, text=True)
            if out.stdout.strip():
                self.rss_max_kb = max(self.rss_max_kb, int(out.stdout.split()[0]))
            self._stop.wait(0.2)

    def close(self):
        self._stop.set()
        self.process.kill()
        self.process.wait()


def search(server, query, args, extra):
    arguments = {"query": query, "project": args.project, "exactVersion": args.version, "topK": args.top_k,
                 "maxContextTokens": args.max_context_tokens, **extra}
    result, millis = server.tool("search_docs", arguments)
    content = result.get("structuredContent") or {}
    if result.get("isError"):
        raise RuntimeError(f"search_docs failed: {content}")
    results = content.get("results") or []
    return {
        "sections": [(r.get("attributes") or {}).get("sectionId") for r in results],
        "chunks": [r.get("id") for r in results],
        "returned": len(results),
        "truncated": bool(content.get("truncated")),
        "resolved": content.get("resolved"),
    }, millis


def environment(args, status):
    def text(cmd):
        try:
            done = subprocess.run(cmd, capture_output=True, text=True)
            return (done.stdout + done.stderr).strip()
        except OSError:
            return None

    pack = next(Path(args.cache).glob("packs/*/*/*.pack"), None) if status else None
    return {
        "jar": str(args.jar),
        "jar_sha256": hashlib.sha256(Path(args.jar).read_bytes()).hexdigest(),
        "pack_resolved": status.get("resolved") if status else None,
        "pack_files": {str(p.relative_to(args.cache)): hashlib.sha256(p.read_bytes()).hexdigest()
                       for p in sorted(Path(args.cache).glob("packs/*/*/*.pack"))} if pack else {},
        "java_version": text([args.java, "-version"]),
        "platform": platform.platform(),
        "cpu": text(["sysctl", "-n", "machdep.cpu.brand_string"]) or platform.processor(),
        "cpu_count": os.cpu_count(),
        "memory_bytes": text(["sysctl", "-n", "hw.memsize"]),
        "python": sys.version.split()[0],
    }


def cmd_run(args):
    rows = load_jsonl(args.queries)
    extra = {key: json.loads(value) for key, value in (a.split("=", 1) for a in args.arg)}
    run_dir = args.out / f"{datetime.now():%Y%m%d-%H%M%S}-{args.label}"
    run_dir.mkdir(parents=True)
    server = Server(args.java, args.jar, args.cache)
    try:
        status = server.wait_ready()
        heap_before = server.heap_used_kb()
        for i in range(args.warmup):
            search(server, rows[i % len(rows)]["query"], args, extra)
        rankings, timings, mismatches = {}, [], 0
        rng = random.Random(args.seed)
        for rep in range(args.reps):
            order = rows[:]
            rng.shuffle(order)
            for row in order:
                outcome, millis = search(server, row["query"], args, extra)
                timings.append(millis)
                if rep == 0:
                    rankings[row["key"]] = outcome
                elif outcome["chunks"] != rankings[row["key"]]["chunks"]:
                    mismatches += 1
        heap_after = server.heap_used_kb()
        rss_max = server.rss_max_kb
    finally:
        server.close()
    for row in rows:
        row["result"] = rankings[row["key"]]
        row["metrics"] = query_metrics(row["result"]["sections"], row["qrels"])
    report = {
        "label": args.label,
        "created": datetime.now().isoformat(),
        "seed": args.seed,
        "queries_file": str(args.queries),
        "queries_sha256": hashlib.sha256(Path(args.queries).read_bytes()).hexdigest(),
        "search_arguments": {"topK": args.top_k, "maxContextTokens": args.max_context_tokens, **extra},
        "reps": args.reps,
        "warmup": args.warmup,
        "environment": environment(args, status),
        "latency_ms": {"n": len(timings), "p50": percentile(timings, 0.5), "p95": percentile(timings, 0.95),
                       "max": max(timings)},
        "heap_used_kb": {"before": heap_before, "after": heap_after},
        "rss_max_kb": rss_max,
        "ranking_mismatches_across_reps": mismatches,
        "truncated_calls": sum(r["result"]["truncated"] for r in rows),
        "summary": summarize(rows, args.seed),
        "queries": [{k: v for k, v in row.items() if k != "query"} for row in rows],
    }
    (run_dir / "results.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    (run_dir / "timings.json").write_text(json.dumps(timings) + "\n")
    table = markdown(report)
    (run_dir / "summary.md").write_text(table)
    print(run_dir)
    print(table)


def markdown(report):
    lines = [f"# {report['label']}", "",
             f"latency p50 {report['latency_ms']['p50']:.1f} ms, p95 {report['latency_ms']['p95']:.1f} ms "
             f"(n {report['latency_ms']['n']}), heap used {report['heap_used_kb']}, RSS max {report['rss_max_kb']} KB",
             "", "| group | n | " + " | ".join(METRICS) + " |", "|---|---|" + "---|" * len(METRICS)]
    for name, group in report["summary"].items():
        cells = [f"{group[m]['mean']:.3f} [{group[m]['ci95'][0]:.3f}, {group[m]['ci95'][1]:.3f}]" for m in METRICS]
        lines.append(f"| {name} | {group['n']} | " + " | ".join(cells) + " |")
    lines += ["", "Question-equal means (each question's queries averaged first):", "",
              "| group | questions | " + " | ".join(METRICS) + " |", "|---|---|" + "---|" * len(METRICS)]
    for name, group in report["summary"].items():
        cells = [f"{group[m]['question_mean']:.3f} [{group[m]['question_ci95'][0]:.3f}, "
                 f"{group[m]['question_ci95'][1]:.3f}]" for m in METRICS]
        lines.append(f"| {name} | {group['questions']} | " + " | ".join(cells) + " |")
    return "\n".join(lines) + "\n"


# Compare


def paired_test(differences, seed, permutations=10000):
    """Two-sided sign-flip randomization p-value of the mean paired difference"""
    if not differences:
        return None
    rng = random.Random(seed)
    observed = abs(statistics.fmean(differences))
    hits = sum(
        abs(statistics.fmean(d if rng.random() < 0.5 else -d for d in differences)) >= observed - 1e-12
        for _ in range(permutations)
    )
    return (hits + 1) / (permutations + 1)


def compare(base, other, metric, seed):
    a = {q["key"]: q for q in base["queries"]}
    b = {q["key"]: q for q in other["queries"]}
    groups, questions = {}, {}
    for key in sorted(a.keys() & b.keys()):
        row = a[key]
        diff = b[key]["metrics"][metric] - row["metrics"][metric]
        for name in ("all", row["set"], f"{row['set']}/{row['qtype']}", f"{row['set']}/{row['lang']}"):
            groups.setdefault(name, []).append(diff)
            questions.setdefault(name, {}).setdefault(row["question_id"], []).append(diff)
    for name, by_question in questions.items():
        groups[f"{name} (per question)"] = [statistics.fmean(values) for values in by_question.values()]
    return {
        name: {"n": len(diffs), "mean_difference": statistics.fmean(diffs), "ci95": bootstrap_ci(diffs, seed),
               "p_randomization": paired_test(diffs, seed),
               "better": sum(d > 0 for d in diffs), "worse": sum(d < 0 for d in diffs)}
        for name, diffs in sorted(groups.items())
    }


def cmd_compare(args):
    base = json.loads((args.base / "results.json").read_text())
    other = json.loads((args.other / "results.json").read_text())
    result = {metric: compare(base, other, metric, args.seed) for metric in METRICS}
    print(f"# {other['label']} - {base['label']}")
    for metric, groups in result.items():
        print(f"\n## {metric}\n\n| group | n | mean diff | 95% CI | p | better | worse |\n|---|---|---|---|---|---|---|")
        for name, g in groups.items():
            print(f"| {name} | {g['n']} | {g['mean_difference']:+.3f} | [{g['ci95'][0]:+.3f}, {g['ci95'][1]:+.3f}] | "
                  f"{g['p_randomization']:.4f} | {g['better']} | {g['worse']} |")
    if args.json:
        args.json.write_text(json.dumps(result, indent=2) + "\n")


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="command", required=True)
    q = sub.add_parser("queries")
    q.add_argument("--questions", type=Path, action="append", required=True)
    q.add_argument("--rubrics", type=Path, action="append", required=True, help="later files override earlier ones")
    q.add_argument("--runs", type=Path, action="append", default=[], help="raw run roots with */out/record.json")
    q.add_argument("--out", type=Path, required=True)
    r = sub.add_parser("run")
    r.add_argument("queries", type=Path)
    r.add_argument("--jar", type=Path, required=True)
    r.add_argument("--cache", type=Path, required=True, help="DOCLENS_CACHE with the installed Pack")
    r.add_argument("--label", required=True)
    r.add_argument("--out", type=Path, default=DEFAULT_OUT)
    r.add_argument("--project", default="spring-boot")
    r.add_argument("--version", default="4.1.2")
    r.add_argument("--top-k", type=int, default=20)
    r.add_argument("--max-context-tokens", type=int, default=16384)
    r.add_argument("--arg", action="append", default=[], help="extra search_docs argument KEY=JSON")
    r.add_argument("--reps", type=int, default=3)
    r.add_argument("--warmup", type=int, default=20)
    r.add_argument("--seed", type=int, default=20261209)
    r.add_argument("--java", default="java")
    c = sub.add_parser("compare")
    c.add_argument("base", type=Path)
    c.add_argument("other", type=Path)
    c.add_argument("--seed", type=int, default=20261209)
    c.add_argument("--json", type=Path)
    return parser.parse_args(argv)


def main(argv=None):
    args = parse_args(argv)
    {"queries": cmd_queries, "run": cmd_run, "compare": cmd_compare}[args.command](args)


if __name__ == "__main__":
    main()
