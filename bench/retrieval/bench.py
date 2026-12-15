"""Offline retrieval bench for search_docs: section-level nDCG, recall and MRR against rubric qrels, plus latency and heap.

Commands:
  queries  build a query set (original questions and the queries agents sent) with qrels from rubric files
  split    split a query set into select (T and D questions) and final (F questions) files, flag identifier queries
  en       Q-en rows: the orig rows of a split file with English translations (set and lang en)
  run      start one mcp-server jar over stdio, send every query, write rankings, metrics and timings
  compare  paired comparison of two runs on the same query set, with questions as the unit
  ranks    rank identity of two runs: chunk order of each query over the shorter list
  pool     pooled relevance judging of unjudged top 10 sections with a blind LLM judge and calibration controls
  rescore  score a run's saved rankings against another qrels file

Questions, rubrics and run streams stay outside the repository and are passed by path. Stdlib only.
"""

import argparse
import hashlib
import importlib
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
STATUS_BUDGET = 16384
DEFAULT_TARGET = ("spring-boot", "4.1.2")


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
        """get_status attributes once the server is ready, asked with the largest budget; a budget refusal fails at once"""
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            result = self.tool("get_status", {"maxContextTokens": STATUS_BUDGET})[0]
            status = result.get("structuredContent") or {}
            if result.get("isError") and status.get("code") == "BUDGET_TOO_SMALL":
                raise RuntimeError(f"get_status does not fit {STATUS_BUDGET} tokens: {status}")
            if status.get("readiness") in READY:
                return ((status.get("results") or [{}])[0]).get("attributes") or {}
            time.sleep(0.2)
        raise RuntimeError("no Pack became ready before the deadline")

    def max_heap_bytes(self):
        """MaxHeapSize of the server JVM from jcmd VM.flags, None when jcmd is missing or says nothing"""
        try:
            out = subprocess.run(["jcmd", str(self.pid), "VM.flags"], capture_output=True, text=True).stdout
        except OSError:
            return None
        match = re.search(r"MaxHeapSize=(\d+)", out)
        return int(match.group(1)) if match else None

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


def default_budget_status(server):
    """One get_status with the default budget: whether it fits, the minimum budget when refused, the size when it fits"""
    result = server.tool("get_status", {})[0]
    content = result.get("structuredContent") or {}
    if result.get("isError"):
        return {"ok": False, "code": content.get("code"), "min_budget": content.get("minBudget")}
    budget = content.get("budget") or {}
    return {"ok": True, "requested": budget.get("requested"), "estimated_tokens": budget.get("estimatedTokens"),
            "wire_bytes": budget.get("wireBytes")}


def check_status(attributes, args):
    """Stop before measuring when the server does not serve the expected build or model.
    With --expect-builds the build set is checked there and --expect-build only names the build that must answer"""
    builds = [b.get("buildId") for b in attributes.get("installedBuilds") or []]
    if args.expect_builds:
        if set(builds) != set(args.expect_builds):
            raise RuntimeError(f"cache serves builds {sorted(builds)}, expected {sorted(args.expect_builds)}")
        if args.expect_build and args.expect_build not in args.expect_builds:
            raise RuntimeError(f"--expect-build {args.expect_build} is not in --expect-builds")
    elif args.expect_build and builds != [args.expect_build]:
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
    if args.expect_pack_shas:
        shas = set(pack_files(args.cache).values())
        if shas != set(args.expect_pack_shas):
            raise RuntimeError(f"cache Pack sha256 {sorted(shas)}, expected {sorted(args.expect_pack_shas)}")


def pack_files(cache):
    return {str(p.relative_to(cache)): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(Path(cache).glob("packs/*/*/*.pack"))}


def installed_packs(cache):
    """Every Pack file of the cache: packId, buildId, sha256, chunk count (None when unreadable) and modification time"""
    packs = []
    for path in sorted(Path(cache).glob("packs/*/*/*.pack")):
        connection = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
        try:
            chunks = connection.execute("SELECT count(*) FROM chunks").fetchone()[0]
        except sqlite3.Error:
            chunks = None
        finally:
            connection.close()
        packs.append({"pack_id": path.parent.parent.name, "build_id": path.parent.name,
                      "sha256": hashlib.sha256(path.read_bytes()).hexdigest(), "chunks": chunks,
                      "mtime": datetime.fromtimestamp(path.stat().st_mtime).astimezone().isoformat()})
    return packs


