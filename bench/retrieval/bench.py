"""Offline retrieval bench for search_docs: section-level nDCG, recall and MRR against rubric qrels, plus latency and heap.

Commands:
  queries  build a query set (original questions and the queries agents sent) with qrels from rubric files
  split    split a query set into select (T and D questions) and final (F questions) files, flag identifier queries
  en       Q-en rows: the orig rows of a split file with English translations (set and lang en)
  run      start one mcp-server jar over stdio, send every query, write rankings, metrics and timings
  compare  paired comparison of two runs on the same query set, with questions as the unit
  ranks    rank identity of two runs: chunk order of each query over the shorter list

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
import signal
import sqlite3
import statistics
import subprocess
import sys
import tempfile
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
METRICS = ("ndcg@10", "recall@10", "mrr@10", "hit@5")
SELECT_SPLITS = ("T", "D")
RESAMPLES = 10000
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


def english_rows(rows, translations, identifiers):
    """Q-en rows: each orig row with its translated query, set and lang en, flagged like split does"""
    english = {t["question_id"]: t["query"] for t in translations}
    originals = [row for row in rows if row["set"] == "orig"]
    missing = sorted({row["question_id"] for row in originals} ^ english.keys())
    if missing:
        raise SystemExit(f"translations and orig questions differ: {missing}")
    if any(HANGUL.search(query) for query in english.values()):
        raise SystemExit("a translation still holds Hangul")
    out = []
    for row in originals:
        query = english[row["question_id"]]
        base = {k: v for k, v in row.items() if k not in ("split", "identifier")}
        out.append({**base, "key": f"en:{row['question_id']}:{hashlib.sha256(query.encode()).hexdigest()[:12]}",
                    "set": "en", "lang": "en", "query": query})
    return split_rows(out, identifiers)


def cmd_en(args):
    rows = english_rows(load_jsonl(args.queries), load_jsonl(args.translations), pack_identifiers(args.pack))
    args.out.write_text("".join(json.dumps(row, ensure_ascii=False) + "\n" for row in rows))
    print(json.dumps({"path": str(args.out), "sha256": hashlib.sha256(args.out.read_bytes()).hexdigest(),
                      "rows": len(rows), "identifier": sum(r["identifier"] for r in rows)}, indent=2))


# Java String.strip() whitespace (Character.isWhitespace) and Pattern "\\s+" (ASCII only), so the port splits like the server
JAVA_STRIP = "\t\n\x0b\x0c\r\x1c\x1d\x1e\x1f \u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2008\u2009\u200a\u2028\u2029\u205f\u3000"
JAVA_SPACES = re.compile(r"[ \t\n\x0b\f\r]+")


def identifier_candidates(query):
    """Exact-identifier candidates the way mcp-server SearchTermsConverter makes them: the whole stripped query and each word"""
    whole = query.strip(JAVA_STRIP)
    return ({whole} | set(JAVA_SPACES.split(whole))) if whole else set()


def matched_identifiers(query, identifiers):
    return sorted(identifier_candidates(query) & identifiers)


def pack_identifiers(pack):
    with sqlite3.connect(f"file:{pack}?mode=ro", uri=True) as connection:
        return {row[0] for row in connection.execute("SELECT DISTINCT identifier FROM identifiers")}


def split_rows(rows, identifiers):
    """Rows tagged with their split (first letter of the question id) and whether any identifier candidate is in the Pack"""
    return [{**row, "split": row["question_id"][0],
             "identifier": bool(matched_identifiers(row["query"], identifiers))} for row in rows]


def cmd_split(args):
    identifiers = pack_identifiers(args.pack)
    rows = split_rows(load_jsonl(args.queries), identifiers)
    parts = {"select": [r for r in rows if r["split"] in SELECT_SPLITS],
             "final": [r for r in rows if r["split"] not in SELECT_SPLITS]}
    args.out_dir.mkdir(parents=True, exist_ok=True)
    report = {}
    for name, members in parts.items():
        if not members:
            continue
        path = args.out_dir / f"{args.stem}.{name}.jsonl"
        path.write_text("".join(json.dumps(row, ensure_ascii=False) + "\n" for row in members))
        counts = {}
        for row in members:
            key = f"{row['set']}/{row['split']}" + ("/identifier" if row["identifier"] else "")
            counts[key] = counts.get(key, 0) + 1
        report[name] = {"path": str(path), "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                        "rows": len(members), "questions": len({r["question_id"] for r in members}), "counts": counts}
    # frozen identifier query list: which Pack identifiers each query would hit in the exact lookup
    path = args.out_dir / f"{args.stem}.identifiers.jsonl"
    path.write_text("".join(json.dumps({"question_id": r["question_id"], "key": r["key"], "split": r["split"],
                                        "identifiers": matched_identifiers(r["query"], identifiers)},
                                       ensure_ascii=False) + "\n" for r in rows))
    report["identifiers"] = {"path": str(path), "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                             "flagged": sum(r["identifier"] for r in rows)}
    print(json.dumps(report, indent=2))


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


def hit(ranked, grades, k):
    """1 when a grade 2 section is in the top k"""
    return float(any(grades.get(s) == 2 for s in ranked[:k]))


def query_metrics(section_ids, grades):
    ranked = sections_in_order(section_ids)
    return {
        "ndcg@10": ndcg(ranked, grades, 10),
        "recall@10": recall(ranked, grades, 10),
        "mrr@10": mrr(ranked, grades, 10),
        "hit@5": hit(ranked, grades, 5),
    }


def bootstrap_means(values, seed, resamples=RESAMPLES):
    rng = random.Random(seed)
    n = len(values)
    return sorted(sum(values[rng.randrange(n)] for _ in range(n)) / n for _ in range(resamples))


def bootstrap_ci(values, seed, resamples=RESAMPLES):
    """Two-sided 95% percentile interval of the mean"""
    if not values:
        return None
    means = bootstrap_means(values, seed, resamples)
    return [means[int(0.025 * resamples)], means[int(0.975 * resamples) - 1]]


def lower_bound(values, seed, resamples=RESAMPLES):
    """One-sided 95% lower bound of the mean (5th percentile), for non-inferiority margins"""
    return bootstrap_means(values, seed, resamples)[int(0.05 * resamples)] if values else None


def percentile(values, q):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, max(0, math.ceil(q * len(ordered)) - 1))] if ordered else None


def per_question(pairs):
    """(row, value) pairs to one value per question: mean within each set first, then the sets weigh equally.
    In lang/en a question's Q-en query and its block of agent queries count half each"""
    by_question = {}
    for row, value in pairs:
        by_question.setdefault(row["question_id"], {}).setdefault(row["set"], []).append(value)
    return {qid: statistics.fmean(statistics.fmean(v) for v in sets.values()) for qid, sets in by_question.items()}


