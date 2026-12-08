"""Pipeline baseline bench: one fixed snapshot, repeated local Builds, forced kills and recovery.

Commands:
  snapshot                       copy the readyRun objects from the doclens bucket into doclens-bench and hash them
  run cold|warm|k1|k2|k3|ke [-n N]  run N attempts and write one result.json per attempt under --out
                                 --jar-dir picks the mounted pipeline.jar, --warm-discard the discarded warm Builds,
                                 --reference the same_pack reference file, --model-dir turns the EMBED stage on
  summary                        median, IQR, CV and order-statistic CI per scenario from the result files

Stdlib only. PostgreSQL through psql in the compose postgres container, S3Mock through plain HTTP.
Raw data lives outside the repository (default ~/doclens-ops/bench/pipeline).
"""
import argparse, hashlib, json, math, os, platform, re, secrets, subprocess, sys, threading, time
import urllib.error, urllib.parse, urllib.request
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
S3 = "http://127.0.0.1:9090"
SOURCE_BUCKET, BUCKET, DB = "doclens", "doclens-bench", "doclens_bench"
PG, APP = "doclens-postgres-1", "doclens-pipeline-1"
URL = "http://127.0.0.1:8080"
PACK_ID = "spring-boot-4.1.2"
TABLES = ("builds", "build_sources", "document_artifacts", "verified_stage_results")
# Spring Batch JobRepository tables of an experiment jar, present only when its schema exists
BATCH_TABLES = ("batch_job_instance", "batch_job_execution", "batch_job_execution_params",
                "batch_job_execution_context", "batch_step_execution", "batch_step_execution_context")
# Session and engine start-up lines: not Build work, left out of unstaged time and lost work
INIT_STAGES = ("ENGINE_INIT", "EMBED_INIT")
STAGE = re.compile(r"stage=(\w+) buildId=(\S+) (start|end ms=(\d+))(.*)")


# ---------- analysis (pure, covered by test_bench.py)

def unstaged_ms(build_ms, ends):
    """Build time not covered by a stage line, start-up stages excluded."""
    return round(build_ms - (sum(ends.values()) - sum(ends.get(s, 0) for s in INIT_STAGES)), 1)


def parse_stages(lines):
    """Stage lines of one Build window: ends {stage: ms}, end details, open stages {stage: start ts}."""
    ends, details, open_ = {}, {}, {}
    for line in lines:
        ts, _, text = line.partition(" ")
        m = STAGE.search(text)
        if not m:
            continue
        stage, _build, kind, ms, rest = m.groups()
        if kind == "start":
            open_[stage] = ts
        else:
            ends[stage] = int(ms)
            details[stage] = dict(re.findall(r"(\w+)=(\S+)", rest))
            open_.pop(stage, None)
    return ends, details, open_


def order_ci(values, tail=0.025):
    """Median CI from order statistics: widest-tail k with P(Binom(n,1/2) < k) <= tail; returns (lo, hi, coverage)."""
    xs, n = sorted(values), len(values)
    cdf, k = 0.0, 0
    while True:
        nxt = cdf + math.comb(n, k) / 2 ** n
        if nxt > tail:
            break
        cdf, k = nxt, k + 1
    if k == 0:
        return None
    return xs[k - 1], xs[n - k], 1 - 2 * cdf


def spearman(ys):
    """Spearman rho between attempt order and values (average ranks for ties)."""
    n = len(ys)
    order = sorted(range(n), key=lambda i: ys[i])
    ranks = [0.0] * n
    i = 0
    while i < n:
        j = i
        while j + 1 < n and ys[order[j + 1]] == ys[order[i]]:
            j += 1
        for t in range(i, j + 1):
            ranks[order[t]] = (i + j) / 2 + 1
        i = j + 1
    xs = list(range(1, n + 1))
    mx, my = sum(xs) / n, sum(ranks) / n
    cov = sum((a - mx) * (b - my) for a, b in zip(xs, ranks))
    var = math.sqrt(sum((a - mx) ** 2 for a in xs) * sum((b - my) ** 2 for b in ranks))
    return cov / var if var else 0.0