def query_target(project, version, pack_ids):
    """(project, version) to search: the old defaults fill a cache of one packId; more packIds need both named"""
    if len(set(pack_ids)) > 1 and (project is None or version is None):
        raise SystemExit(f"the cache holds packIds {sorted(set(pack_ids))}; pass both --project and --version")
    return project or DEFAULT_TARGET[0], version or DEFAULT_TARGET[1]


def gc_log_arg(run_dir):
    return f"-Xlog:gc*:file={Path(run_dir).resolve()}/gc-%p.log"


def check_jvm_args(jvm_args):
    """stdout is the JSON-RPC channel, so unified logging must go to a file"""
    for arg in jvm_args:
        if arg.startswith("-Xlog") and "file=" not in arg:
            raise SystemExit(f"{arg} would log to stdout, the JSON-RPC channel; give it a file= target or use --gc-log")


GC_PAUSE = re.compile(r"GC\(\d+\) Pause (\w+)(.*) (\d+(?:\.\d+)?)ms\s*$")
GC_CAUSE = re.compile(r" \((.+?)\) \d")
BENCH_FULL_CAUSES = ("Diagnostic Command", "System.gc()")


def gc_summary(text):
    """Pauses, total pause ms and Pause Full by cause from unified GC log lines; judged_full leaves out the Full GCs
    the bench (jcmd GC.run) or an explicit call made (design 5.2 D2-M)"""
    pauses, pause_ms, full = 0, 0.0, {}
    for line in text.splitlines():
        match = GC_PAUSE.search(line)
        if not match:
            continue
        pauses += 1
        pause_ms += float(match.group(3))
        if match.group(1) == "Full":
            cause = GC_CAUSE.match(match.group(2))
            name = cause.group(1) if cause else "unknown"
            full[name] = full.get(name, 0) + 1
    return {"pauses": pauses, "pause_ms": round(pause_ms, 3), "full": sum(full.values()), "full_by_cause": full,
            "judged_full": sum(n for cause, n in full.items() if cause not in BENCH_FULL_CAUSES)}


def p95_bootstrap_ci(by_query, seed, resamples=RESAMPLES):
    """Two-sided 95% percentile interval of p95 with the query as the unit: each resample draws queries and takes
    every repetition of each"""
    if not by_query:
        return None
    rng = random.Random(seed)
    n = len(by_query)
    values = sorted(percentile([ms for _ in range(n) for ms in by_query[rng.randrange(n)]], 0.95)
                    for _ in range(resamples))
    return [values[int(0.025 * resamples)], values[int(0.975 * resamples) - 1]]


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
    check_jvm_args(args.jvm_arg)
    packs = installed_packs(args.cache)
    args.project, args.version = query_target(args.project, args.version, [p["pack_id"] for p in packs])
    block = f"-block{args.block}" if args.block else ""
    run_dir = args.out / f"{datetime.now():%Y%m%d-%H%M%S}-{args.label}{block}"
    run_dir.mkdir(parents=True)
    jvm_args = args.jvm_arg + ([gc_log_arg(run_dir)] if args.gc_log else [])
    started = time.perf_counter()
    server = Server(args.java, args.jar, args.cache, dict(a.split("=", 1) for a in args.env), jvm_args)
    try:
        status = server.wait_ready(args.ready_timeout)
        ready_ms = (time.perf_counter() - started) * 1000
        check_status(status, args)
        default_status = default_budget_status(server)
        max_heap = server.max_heap_bytes()
        # cold first search: before the heap GC and warmup touch the index
        first_search_ms = search(server, rows[0]["query"], args, extra)[1]
        heap_before = server.heap_used_kb()
        for i in range(args.warmup):
            search(server, rows[i % len(rows)]["query"], args, extra)
        rankings, timings, by_query, mismatches = {}, [], [], 0
        rng = random.Random(args.seed)
        for rep in range(args.reps):
            order = rows[:]
            rng.shuffle(order)
            for row in order:
                outcome, millis = search(server, row["query"], args, extra)
                timings.append(millis)
                by_query.append({"key": row["key"], "rep": rep, "ms": millis})
                if rep == 0:
                    rankings[row["key"]] = outcome
                elif outcome["chunks"] != rankings[row["key"]]["chunks"]:
                    mismatches += 1
        heap_after = server.heap_used_kb()
        rss_max = server.rss_max_kb
    finally:
        server.close()
    time_rss = server.time_rss_max_bytes
    per_query = {}
    for call in by_query:
        per_query.setdefault(call["key"], []).append(call["ms"])
    gc = None
    if args.gc_log:
        gc = gc_summary("".join(p.read_text(errors="replace") for p in sorted(run_dir.glob("gc-*.log*"))))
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
        "expect": {"mode": args.expect_mode, "build": args.expect_build, "model_key": args.expect_model_key,
                   "builds": args.expect_builds, "pack_shas": args.expect_pack_shas},
        "target": {"project": args.project, "version": args.version},
        "search_arguments": {"topK": args.top_k, "maxContextTokens": args.max_context_tokens, **extra},
        "reps": args.reps,
        "warmup": args.warmup,
        "jvm_args": jvm_args,
        "max_heap_size_bytes": max_heap,
        "installed_packs": packs,
        "ready_timeout_s": args.ready_timeout,
        "status_default_budget": default_status,
        "env": sorted(a.split("=", 1)[0] for a in args.env),
        "cold_start_ms": {"ready": ready_ms, "first_search": first_search_ms},
        "environment": environment(args, status),
        "latency_ms": {"n": len(timings), "p50": percentile(timings, 0.5), "p95": percentile(timings, 0.95),
                       "max": max(timings), "p95_ci95": p95_bootstrap_ci(list(per_query.values()), args.bootstrap_seed)},
        "bootstrap_seed": args.bootstrap_seed,
        "latency_median_ms_by_query": {key: statistics.median(ms) for key, ms in per_query.items()},
        "gc": gc,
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
    (run_dir / "timings_by_query.json").write_text(json.dumps(by_query) + "\n")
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