def question_means(rows, metric):
    return list(per_question((row, row["metrics"][metric]) for row in rows).values())


def group_names(row):
    """Report groups of a query row: all, its set, the set crossed with type, language, category and identifier,
    and lang/<lang> across sets (lang/en holds Q-en and Q-agent)"""
    names = ["all", row["set"], f"{row['set']}/{row['qtype']}", f"{row['set']}/{row['lang']}",
             f"{row['set']}/{row['category']}", f"lang/{row['lang']}"]
    if row.get("identifier"):
        names.append(f"{row['set']}/identifier-query")
    return names


def summarize(rows, seed):
    """Mean and bootstrap CI per metric for every group: all, each set, set x qtype, set x lang, set x category"""
    groups = {}
    for row in rows:
        for name in group_names(row):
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

    def __init__(self, java, jar, cache, extra_env=None, jvm_args=()):
        env = {k: v for k, v in os.environ.items() if not k.startswith(("DOCLENS_", "AWS_"))}
        env.update(extra_env or {})
        env["DOCLENS_CACHE"] = str(cache)
        command = [java, *jvm_args, "-jar", str(jar)]
        # macOS /usr/bin/time -l reports the JVM's max RSS on exit; ps samples stay as a second reading
        self.timed = sys.platform == "darwin" and Path("/usr/bin/time").exists()
        self.time_log = tempfile.TemporaryFile("w+") if self.timed else subprocess.DEVNULL
        self.process = subprocess.Popen(
            ["/usr/bin/time", "-l", *command] if self.timed else command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=self.time_log, env=env, text=True, cwd=str(cache),
        )
        self.pid = self.process.pid
        if self.timed:
            deadline = time.monotonic() + 10
            while time.monotonic() < deadline:
                child = subprocess.run(["pgrep", "-P", str(self.process.pid)], capture_output=True, text=True).stdout.split()
                if child:
                    self.pid = int(child[0])
                    break
                time.sleep(0.05)
        self.time_rss_max_bytes = None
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
        """get_status attributes once the server is ready"""
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            status = self.tool("get_status", {})[0].get("structuredContent") or {}
            if status.get("readiness") in READY:
                return ((status.get("results") or [{}])[0]).get("attributes") or {}
            time.sleep(0.2)
        raise RuntimeError("no Pack became ready before the deadline")

    def heap_used_kb(self):
        """Heap used after a full GC"""
        subprocess.run(["jcmd", str(self.pid), "GC.run"], capture_output=True, text=True)
        out = subprocess.run(["jcmd", str(self.pid), "GC.heap_info"], capture_output=True, text=True).stdout
        match = re.search(r"used (\d+)K", out)
        return int(match.group(1)) if match else None

    def _sample_rss(self):
        while not self._stop.is_set() and self.process.poll() is None:
            out = subprocess.run(["ps", "-o", "rss=", "-p", str(self.pid)], capture_output=True, text=True)
            if out.stdout.strip():
                self.rss_max_kb = max(self.rss_max_kb, int(out.stdout.split()[0]))
            self._stop.wait(0.2)

    def close(self):
        self._stop.set()
        if self.timed and self.pid != self.process.pid:
            os.kill(self.pid, signal.SIGKILL)
        else:
            self.process.kill()
        self.process.wait()
        if self.timed:
            self.time_log.seek(0)
            match = re.search(r"(\d+)\s+maximum resident set size", self.time_log.read())
            self.time_rss_max_bytes = int(match.group(1)) if match else None
            self.time_log.close()