def describe(values):
    xs = sorted(values)
    n = len(xs)
    q = lambda p: xs[min(n - 1, max(0, round(p * (n - 1))))]
    mean = sum(xs) / n
    sd = math.sqrt(sum((x - mean) ** 2 for x in xs) / (n - 1)) if n > 1 else 0.0
    med = (xs[(n - 1) // 2] + xs[n // 2]) / 2
    return {"n": n, "median": med, "q1": q(0.25), "q3": q(0.75), "cv": sd / mean if mean else 0.0, "ci": order_ci(xs)}


# ---------- infrastructure

def sh(*args, check=True, env=None, merge=False, **kw):
    r = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT if merge else subprocess.PIPE,
                       text=True, env=env, **kw)
    if check and r.returncode:
        raise RuntimeError(f"{args[:4]} failed: {r.stderr.strip()[-500:]}")
    return r.stdout


class Psql:
    """One long-lived psql session (keeps transactions and locks), results as lists of rows."""

    def __init__(self, db=DB):
        self.p = subprocess.Popen(
            # NOTICE lines arrive on stderr out of order with the stdout marker, so keep only warnings and errors
            ["docker", "exec", "-i", "-e", "PGOPTIONS=-c client_min_messages=warning", PG,
             "psql", "-U", "doclens", "-d", db, "-AtqX", "-v", "ON_ERROR_STOP=1"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1,
        )

    def q(self, sql):
        self.p.stdin.write(sql.strip().rstrip(";") + ";\n\\echo __END__\n")
        self.p.stdin.flush()
        rows = []
        for line in self.p.stdout:
            line = line.rstrip("\n")
            if line == "__END__":
                return rows
            rows.append(line)
        raise RuntimeError("psql ended: " + " | ".join(rows))

    def one(self, sql):
        rows = self.q(sql)
        return rows[0] if rows else None

    def close(self):
        self.p.stdin.close()
        self.p.wait(timeout=10)


def s3(method, key="", bucket=BUCKET, data=None, query=""):
    url = f"{S3}/{bucket}/{urllib.parse.quote(key, safe='/')}" + (f"?{query}" if query else "")
    req = urllib.request.Request(url, data=data, method=method)
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read()


def s3_keys(prefix, bucket=BUCKET):
    keys, token = [], None
    while True:
        query = "list-type=2&prefix=" + urllib.parse.quote(prefix, safe="")
        if token:
            query += "&continuation-token=" + urllib.parse.quote(token, safe="")
        xml = s3("GET", bucket=bucket, query=query).decode()
        keys += [html_unescape(k) for k in re.findall(r"<Key>(.*?)</Key>", xml)]
        m = re.search(r"<NextContinuationToken>(.*?)</NextContinuationToken>", xml)
        if not m:
            return keys
        token = html_unescape(m.group(1))


def html_unescape(s):
    return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", '"').replace("&apos;", "'")


def logs():
    return sh("docker", "logs", "-t", APP, merge=True).splitlines()


def cgroup(name):
    return sh("docker", "exec", APP, "cat", f"/sys/fs/cgroup/{name}", check=False).strip()


def cpu_usec():
    m = re.search(r"usage_usec (\d+)", cgroup("cpu.stat"))
    return int(m.group(1)) if m else None


def wait_health(timeout=180):
    started = time.perf_counter()
    while time.perf_counter() - started < timeout:
        try:
            with urllib.request.urlopen(URL + "/actuator/health", timeout=2) as r:
                if json.loads(r.read()).get("status") == "UP":
                    return time.perf_counter() - started
        except (urllib.error.URLError, ConnectionError, OSError, ValueError):
            pass
        time.sleep(0.1)
    raise RuntimeError("pipeline not healthy: " + "\n".join(logs()[-20:]))


class Bench:
    def __init__(self, out, jar_dir=None, model_dir=None):
        self.out = out
        self.snap = out / "snapshot"
        self.jar_dir = (jar_dir or ROOT / "pipeline/build/libs").resolve()
        if not (self.jar_dir / "pipeline.jar").is_file():
            raise RuntimeError(f"no pipeline.jar in {self.jar_dir}")
        self.token = secrets.token_urlsafe(32)
        self.env = dict(os.environ, BENCH_CALLER_TOKENS="scheduler:" + hashlib.sha256(self.token.encode()).hexdigest(),
                        BENCH_JAR_DIR=str(self.jar_dir))
        # EMBED on: the model folder is mounted read-only and a second override file adds the settings
        self.model_dir = model_dir.resolve() if model_dir else None
        if self.model_dir:
            if not (self.model_dir / "onnx/model.onnx").is_file():
                raise RuntimeError(f"no onnx/model.onnx in {self.model_dir}")
            self.env["BENCH_MODEL_DIR"] = str(self.model_dir)
        self.admin = Psql("doclens")
        self.db = None

    def compose(self, *args):
        files = ["-f", str(ROOT / "compose.yaml"), "-f", str(HERE / "compose.bench.yaml")]
        if self.model_dir:
            files += ["-f", str(HERE / "compose.bench-embed.yaml")]
        return sh("docker", "compose", "-p", "doclens", *files, *args, env=self.env, cwd=ROOT)

    # ----- snapshot

    def snapshot(self):
        ready_key = next(k for k in s3_keys("manifests/", SOURCE_BUCKET) if k.endswith("/ready-run.json"))
        ready_bytes = s3("GET", ready_key, SOURCE_BUCKET)
        ready = json.loads(ready_bytes)
        refs = {p["objectRef"]["objectKey"]: p["objectRef"]["contentHash"] for p in ready["protectedObjects"]}
        try:
            s3("PUT", bucket=BUCKET)
        except urllib.error.HTTPError as e:
            if e.code != 409:
                raise
        lines = []
        for key in sorted(refs) + [ready_key]:
            body = s3("GET", key, SOURCE_BUCKET)
            digest = "sha256:" + hashlib.sha256(body).hexdigest()
            if key in refs and refs[key] != digest:
                raise RuntimeError(f"{key}: {digest} != readyRun {refs[key]}")
            s3("PUT", key, data=body)
            if hashlib.sha256(s3("GET", key)).hexdigest() != digest[7:]:
                raise RuntimeError(f"{key}: copy differs")
            lines.append(f"{digest[7:]}  {key}")
        self.snap.mkdir(parents=True, exist_ok=True)
        sums = "\n".join(lines) + "\n"
        (self.snap / "SHA256SUMS").write_text(sums)
        (self.snap / "ready-run.json").write_bytes(ready_bytes)
        total = hashlib.sha256(sums.encode()).hexdigest()
        (self.snap / "snapshot.json").write_text(json.dumps(
            {"source": f"s3mock {SOURCE_BUCKET}", "bucket": BUCKET, "readyRunKey": ready_key,
             "objects": len(lines), "sha256sums_sha256": total, "copiedAt": datetime.now().isoformat()}, indent=2))
        print(f"{len(lines)} objects, SHA256SUMS sha256 {total}")

    # ----- reset

    def ensure_db(self):
        if not self.admin.one(f"select 1 from pg_database where datname = '{DB}'"):
            self.admin.q(f"create database {DB}")
        if self.db is None:
            self.db = Psql(DB)

    def others_running(self):
        names = sh("docker", "ps", "--format", "{{.Names}}").split()
        busy = [n for n in names if "scheduler" in n or "collector" in n]
        if busy:
            raise RuntimeError(f"stop these first: {busy}")

    def clear_packs(self):
        for key in s3_keys("packs/"):
            s3("DELETE", key)

    def app_backends(self, where="true"):
        return int(self.admin.one(
            f"select count(*) from pg_stat_activity where datname = '{DB}' and backend_type = 'client backend' "
            f"and application_name <> 'psql' and {where}"))

    def cold_reset(self):
        self.others_running()
        self.compose("rm", "-sf", "pipeline")
        self.ensure_db()
        self.db.q("drop schema if exists pipeline cascade")
        self.db.q("drop schema if exists batch cascade")
        self.clear_packs()
        if self.app_backends():
            raise RuntimeError("pipeline backends left after cold reset")
        self.admin.q("checkpoint")

    def warm_reset(self):
        self.others_running()
        self.db.q("truncate " + ", ".join(f"pipeline.{t}" for t in TABLES) + " cascade")
        if self.has_batch():
            self.db.q("truncate " + ", ".join(f"batch.{t}" for t in BATCH_TABLES) + " cascade")
        self.clear_packs()
        sh("docker", "exec", APP, "rm", "-rf", "/tmp/doclens/packs")
        if self.app_backends("state <> 'idle'"):
            raise RuntimeError("busy pipeline backends after warm reset")
        self.admin.q("checkpoint")

    def start_cold(self):
        started = time.perf_counter()
        self.compose("up", "-d", "--no-deps", "pipeline")
        wait_health()
        return time.perf_counter() - started

    # ----- one Build

    def body(self):
        hash_ = next(m.group(1) for line in logs() if (m := re.search(r"processing config (sha256:[0-9a-f]{64})", line)))
        req = json.loads((self.snap / "ready-run.json").read_text())
        req.pop("createdAt", None)
        req.update(requestId="00000000-0000-4000-8000-000000000001", traceId="00000000-0000-4000-8000-000000000002",
                   processingConfigHash=hash_, modelChecksum=None, activationMode="AUTO",
                   requestedAt="2026-12-07T00:00:00Z")
        for p in req["projections"]:
            p.update(expectedPublicationSequence=0, activationApprovalId=None)
        data = json.dumps(req, separators=(",", ":")).encode()
        return data, hash_

    def post(self, data):
        req = urllib.request.Request(URL + "/internal/v1/processing-jobs", data=data, method="POST", headers={
            "Authorization": "Bearer " + self.token, "Content-Type": "application/json"})
        started = time.perf_counter()
        try:
            with urllib.request.urlopen(req, timeout=900) as r:
                return (time.perf_counter() - started) * 1000, r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            return (time.perf_counter() - started) * 1000, e.code, e.read().decode()
        except (urllib.error.URLError, ConnectionError, OSError) as e:
            return (time.perf_counter() - started) * 1000, None, repr(e)

    def has_vectors(self):
        return self.db.one("select to_regclass('pipeline.chunk_vectors') is not null") == "t"

    def has_batch(self):
        return self.db.one("select to_regclass('batch.batch_job_instance') is not null") == "t"

    def db_state(self):
        rows = {t: int(self.db.one(f"select count(*) from pipeline.{t}")) for t in TABLES}
        if self.has_vectors():
            rows["chunk_vectors"] = int(self.db.one("select count(*) from pipeline.chunk_vectors"))
        if self.has_batch():
            rows.update({t: int(self.db.one(f"select count(*) from batch.{t}")) for t in BATCH_TABLES})
            rows["batch_bytes"] = int(self.db.one(
                "select " + " + ".join(f"pg_total_relation_size('batch.{t}')" for t in BATCH_TABLES)))
        rows["chunks"] = int(self.db.one(
            "select coalesce(sum(jsonb_array_length(s->'chunks')), 0) from pipeline.document_artifacts, "
            "jsonb_array_elements(pack_document_json::jsonb->'sections') s") or 0)
        b = self.db.q("select build_id, status, coalesce(publication_sequence::text, ''), coalesce(pack_logical_sha256, '') "
                      "from pipeline.builds order by created_at")
        return rows, [dict(zip(("buildId", "status", "publicationSequence", "packLogicalSha256"), r.split("|"))) for r in b]

    def build(self, data, cold=False):
        """POST one Build in the running container and collect its metrics."""
        n_before = len(logs())
        lsn = self.admin.one("select pg_current_wal_lsn()")
        ckpt = self.admin.one("select num_timed + num_requested from pg_stat_checkpointer")
        cpu = cpu_usec()
        ms, status, receipt = self.post(data)
        cpu_after = cpu_usec()
        wal = int(float(self.admin.one(f"select pg_wal_lsn_diff(pg_current_wal_lsn(), '{lsn}')")))
        ckpt_after = self.admin.one("select num_timed + num_requested from pg_stat_checkpointer")
        window = logs()[n_before:]
        ends, details, _ = parse_stages(window)
        rows, builds = self.db_state()
        r = {"build_ms": round(ms, 1), "http": status, "stages": ends, "stage_details": details,
             "unstaged_ms": unstaged_ms(ms, ends),
             "cpu_ms": (cpu_after - cpu) / 1000 if cpu is not None and cpu_after is not None else None,
             "wal_bytes": wal, "checkpoints_during": int(ckpt_after) - int(ckpt), "rows": rows, "builds": builds,
             "nondeterminism": sum("StageNondeterminismException" in l for l in window)}
        if status != 200:
            r["receipt"] = receipt[-2000:]
        if cold:
            r["memory_peak_bytes"] = int(cgroup("memory.peak") or 0) or None
            gc = sh("docker", "exec", APP, "cat", "/tmp/gc.log", check=False)
            after = [int(x) for x in re.findall(r"Pause.*?\d+M->(\d+)M\(", gc)]
            r["heap_after_gc_max_mb"] = max(after) if after else None
        return r

    # ----- scenarios

    def versions(self, config_hash, data):
        jar = self.jar_dir / "pipeline.jar"
        return {"jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
                "image": sh("docker", "inspect", "-f", "{{.Image}}", APP).strip(),
                "docker": sh("docker", "version", "-f", "{{.Server.Version}}").strip(),
                "macos": platform.mac_ver()[0], "processingConfigHash": config_hash,
                "body_sha256": hashlib.sha256(data).hexdigest(),
                "snapshot": json.loads((self.snap / "snapshot.json").read_text())["sha256sums_sha256"]}

    def cold(self):
        self.cold_reset()
        startup = self.start_cold()
        data, h = self.body()
        r = self.build(data, cold=True)
        r.update(startup_s=round(startup, 2), meta=self.versions(h, data))
        return r

    def warm(self, data):
        self.warm_reset()
        return self.build(data)

    def kill(self, point):
        self.cold_reset()
        startup = self.start_cold()
        data, h = self.body()
        n_before = len(logs())
        follow = subprocess.Popen(["docker", "logs", "-f", "--tail", "0", APP], stdout=subprocess.PIPE,
                                  stderr=subprocess.STDOUT, text=True, bufsize=1)
        first = {}
        poster = threading.Thread(target=lambda: first.update(zip(("ms", "http", "receipt"), self.post(data))))
        poster.start()
        hit, lock = {}, None
        # EMBED on CPU takes minutes, so the kill points wait longer with a model
        deadline = time.monotonic() + (1200 if self.model_dir else 300)
        if point == "k1":
            while time.monotonic() < deadline:
                n = int(self.db.one("select count(*) from pipeline.document_artifacts") or 0) if self.schema_ready() else 0
                if n >= 45:
                    break
                time.sleep(0.1)
        elif point == "k2":
            # The start line comes before PackWriter.create, so wait until the temp Pack file exists
            for line in follow.stdout:
                if "stage=PACK_WRITE" in line and " start" in line:
                    break
            seen = time.perf_counter()
            while time.perf_counter() - seen < 5:
                found = sh("docker", "exec", APP, "find", "/tmp/doclens", "-name", "*.pack.tmp", check=False).split()
                if found:
                    hit.update(tmp_seen_after_start_ms=round((time.perf_counter() - seen) * 1000, 1), tmp_path=found[0])
                    break
        elif point == "ke":
            # Half of the DONE documents have vectors: EMBED is running and PARSE_CHUNK is over
            while time.monotonic() < deadline:
                if self.schema_ready() and self.has_vectors() and self.db.one(
                        "select count(distinct document_id) > 0 and count(distinct document_id) * 2 >= "
                        "(select count(*) from pipeline.document_artifacts where outcome = 'DONE') "
                        "from pipeline.chunk_vectors") == "t":
                    break
                time.sleep(0.05)
        elif point == "k3":
            lock = Psql(DB)
            while time.monotonic() < deadline:
                if self.schema_ready() and self.db.one("select status from pipeline.builds") == "SEALED":
                    break
                time.sleep(0.05)
            bid = self.db.one("select build_id from pipeline.builds")
            lock.q("set idle_in_transaction_session_timeout = '8s'")
            lock.q("begin")
            hit["locked_status"] = lock.one(f"select status from pipeline.builds where build_id = '{bid}' for no key update")
            lock_pid = lock.one("select pg_backend_pid()")
            while time.monotonic() < deadline:
                packs = [k for k in s3_keys(f"packs/{PACK_ID}/{bid}/") if k.endswith(".pack")]
                blocked = int(self.admin.one(
                    f"select count(*) from pg_stat_activity where {lock_pid} = any(pg_blocking_pids(pid))"))
                if packs and blocked:
                    hit.update(s3_pack=packs, blocked_by_lock=blocked)
                    break
                time.sleep(0.05)
        sh("docker", "kill", "-s", "KILL", APP, check=False)
        follow.kill()
        poster.join(timeout=30)
        kill_ts = sh("docker", "inspect", "-f", "{{.State.FinishedAt}}", APP).strip()
        window = logs()[n_before:]
        if lock:
            hit["canceling_statement"] = sum("canceling statement" in l for l in window)
            lock.q("rollback")
            lock.close()
        for _ in range(100):
            if not self.app_backends():
                break
            time.sleep(0.1)
        hit["app_backends_after_kill"] = self.app_backends()
        rows, builds = self.db_state() if self.schema_ready() else ({}, [])
        hit.update(rows=rows, builds=builds,
                   last_artifact_at=self.db.one("select max(created_at) from pipeline.document_artifacts") if self.schema_ready() else None)
        if point == "k2":
            tmp = self.out / "tmp-k2-packs"
            sh("rm", "-rf", str(tmp))
            sh("docker", "cp", f"{APP}:/tmp/doclens", str(tmp), check=False)
            hit["pack_tmp_files"] = len(list(tmp.rglob("*.pack.tmp"))) if tmp.exists() else 0
            sh("rm", "-rf", str(tmp))
        hit["hit"] = {
            "k1": hit["rows"].get("document_artifacts", 0) >= 45 and builds and builds[0]["status"] == "RUNNING",
            "k2": hit.get("pack_tmp_files", 0) > 0,
            "ke": 0 < hit["rows"].get("chunk_vectors", 0) < hit["rows"].get("chunks", 0)
                  and bool(builds) and builds[0]["status"] == "RUNNING",
            "k3": bool(hit.get("s3_pack")) and bool(hit.get("blocked_by_lock")) and not hit.get("canceling_statement")
                  and builds and builds[0]["status"] == "SEALED",
        }[point]
        before_ends, _, in_flight = parse_stages(window)
        restart = time.perf_counter()
        sh("docker", "start", APP)
        restart_health = wait_health()
        again = self.build(data)
        recovery = time.perf_counter() - restart
        engine = sum(again["stages"].get(s, 0) for s in INIT_STAGES)
        # Lost work counts the redo time of stages that had finished before the kill (adopted Pack = 0)
        redone = {s: again["stages"][s] for s in before_ends if again["stages"].get(s) and s not in INIT_STAGES}
        lost_in_flight = {s: ms_between(ts, kill_ts) for s, ts in in_flight.items()}
        if point == "k1" and hit.get("last_artifact_at"):
            lost_in_flight["PARSE_CHUNK"] = ms_between(hit["last_artifact_at"], kill_ts)
        orphans = sh("docker", "exec", APP, "find", "/tmp/doclens", "-name", "*.pack.tmp", check=False).split()
        return {"startup_s": round(startup, 2), "meta": self.versions(h, data), "first": {k: v for k, v in first.items() if k != "receipt"},
                "kill_ts": kill_ts, "hit": hit, "before_stages": before_ends, "in_flight": in_flight,
                "reprocess": again, "reprocess_build_ms_ex_engine": round(again["build_ms"] - engine, 1),
                "restart_health_s": round(restart_health, 2), "recovery_s": round(recovery, 2),
                "lost_work_ms": round(sum(redone.values()) + sum(lost_in_flight.values()), 1),
                "lost_detail": {"redone": redone, "in_flight": lost_in_flight}, "orphan_pack_tmp": len(orphans)}

    def schema_ready(self):
        return self.db.one("select to_regclass('pipeline.document_artifacts') is not null") == "t"


def iso(ts):
    """Docker/PG timestamp with up to nanoseconds into an aware datetime."""
    ts = ts.replace(" ", "T").replace("Z", "+00:00")
    m = re.match(r"(.*?\.\d{1,6})\d*(.*)", ts)
    if m:
        ts = m.group(1) + m.group(2)
    if re.search(r"[+-]\d\d$", ts):
        ts += ":00"
    return datetime.fromisoformat(ts)


def ms_between(a, b):
    return round((iso(b) - iso(a)).total_seconds() * 1000, 1)


def save(out, scenario, i, result):
    d = out / "runs" / f"{datetime.now():%Y%m%dT%H%M%S}-{scenario}-{i}"
    d.mkdir(parents=True)
    result.update(scenario=scenario, attempt=i)
    (d / "result.json").write_text(json.dumps(result, indent=2, ensure_ascii=False))
    (d / "pipeline.log").write_text("\n".join(logs()) + "\n")
    print(d)
    return d


PRIMARY = {"cold": "build_ms", "warm": "build_ms", "k1": "reprocess_build_ms_ex_engine",
           "k2": "reprocess_build_ms_ex_engine", "k3": "reprocess_build_ms_ex_engine",
           "ke": "reprocess_build_ms_ex_engine"}


def summary(out):
    groups = {}
    for f in sorted((out / "runs").glob("*/result.json")):
        r = json.loads(f.read_text())
        if not r.get("discard") and r.get("hit", {}).get("hit", True):
            groups.setdefault(r["scenario"], []).append(r)
    print("| scenario | metric | n | median | IQR | CV | CI (coverage) |\n|---|---|---|---|---|---|---|")
    for sc, rs in groups.items():
        ys = [r[PRIMARY[sc]] for r in rs]
        dropped = 0
        while sc == "warm" and len(ys) > 3 and dropped < 3 and abs(spearman(ys)) > 0.5:
            ys, dropped = ys[1:], dropped + 1
        d = describe(ys)
        ci = f"[{d['ci'][0]}, {d['ci'][1]}] ({d['ci'][2]:.3f})" if d["ci"] else "n too small"
        print(f"| {sc} | {PRIMARY[sc]} | {d['n']} | {d['median']} | {d['q1']}–{d['q3']} | {d['cv']:.3f} | {ci} |"
              + (f" dropped {dropped}" if dropped else ""))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("command", choices=["snapshot", "run", "summary"])
    ap.add_argument("scenario", nargs="?", choices=["cold", "warm", "k1", "k2", "k3", "ke"])
    ap.add_argument("-n", type=int, default=1)
    ap.add_argument("--out", type=Path, default=Path.home() / "doclens-ops/bench/pipeline")
    ap.add_argument("--jar-dir", type=Path, help="directory with the pipeline.jar to mount (default pipeline/build/libs)")
    ap.add_argument("--warm-discard", type=int, default=1, help="warm Builds discarded after the priming cold Build")
    ap.add_argument("--reference", type=Path, help="same_pack reference file (default <out>/reference.json)")
    ap.add_argument("--model-dir", type=Path, help="embedding model folder (onnx/model.onnx, tokenizer.json): EMBED on")
    a = ap.parse_args()
    if a.command == "summary":
        return summary(a.out)
    if a.scenario == "ke" and not a.model_dir:
        ap.error("ke needs --model-dir")
    b = Bench(a.out, a.jar_dir, a.model_dir)
    if a.command == "snapshot":
        return b.snapshot()
    reference = a.reference or a.out / "reference.json"
    if a.scenario == "warm":
        prime = b.cold()
        save(a.out, "warm", 0, dict(prime, discard="prime cold Build"))
        data, _ = b.body()
        for k in range(1, a.warm_discard + 1):
            save(a.out, "warm", f"d{k}", dict(b.warm(data), discard=f"warm Build {k} of {a.warm_discard} discarded"))
    for i in range(1, a.n + 1):
        if a.scenario == "cold":
            r = b.cold()
        elif a.scenario == "warm":
            r = b.warm(data)
        else:
            r = b.kill(a.scenario)
        builds = (r.get("reprocess") or r)["builds"]
        sha = builds[-1]["packLogicalSha256"] if builds else ""
        if not reference.exists() and sha:
            reference.write_text(json.dumps({"packLogicalSha256": sha}))
        r["same_pack"] = bool(sha) and json.loads(reference.read_text())["packLogicalSha256"] == sha
        save(a.out, a.scenario, i, r)


if __name__ == "__main__":
    sys.exit(main())