# Pooled judging


POOL_DEPTH = 10
# Frozen before any judging (design 7.2)
POOL_THRESHOLDS = {"positive_recall_min": 0.90, "negative_two_max": 0, "negative_relevant_rate_max": 0.10}
POOL_MODEL = "claude-opus-5-5"
# claude-opus-5-5 list price per million tokens, 2026-11; the judge runs on the subscription login, so this is the API equivalent
USD_PER_MTOK = {"input": 4.0, "output": 20.0}
POOL_SYSTEM_PROMPT = (
    "You grade how relevant Spring Boot documentation sections are to a question, using the question's rubric "
    "facts. You have no tools. Reply with one JSON object only."
)
GRADE_RULES = """Grades:
2 = the section holds the basis of a mandatory fact
1 = the section holds the basis of a fact that is not mandatory, or directly relevant support for the answer
0 = unrelated
Grade every section on its own; the order of the sections means nothing.
Reply with exactly one JSON object and nothing else: {"grades": [{"item": 1, "grade": 0}, ...]} with one entry per section."""
# Retrieval method words, on top of the Phase 3 judge rules; lookarounds keep names such as VectorStore
MODE_TERMS = ("retrieval_mode", re.compile(r"(?<![A-Za-z])(?:hybrid|vector|retrieval|bm25)(?![A-Za-z])", re.IGNORECASE),
              "[term]")


def eval_module(name):
    """A module of eval/ (judge, run_case) imported from this checkout"""
    path = str(Path(__file__).resolve().parents[2] / "eval")
    if path not in sys.path:
        sys.path.insert(0, path)
    return importlib.import_module(name)


def pool_normalization():
    return eval_module("judge").NORMALIZATION + [MODE_TERMS]


def normalize_text(text, rules):
    """Text with judge normalization applied and the count of replacements"""
    count = 0
    for _, pattern, replacement in rules:
        text, n = pattern.subn(replacement, text)
        count += n
    return text, count