def search(server, query, args, extra):
    arguments = {"query": query, "project": args.project, "exactVersion": args.version, "topK": args.top_k,
                 "maxContextTokens": args.max_context_tokens, **extra}
    result, millis = server.tool("search_docs", arguments)
    content = result.get("structuredContent") or {}
    if result.get("isError"):
        raise RuntimeError(f"search_docs failed: {content}")
    results = content.get("results") or []
    # no retrieval object (v0.4.0, or includeProvenance=false): the mode is unknown here and get_status vouches for it
    used = (content.get("retrieval") or {}).get("used")
    if used is None and args.require_retrieval:
        raise RuntimeError(f"search response has no retrieval object but --require-retrieval was given: {query!r}")
    if used is not None and used != args.expect_mode:
        raise RuntimeError(f"search answered with {used}, expected {args.expect_mode}: {query!r}")
    build = (content.get("resolved") or {}).get("buildId")
    if args.expect_build and build != args.expect_build:
        raise RuntimeError(f"search answered from build {build}, expected {args.expect_build}")
    return {
        "sections": [(r.get("attributes") or {}).get("sectionId") for r in results],
        "chunks": [r.get("id") for r in results],
        "returned": len(results),
        "truncated": bool(content.get("truncated")),
        "build": build,
        "used": used or "unknown",
    }, millis