def pack_sections(pack):
    """section id -> document id, heading and text (chunk contents in order)"""
    with sqlite3.connect(f"file:{pack}?mode=ro", uri=True) as connection:
        sections = {sid: {"document_id": doc, "heading": " > ".join(json.loads(path)), "parts": []}
                    for sid, doc, path in connection.execute("SELECT section_id, document_id, heading_path FROM sections")}
        for sid, content in connection.execute("SELECT section_id, content FROM chunks ORDER BY section_id, ordinal"):
            sections[sid]["parts"].append(content)
    return {sid: {"document_id": s["document_id"], "heading": s["heading"], "text": "\n\n".join(s["parts"])}
            for sid, s in sections.items()}


def collect_pool(runs, depth=POOL_DEPTH):
    """Original qrels and top sections per question over every run, the unjudged (question_id, section_id) pairs,
    and per run the share of top-depth slots outside the original qrels"""
    qrels_by_q, top, unjudged_rate = {}, {}, {}
    for name, report in runs:
        slots = unjudged = 0
        for row in report["queries"]:
            qid = row["question_id"]
            if qrels_by_q.setdefault(qid, row["qrels"]) != row["qrels"]:
                raise SystemExit(f"question {qid} has different qrels in different rows")
            ranked = sections_in_order(row["result"]["sections"])[:depth]
            top.setdefault(qid, set()).update(ranked)
            slots += len(ranked)
            unjudged += sum(s not in row["qrels"] for s in ranked)
        unjudged_rate[name] = unjudged / slots if slots else 0.0
    pairs = sorted((qid, s) for qid, sections in top.items() for s in sections if s not in qrels_by_q[qid])
    return qrels_by_q, top, pairs, unjudged_rate


def pool_controls(qrels_by_q, top, sections, seed):
    """Positives: every grade 2 original pair. Negatives: per question as many as its positives, drawn with the seed
    from sections of other questions' qrels documents, outside its own qrels documents and every top list"""
    rng = random.Random(seed)
    docs = {qid: {sections[s]["document_id"] for s in grades} for qid, grades in qrels_by_q.items()}
    by_doc = {}
    for sid in sorted(sections):
        if sections[sid]["text"]:
            by_doc.setdefault(sections[sid]["document_id"], []).append(sid)
    positives, negatives = [], []
    for qid in sorted(qrels_by_q):
        own = [(qid, s) for s, grade in sorted(qrels_by_q[qid].items()) if grade == 2]
        other_docs = set().union(*(d for o, d in docs.items() if o != qid)) - docs[qid]
        candidates = [s for doc in sorted(other_docs) for s in by_doc.get(doc, [])
                      if s not in qrels_by_q[qid] and s not in top.get(qid, set())]
        if len(candidates) < len(own):
            raise SystemExit(f"question {qid}: {len(candidates)} negative candidates for {len(own)} positives")
        positives += own
        negatives += [(qid, s) for s in rng.sample(candidates, len(own))]
    return positives, negatives


def pool_batches(items, size, seed):
    """Items of one question per batch, shuffled with the seed, split into near-equal batches of at most size,
    batch order shuffled too"""
    rng = random.Random(seed)
    by_question = {}
    for item in items:
        by_question.setdefault(item["question_id"], []).append(item)
    batches = []
    for qid in sorted(by_question):
        group = by_question[qid][:]
        rng.shuffle(group)
        count = -(-len(group) // size)
        batches += [group[i::count] for i in range(count)]
    rng.shuffle(batches)
    return batches


def rubric_facts(rubric):
    """(statement, mandatory) per rubric fact; mandatory items without facts add their criterion"""
    mandatory_items = rubric.get("mandatory") or []
    used = {fact_id for item in mandatory_items for fact_id in item.get("fact_ids") or []}
    facts = [(fact["statement"], fact["fact_id"] in used) for fact in rubric.get("facts") or []]
    facts += [(item["criterion"], True) for item in mandatory_items if not item.get("fact_ids")]
    return facts


def pool_prompt(rubric, batch, sections, rules):
    """Question, rubric facts with the mandatory flag, and the numbered sections; no run, mode or rank"""
    lines = ["Question:", rubric["user_input"], "", "Rubric facts:"]
    lines += [f"- [{'mandatory' if mandatory else 'not mandatory'}] {statement}" for statement, mandatory in rubric_facts(rubric)]
    lines += ["", GRADE_RULES]
    for number, item in enumerate(batch, 1):
        section = sections[item["section_id"]]
        heading, _ = normalize_text(section["heading"], rules)
        text, _ = normalize_text(section["text"], rules)
        lines += ["", f"=== Section {number}: {heading} ===", text]
    return "\n".join(lines) + "\n"


def parse_grades(text, count):
    """Grades 1..count from the judge reply; raises ValueError"""
    text = (text or "").strip()
    start, end = text.find("{"), text.rfind("}")
    if start < 0 or end < start:
        raise ValueError("no JSON object in the reply")
    entries = {entry.get("item"): entry.get("grade") for entry in json.loads(text[start:end + 1]).get("grades") or []}
    if sorted(entries, key=str) != sorted(range(1, count + 1), key=str):
        raise ValueError(f"items {sorted(entries, key=str)} instead of 1..{count}")
    if any(grade not in (0, 1, 2) or isinstance(grade, bool) for grade in entries.values()):
        raise ValueError("grade outside 0, 1, 2")
    return [entries[i] for i in range(1, count + 1)]


def estimate_tokens(text):
    """Same rule as the server budget (utf8-div3-v1)"""
    return -(-len(text.encode()) // 3)


def judge_pass(batches, prompt_of, call, pass_dir, attempts):
    """Grades per (question_id, section_id) for one pass. Each batch reply is kept in pass_dir and reused when its
    items match, so a stopped pass resumes; a batch that fails every attempt stops the pass"""
    pass_dir.mkdir(parents=True, exist_ok=True)
    grades, calls = {}, 0
    for number, batch in enumerate(batches, 1):
        keys = [[item["question_id"], item["section_id"]] for item in batch]
        path = pass_dir / f"batch-{number:03d}.json"
        saved = json.loads(path.read_text()) if path.exists() else None
        if not saved or saved["items"] != keys:
            prompt = prompt_of(batch)
            saved = {"items": keys, "prompt_sha256": hashlib.sha256(prompt.encode()).hexdigest(), "attempts": []}
            for attempt in range(1, attempts + 1):
                calls += 1
                text, usage, error = call(prompt, f"{pass_dir.name}-b{number}-a{attempt}")
                if error is None:
                    try:
                        saved["grades"] = parse_grades(text, len(batch))
                    except (ValueError, AttributeError, TypeError) as problem:
                        error = f"unreadable reply: {problem}"
                saved["attempts"].append({"usage": usage, "error": error})
                if "grades" in saved:
                    break
            if "grades" not in saved:
                raise SystemExit(f"{pass_dir.name} batch {number}: {saved['attempts'][-1]['error']}")
            path.write_text(json.dumps(saved, indent=2) + "\n")
        for (qid, sid), grade in zip(keys, saved["grades"]):
            grades[(qid, sid)] = grade
    return grades, calls


def majority(grades):
    """The grade two of three passes gave; three different grades give the middle one"""
    return max(set(grades), key=grades.count) if len(set(grades)) < len(grades) else sorted(grades)[1]


def cohen_kappa(a, b, labels=(0, 1, 2)):
    n = len(a)
    if not n:
        return None
    observed = sum(x == y for x, y in zip(a, b)) / n
    expected = sum((a.count(label) / n) * (b.count(label) / n) for label in labels)
    return (observed - expected) / (1 - expected) if expected < 1 else 1.0


def calibration(final, positives, negatives):
    pos = [final[p] for p in positives]
    neg = [final[n] for n in negatives]
    result = {"positives": len(pos), "negatives": len(neg),
              "positive_recall": sum(g >= 1 for g in pos) / len(pos) if pos else None,
              "negative_two": sum(g == 2 for g in neg),
              "negative_relevant_rate": sum(g >= 1 for g in neg) / len(neg) if neg else None}
    result["passed"] = (bool(pos) and bool(neg)
                        and result["positive_recall"] >= POOL_THRESHOLDS["positive_recall_min"]
                        and result["negative_two"] <= POOL_THRESHOLDS["negative_two_max"]
                        and result["negative_relevant_rate"] <= POOL_THRESHOLDS["negative_relevant_rate_max"])
    return result


def pool_plan(args):
    """Everything judging needs, without calling the judge: items, rubrics, sections, unjudged rates"""
    runs = [(str(d), json.loads((d / "results.json").read_text())) for d in args.runs]
    rubrics = {}
    for path in args.rubrics:
        rubrics.update({row["question_id"]: row for row in load_jsonl(path)})
    sections = pack_sections(args.pack)
    qrels_by_q, top, pairs, unjudged_rate = collect_pool(runs)
    missing_rubrics = sorted(set(qrels_by_q) - set(rubrics))
    if missing_rubrics:
        raise SystemExit(f"no rubric for {missing_rubrics}")
    positives, negatives = pool_controls(qrels_by_q, top, sections, args.seed)
    items = ([{"question_id": q, "section_id": s, "kind": "pool"} for q, s in pairs]
             + [{"question_id": q, "section_id": s, "kind": "positive"} for q, s in positives]
             + [{"question_id": q, "section_id": s, "kind": "negative"} for q, s in negatives])
    missing_sections = sorted({i["section_id"] for i in items} - set(sections))
    if missing_sections:
        raise SystemExit(f"{len(missing_sections)} sections are not in the Pack, e.g. {missing_sections[0]}")
    return {"runs": runs, "rubrics": rubrics, "sections": sections, "qrels": qrels_by_q, "items": items,
            "pairs": pairs, "positives": positives, "negatives": negatives, "unjudged_rate": unjudged_rate}


def pool_estimate(plan, args, rules):
    """Calls and input tokens of passes 1 and 2, the third pass as a range up to every item disagreeing"""
    per_pass, tokens = [], 0
    for seed in (args.seed + 1, args.seed + 2):
        batches = pool_batches(plan["items"], args.batch_size, seed)
        per_pass.append(len(batches))
        tokens += sum(estimate_tokens(POOL_SYSTEM_PROMPT + pool_prompt(plan["rubrics"][b[0]["question_id"]], b,
                                                                      plan["sections"], rules)) for b in batches)
    third_max = len(pool_batches(plan["items"], args.batch_size, args.seed + 3))
    output = 2 * len(plan["items"]) * 15 + sum(per_pass) * 300
    cost = (tokens * USD_PER_MTOK["input"] + output * USD_PER_MTOK["output"]) / 1e6
    return {"pairs": len(plan["pairs"]), "positives": len(plan["positives"]), "negatives": len(plan["negatives"]),
            "items": len(plan["items"]), "questions": len({i["question_id"] for i in plan["items"]}),
            "batch_size": args.batch_size, "batches_per_pass": per_pass, "third_pass_calls_max": third_max,
            "calls_two_passes": sum(per_pass), "input_tokens_two_passes": tokens,
            "input_tokens_third_pass_max": tokens // 2, "output_tokens_two_passes_rough": output,
            "usd_two_passes": round(cost, 2), "usd_third_pass_max": round(cost / 2, 2),
            "usd_per_mtok": USD_PER_MTOK, "unjudged_top10_rate": plan["unjudged_rate"]}


def run_pool(args, plan, call, rules):
    """Two blind passes, a third on disagreement, majority, agreement, kappa, calibration and the pooled qrels file"""
    args.out.mkdir(parents=True, exist_ok=True)

    def prompt_of(batch):
        return pool_prompt(plan["rubrics"][batch[0]["question_id"]], batch, plan["sections"], rules)

    judge_dir = args.out / "judge"
    first, calls1 = judge_pass(pool_batches(plan["items"], args.batch_size, args.seed + 1), prompt_of, call,
                               judge_dir / "pass-1", args.attempts)
    second, calls2 = judge_pass(pool_batches(plan["items"], args.batch_size, args.seed + 2), prompt_of, call,
                                judge_dir / "pass-2", args.attempts)
    keys = [(i["question_id"], i["section_id"]) for i in plan["items"]]
    disagreed = [i for i, key in zip(plan["items"], keys) if first[key] != second[key]]
    third, calls3 = judge_pass(pool_batches(disagreed, args.batch_size, args.seed + 3), prompt_of, call,
                               judge_dir / "pass-3", args.attempts)
    final = {key: majority([first[key], second[key]] + ([third[key]] if key in third else [])) for key in keys}
    pooled = {qid: dict(grades) for qid, grades in plan["qrels"].items()}
    for qid, sid in plan["pairs"]:
        if final[(qid, sid)] > 0:
            pooled[qid][sid] = final[(qid, sid)]
    qrels_path = args.out / "pooled-qrels.jsonl"
    qrels_path.write_text("".join(json.dumps({"question_id": q, "qrels": dict(sorted(g.items()))}) + "\n"
                                  for q, g in sorted(pooled.items())))
    with (args.out / "judgments.jsonl").open("w") as out:
        for item, key in zip(plan["items"], keys):
            out.write(json.dumps({**item, "passes": [first[key], second[key]] + ([third[key]] if key in third else []),
                                  "grade": final[key]}) + "\n")
    a, b = [first[k] for k in keys], [second[k] for k in keys]
    check = calibration(final, plan["positives"], plan["negatives"])
    pool_grades = [final[p] for p in plan["pairs"]]
    report = {
        "created": datetime.now().isoformat(), "model": args.model, "seed": args.seed, "batch_size": args.batch_size,
        "runs": {name: hashlib.sha256((Path(name) / "results.json").read_bytes()).hexdigest() for name, _ in plan["runs"]},
        "rubrics": {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in args.rubrics},
        "pack_sha256": hashlib.sha256(args.pack.read_bytes()).hexdigest(),
        "prompt_sha256": hashlib.sha256((POOL_SYSTEM_PROMPT + GRADE_RULES).encode()).hexdigest(),
        "thresholds": POOL_THRESHOLDS,
        "counts": {"pairs": len(plan["pairs"]), "positives": len(plan["positives"]),
                   "negatives": len(plan["negatives"]), "disagreed": len(disagreed),
                   "calls": {"pass-1": calls1, "pass-2": calls2, "pass-3": calls3}},
        "agreement": sum(x == y for x, y in zip(a, b)) / len(keys) if keys else None,
        "kappa": cohen_kappa(a, b),
        "calibration": check,
        "decision_qrels": "pooled" if check["passed"] else "original",
        "pool_grades": {str(g): pool_grades.count(g) for g in (0, 1, 2)},
        "unjudged_top10_rate": plan["unjudged_rate"],
        "pooled_qrels": {"path": str(qrels_path), "sha256": hashlib.sha256(qrels_path.read_bytes()).hexdigest()},
    }
    (args.out / "pool.json").write_text(json.dumps(report, indent=2) + "\n")
    return report


def cmd_pool(args):
    rules = pool_normalization()
    plan = pool_plan(args)
    if args.dry_run:
        print(json.dumps(pool_estimate(plan, args, rules), indent=2))
        return
    if not args.out:
        raise SystemExit("--out is required unless --dry-run")
    judge = eval_module("judge")
    work_root = args.work_root

    def call(prompt, label):
        return judge.call_judge(args, prompt, work_root, label, system_prompt=POOL_SYSTEM_PROMPT)

    report = run_pool(args, plan, call, rules)
    print(json.dumps({k: report[k] for k in ("counts", "agreement", "kappa", "calibration", "decision_qrels",
                                             "pooled_qrels")}, indent=2))


def rescore(report, pooled, qrels_path):
    """The run report scored against other qrels: same rankings, rows and query files, new metrics and summary"""
    missing = sorted({row["question_id"] for row in report["queries"]} - set(pooled))
    if missing:
        raise SystemExit(f"qrels file has no row for {missing}")
    report = json.loads(json.dumps(report))
    for row in report["queries"]:
        row["qrels"] = pooled[row["question_id"]]
        row["metrics"] = query_metrics(row["result"]["sections"], row["qrels"])
    report["summary"] = summarize(report["queries"], report["seed"])
    report["qrels_file"] = {"path": str(qrels_path), "sha256": hashlib.sha256(Path(qrels_path).read_bytes()).hexdigest()}
    return report


def cmd_rescore(args):
    pooled = {row["question_id"]: row["qrels"] for row in load_jsonl(args.qrels)}
    report = rescore(json.loads((args.run / "results.json").read_text()), pooled, args.qrels)
    report["rescored_from"] = str(args.run)
    out = args.out or args.run.parent / f"{args.run.name}-rescored-{args.qrels.stem}"
    out.mkdir(parents=True)
    (out / "results.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    table = markdown(report)
    (out / "summary.md").write_text(table)
    print(out)
    print(table)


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
    r.add_argument("--expect-build", help="the only buildId the cache may serve, or with --expect-builds the one that answers")
    r.add_argument("--expect-model-key", help="search.modelKey (and the Pack's) get_status must report")
    r.add_argument("--expect-pack-sha", help="sha256 every Pack file in the cache must have")
    r.add_argument("--expect-builds", type=lambda v: v.split(","),
                   help="comma-separated buildId set the cache must serve; --expect-build then names the answering build")
    r.add_argument("--expect-pack-shas", type=lambda v: v.split(","), help="comma-separated sha256 set of the cache Packs")
    r.add_argument("--ready-timeout", type=float, default=120, help="seconds to wait for a ready get_status")
    r.add_argument("--gc-log", action="store_true", help="JVM GC log to <run dir>/gc-<pid>.log, counted in results")
    r.add_argument("--require-retrieval", action="store_true", help="fail when a search response has no retrieval object")
    r.add_argument("--env", action="append", default=[], help="extra server environment KEY=VALUE")
    r.add_argument("--jvm-arg", action="append", default=[], help="JVM argument before -jar, recorded in results")
    r.add_argument("--block", help="ABAB block label, recorded in results and the run directory name")
    r.add_argument("--jar", type=Path, required=True)
    r.add_argument("--cache", type=Path, required=True, help="DOCLENS_CACHE with the installed Pack")
    r.add_argument("--label", required=True)
    r.add_argument("--out", type=Path, default=DEFAULT_OUT)
    r.add_argument("--project", help="default spring-boot when the cache holds one packId")
    r.add_argument("--version", help="default 4.1.2 when the cache holds one packId")
    r.add_argument("--top-k", type=int, default=10)
    r.add_argument("--max-context-tokens", type=int, default=16384)
    r.add_argument("--arg", action="append", default=[], help="extra search_docs argument KEY=JSON")
    r.add_argument("--reps", type=int, default=3)
    r.add_argument("--warmup", type=int, default=20)
    r.add_argument("--seed", type=int, default=20261209)
    r.add_argument("--bootstrap-seed", type=int, default=20261215, help="seed of the p95 bootstrap interval")
    r.add_argument("--java", default="java")
    c = sub.add_parser("compare")
    c.add_argument("base", type=Path)
    c.add_argument("other", type=Path)
    c.add_argument("--seed", type=int, default=20261209)
    c.add_argument("--json", type=Path)
    k = sub.add_parser("ranks")
    k.add_argument("base", type=Path)
    k.add_argument("other", type=Path)
    p = sub.add_parser("pool")
    p.add_argument("runs", type=Path, nargs="+", help="run directories with results.json, every mode and select set")
    p.add_argument("--rubrics", type=Path, action="append", required=True, help="later files override earlier ones")
    p.add_argument("--pack", type=Path, required=True, help="Pack file the runs searched, for section text")
    p.add_argument("--out", type=Path, help="pool directory; a rerun reuses its saved batch replies")
    p.add_argument("--dry-run", action="store_true", help="print pairs, controls, batches, calls and token estimate")
    p.add_argument("--batch-size", type=int, default=20)
    p.add_argument("--seed", type=int, default=20261209)
    p.add_argument("--model", default=POOL_MODEL)
    p.add_argument("--claude", default="claude")
    p.add_argument("--timeout", type=int, default=600, help="seconds per judge call")
    p.add_argument("--attempts", type=int, default=2, help="calls per batch before the pass stops")
    p.add_argument("--work-root", type=Path, default=Path(tempfile.gettempdir()) / "doclens-pool-judge",
                   help="fresh judge directories, outside the home directory")
    w = sub.add_parser("rescore")
    w.add_argument("run", type=Path, help="run directory with results.json")
    w.add_argument("--qrels", type=Path, required=True, help="jsonl of question_id and qrels, e.g. pooled-qrels.jsonl")
    w.add_argument("--out", type=Path, help="new directory; default <run>-rescored-<qrels stem>")
    return parser.parse_args(argv)


def main(argv=None):
    args = parse_args(argv)
    {"queries": cmd_queries, "split": cmd_split, "en": cmd_en, "run": cmd_run, "compare": cmd_compare, "ranks": cmd_ranks,
     "pool": cmd_pool, "rescore": cmd_rescore}[args.command](args)


if __name__ == "__main__":
    main()