def check_status(attributes, args):
    """Stop before measuring when the server does not serve the expected build or model"""
    builds = [b.get("buildId") for b in attributes.get("installedBuilds") or []]
    if args.expect_build and builds != [args.expect_build]:
        raise RuntimeError(f"cache serves builds {builds}, expected only {args.expect_build}")
    search = attributes.get("search")
    packs = [p for p in (search or {}).get("packs") or [] if not args.expect_build or p.get("buildId") == args.expect_build]
    if search is None:
        # v0.4.0 has no search attributes and answers with BM25 only
        if args.expect_mode != "bm25":
            raise RuntimeError(f"get_status has no search attributes, cannot vouch for mode {args.expect_mode}")
    else:
        if not packs:
            raise RuntimeError(f"get_status search.packs has no entry for build {args.expect_build}")
        modes = {p.get("modeEffective") for p in packs}
        if modes != {args.expect_mode}:
            raise RuntimeError(f"get_status search.packs modeEffective {modes}, expected {args.expect_mode}")
    if args.expect_model_key:
        keys = {(search or {}).get("modelKey")} | {p.get("modelKey") for p in packs}
        if search is None or keys != {args.expect_model_key}:
            raise RuntimeError(f"get_status search modelKey {keys if search else 'missing'}, expected {args.expect_model_key}")
    if args.expect_pack_sha:
        shas = set(pack_files(args.cache).values())
        if shas != {args.expect_pack_sha}:
            raise RuntimeError(f"cache Pack sha256 {shas}, expected only {args.expect_pack_sha}")


def pack_files(cache):
    return {str(p.relative_to(cache)): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(Path(cache).glob("packs/*/*/*.pack"))}


def environment(args, attributes):
    def text(cmd):
        try:
            done = subprocess.run(cmd, capture_output=True, text=True)
            return (done.stdout + done.stderr).strip()
        except OSError:
            return None

    return {
        "jar": str(args.jar),
        "jar_sha256": hashlib.sha256(Path(args.jar).read_bytes()).hexdigest(),
        "program_version": attributes.get("programVersion"),
        "installed_builds": attributes.get("installedBuilds"),
        "capabilities": attributes.get("capabilities"),
        "server_env": dict(a.split("=", 1) for a in args.env),
        "pack_files": pack_files(args.cache),
        "search_status": attributes.get("search"),
        "java_version": text([args.java, "-version"]),
        "platform": platform.platform(),
        "cpu": text(["sysctl", "-n", "machdep.cpu.brand_string"]) or platform.processor(),
        "cpu_count": os.cpu_count(),
        "memory_bytes": text(["sysctl", "-n", "hw.memsize"]),
        "python": sys.version.split()[0],
    }


def select_rows(rows, splits, allow_final):
    """Rows of the requested splits; a file mixing select and final questions, or final rows without leave, is refused"""
    present = {row.get("split") or row["question_id"][0] for row in rows}
    if present & set(SELECT_SPLITS) and present - set(SELECT_SPLITS):
        raise SystemExit(f"query file mixes select and final questions: {sorted(present)}")
    chosen = [row for row in rows if (row.get("split") or row["question_id"][0]) in splits]
    if not allow_final and any((row.get("split") or row["question_id"][0]) not in SELECT_SPLITS for row in chosen):
        raise SystemExit("final questions are sealed; pass --allow-final only after the freeze decision is logged")
    return chosen


def cmd_run(args):
    files = [load_jsonl(path) for path in args.queries]
    rows = [row for part in files for row in select_rows(part, args.split, args.allow_final)]
    if len({row["key"] for row in rows}) != len(rows):
        raise SystemExit("duplicate query keys across files")
    extra = {key: json.loads(value) for key, value in (a.split("=", 1) for a in args.arg)}
    block = f"-block{args.block}" if args.block else ""
    run_dir = args.out / f"{datetime.now():%Y%m%d-%H%M%S}-{args.label}{block}"
    run_dir.mkdir(parents=True)
    started = time.perf_counter()
    server = Server(args.java, args.jar, args.cache, dict(a.split("=", 1) for a in args.env), args.jvm_arg)
    try:
        status = server.wait_ready()
        ready_ms = (time.perf_counter() - started) * 1000
        check_status(status, args)
        # cold first search: before the heap GC and warmup touch the index
        first_search_ms = search(server, rows[0]["query"], args, extra)[1]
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
    time_rss = server.time_rss_max_bytes
    for row in rows:
        row["result"] = rankings[row["key"]]
        row["metrics"] = query_metrics(row["result"]["sections"], row["qrels"])
    report = {
        "label": args.label,
        "block": args.block,
        "created": datetime.now().isoformat(),
        "seed": args.seed,
        "queries_files": {str(p): hashlib.sha256(Path(p).read_bytes()).hexdigest() for p in args.queries},
        "splits": args.split,
        "expect": {"mode": args.expect_mode, "build": args.expect_build, "model_key": args.expect_model_key},
        "search_arguments": {"topK": args.top_k, "maxContextTokens": args.max_context_tokens, **extra},
        "reps": args.reps,
        "warmup": args.warmup,
        "jvm_args": args.jvm_arg,
        "env": sorted(a.split("=", 1)[0] for a in args.env),
        "cold_start_ms": {"ready": ready_ms, "first_search": first_search_ms},
        "environment": environment(args, status),
        "latency_ms": {"n": len(timings), "p50": percentile(timings, 0.5), "p95": percentile(timings, 0.95),
                       "max": max(timings)},
        "heap_used_kb": {"before": heap_before, "after": heap_after},
        "rss_max_kb": rss_max,
        "time_max_rss_bytes": time_rss,
        "ranking_mismatches_across_reps": mismatches,
        "truncated_calls": sum(r["result"]["truncated"] for r in rows),
        "truncated_calls_by_set": {s: sum(r["result"]["truncated"] for r in rows if r["set"] == s)
                                   for s in sorted({r["set"] for r in rows})},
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


def paired_test(differences, seed, permutations=RESAMPLES):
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
    """Paired differences (other - base) averaged within each question first; the question is the test unit.
    The ko-en group is d_ko - d_en per question when both the orig and en sets are present"""
    a = {q["key"]: q for q in base["queries"]}
    b = {q["key"]: q for q in other["queries"]}
    pairs = {}
    for key in sorted(a.keys() & b.keys()):
        row = a[key]
        diff = b[key]["metrics"][metric] - row["metrics"][metric]
        for name in group_names(row):
            pairs.setdefault(name, []).append((row, diff))
    groups = {name: per_question(members) for name, members in pairs.items()}
    if "orig" in groups and "en" in groups:
        shared = sorted(groups["orig"].keys() & groups["en"].keys())
        groups["ko-en effect"] = {qid: groups["orig"][qid] - groups["en"][qid] for qid in shared}
    return {
        name: {"questions": len(diffs), "mean_difference": statistics.fmean(diffs.values()),
               "ci95": bootstrap_ci(list(diffs.values()), seed),
               "lower95_one_sided": lower_bound(list(diffs.values()), seed),
               "p_randomization": paired_test(list(diffs.values()), seed),
               "better": sum(d > 0 for d in diffs.values()), "worse": sum(d < 0 for d in diffs.values())}
        for name, diffs in sorted(groups.items())
    }


def rank_identity(base, other):
    """Chunk order of the same query in two runs over the shorter list; lengths may differ only when the shorter was truncated"""
    a = {q["key"]: q["result"] for q in base["queries"]}
    b = {q["key"]: q["result"] for q in other["queries"]}
    shared = sorted(a.keys() & b.keys())

    def same(x, y):
        short, long_ = sorted((x, y), key=lambda r: len(r["chunks"]))
        if short["chunks"] != long_["chunks"][:len(short["chunks"])]:
            return False
        # a shorter list is allowed only when the server cut it at the budget
        return len(short["chunks"]) == len(long_["chunks"]) or bool(short.get("truncated"))

    mismatches = [key for key in shared if not same(a[key], b[key])]
    return {"queries": len(shared), "mismatches": len(mismatches), "mismatched_keys": mismatches}


def cmd_ranks(args):
    result = rank_identity(*(json.loads((d / "results.json").read_text()) for d in (args.base, args.other)))
    print(json.dumps(result, indent=2))
    if result["mismatches"]:
        raise SystemExit(1)


def cmd_compare(args):
    base = json.loads((args.base / "results.json").read_text())
    other = json.loads((args.other / "results.json").read_text())
    result = {metric: compare(base, other, metric, args.seed) for metric in METRICS}
    print(f"# {other['label']} - {base['label']}")
    for metric, groups in result.items():
        print(f"\n## {metric}\n\n| group | questions | mean diff | 95% CI | one-sided 95% lower | p | better | worse |"
              "\n|---|---|---|---|---|---|---|---|")
        for name, g in groups.items():
            print(f"| {name} | {g['questions']} | {g['mean_difference']:+.3f} | [{g['ci95'][0]:+.3f}, {g['ci95'][1]:+.3f}] | "
                  f"{g['lower95_one_sided']:+.3f} | {g['p_randomization']:.4f} | {g['better']} | {g['worse']} |")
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
    s = sub.add_parser("split")
    s.add_argument("queries", type=Path)
    s.add_argument("--pack", type=Path, required=True, help="Pack whose identifiers table flags identifier queries")
    s.add_argument("--out-dir", type=Path, required=True)
    s.add_argument("--stem", default="queries")
    e = sub.add_parser("en")
    e.add_argument("queries", type=Path, help="split file whose orig rows get translated")
    e.add_argument("--translations", type=Path, required=True, help="jsonl of question_id and English query")
    e.add_argument("--pack", type=Path, required=True)
    e.add_argument("--out", type=Path, required=True)
    r = sub.add_parser("run")
    r.add_argument("queries", type=Path, nargs="+")
    r.add_argument("--split", type=lambda v: v.split(","), default=list(SELECT_SPLITS), help="question splits, e.g. T,D")
    r.add_argument("--allow-final", action="store_true", help="run sealed final questions (after the freeze decision)")
    r.add_argument("--expect-mode", default="bm25", help="mode every search and get_status search.packs must report")
    r.add_argument("--expect-build", help="the only buildId the cache may serve")
    r.add_argument("--expect-model-key", help="search.modelKey (and the Pack's) get_status must report")
    r.add_argument("--expect-pack-sha", help="sha256 every Pack file in the cache must have")
    r.add_argument("--require-retrieval", action="store_true", help="fail when a search response has no retrieval object")
    r.add_argument("--env", action="append", default=[], help="extra server environment KEY=VALUE")
    r.add_argument("--jvm-arg", action="append", default=[], help="JVM argument before -jar, recorded in results")
    r.add_argument("--block", help="ABAB block label, recorded in results and the run directory name")
    r.add_argument("--jar", type=Path, required=True)
    r.add_argument("--cache", type=Path, required=True, help="DOCLENS_CACHE with the installed Pack")
    r.add_argument("--label", required=True)
    r.add_argument("--out", type=Path, default=DEFAULT_OUT)
    r.add_argument("--project", default="spring-boot")
    r.add_argument("--version", default="4.1.2")
    r.add_argument("--top-k", type=int, default=10)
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
    k = sub.add_parser("ranks")
    k.add_argument("base", type=Path)
    k.add_argument("other", type=Path)
    return parser.parse_args(argv)


def main(argv=None):
    args = parse_args(argv)
    {"queries": cmd_queries, "split": cmd_split, "en": cmd_en, "run": cmd_run, "compare": cmd_compare, "ranks": cmd_ranks}[args.command](args)


if __name__ == "__main__":
    main()
