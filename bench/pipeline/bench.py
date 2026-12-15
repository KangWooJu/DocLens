"""Pipeline baseline bench: one fixed snapshot, repeated local Builds, forced kills and recovery.

Commands:
  snapshot                       copy the readyRun objects from the doclens bucket into doclens-bench and hash them
  snapshot export|import --dir D export doclens-bench objects into a new folder D with SHA256SUMS, or check D and load it
  run cold|warm|k1|k2|k2b|k3|k3w|k4|ke [-n N | --hits H]
                                 run N attempts (or until H hits, at most --max-attempts) and write one result.json each
                                 --jar-dir picks the mounted pipeline.jar, --warm-discard the discarded warm Builds,
                                 --reference the same_pack reference file, --model-dir turns the EMBED stage on,
                                 --cpus the pipeline CPU limit, --build-timeout the Build request wait
  isolated up|down --project P   start or remove an isolated project P (doclens-p5det* only) on other host ports
  determinism --project P --dir D  fresh isolated project, import D, one cold Build, compare, remove the project
  summary                        median, IQR, CV and order-statistic CI per scenario from the result files

--project picks the compose project (default doclens, the dev project, which this bench never stops or wipes).

Stdlib only. PostgreSQL through psql in the compose postgres container, S3Mock through plain HTTP.
Raw data lives outside the repository (default ~/doclens-ops/bench/pipeline).
"""
import argparse, hashlib, json, math, os, platform, re, secrets, subprocess, sys, threading, time
import urllib.error, urllib.parse, urllib.request
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SOURCE_BUCKET, BUCKET, DB = "doclens", "doclens-bench", "doclens_bench"
DEV_PROJECT = "doclens"
# Isolated projects only: the dev project holds the real doclens bucket and the bench snapshot
ISOLATED = re.compile(r"doclens-p5det[a-z0-9-]*")
DEV_PORTS = {"pg": 5432, "s3": 9090, "app": 8080}
ISOLATED_PORTS = {"pg": 15432, "s3": 19090, "app": 18080}
MIN_COMPOSE = "2.24.4"  # ports: !override
# Set by use_project
PROJECT, PORTS, PG, APP, S3MOCK, S3, URL = None, None, None, None, None, None, None
PACK_ID = "spring-boot-4.1.2"
TABLES = ("builds", "build_sources", "document_artifacts", "verified_stage_results")
# Spring Batch JobRepository tables of an experiment jar, present only when its schema exists
BATCH_TABLES = ("batch_job_instance", "batch_job_execution", "batch_job_execution_params",
                "batch_job_execution_context", "batch_step_execution", "batch_step_execution_context")
# Session and engine start-up lines: not Build work, left out of unstaged time and lost work
INIT_STAGES = ("ENGINE_INIT", "EMBED_INIT")
STAGE = re.compile(r"stage=(\w+) buildId=(\S+) (start|end ms=(\d+))(.*)")
SIGNAL_TIMEOUT_S = 60
# Kill this long after the log signal, so the first S3 call is already waiting on the paused S3Mock
KILL_AFTER_SIGNAL_S = 1.0
KILL_WITHIN_MS = 5000
LOCK_IDLE_S = 8
# EMBED midpoint by work, used by ke and the docker stats sample: half of the DONE documents have vectors
HALF_EMBEDDED = ("select count(distinct document_id) > 0 and count(distinct document_id) * 2 >= "
                 "(select count(*) from pipeline.document_artifacts where outcome = 'DONE') from pipeline.chunk_vectors")
S3_ERROR = re.compile(r"S3Exception|SdkClientException|Unable to execute HTTP request|SocketTimeoutException")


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


def mem_bytes(usage):
    """Used bytes of a docker stats MemUsage cell such as '1.5GiB / 4GiB', or None."""
    m = re.match(r"\s*([\d.]+)\s*([kKMGT]?)(i?)B\b", usage or "")
    if not m:
        return None
    return round(float(m.group(1)) * (1024 if m.group(3) else 1000) ** "BKMGT".index(m.group(2).upper() or "B"))


def check_project(name):
    """True for an isolated project, False for the dev project, ValueError for anything else."""
    if name == DEV_PROJECT:
        return False
    if not ISOLATED.fullmatch(name):
        raise ValueError(f"project {name!r}: only {DEV_PROJECT} or doclens-p5det*")
    return True


def version_at_least(version, minimum=MIN_COMPOSE):
    parse = lambda v: tuple(int(x) for x in re.findall(r"\d+", v)[:3])
    return parse(version) >= parse(minimum)


def owned_volumes(project, rows):
    """Volume names from 'name<TAB>compose project label' rows that carry this project's label and name prefix."""
    pairs = (row.split("\t", 1) for row in rows if "\t" in row)
    return [name for name, label in pairs if label == project and name.startswith(project + "_")]


def stage_start(stage):
    return re.compile(rf"stage={stage} buildId=\S+ start\b")


def s3_counts(keys):
    return {"objects": len(keys), "packs": sum(k.endswith(".pack") for k in keys),
            "publications": sum("/publications/" in k for k in keys)}


def safe_key(key):
    if key.startswith("/") or ".." in key.split("/"):
        raise ValueError(f"unsafe object key {key!r}")
    return key


def read_sums(folder):
    """(sha256 hex, key) pairs of folder/SHA256SUMS, each checked against folder/objects/<key>."""
    pairs = [line.split("  ", 1) for line in (folder / "SHA256SUMS").read_text().splitlines() if line]
    for digest, key in pairs:
        f = folder / "objects" / safe_key(key)
        if not f.is_file() or hashlib.sha256(f.read_bytes()).hexdigest() != digest:
            raise RuntimeError(f"{key}: missing or differs from SHA256SUMS")
    return pairs


def judge(point, h):
    """Hit rule per kill point (design 5 section 3) from the facts recorded after the kill."""
    builds = h.get("builds") or []
    status = builds[0]["status"] if builds else None
    rows = h.get("rows", {})
    landed = (h.get("kill_after_signal_ms") is not None and h["kill_after_signal_ms"] <= KILL_WITHIN_MS
              and not h.get("s3_errors"))
    after = h.get("s3_after_kill", {})
    k3 = bool(h.get("s3_pack")) and bool(h.get("blocked_by_lock")) and not h.get("canceling_statement") and status == "SEALED"
    return bool({
        "k1": rows.get("document_artifacts", 0) >= 45 and status == "RUNNING",
        "k2": h.get("pack_tmp_files", 0) > 0,
        "ke": 0 < rows.get("chunk_vectors", 0) < rows.get("chunks", 0) and status == "RUNNING",
        "k3": k3,
        "k3w": k3,
        "k2b": status == "SEALED" and landed and after.get("packs") == 0,
        "k4": status == "SUCCEEDED" and landed and after.get("publications") == 0
              and h.get("lock_held_ms", LOCK_IDLE_S * 1000) < LOCK_IDLE_S * 1000,
    }[point])


class Follow:
    """Lines of a stream read in a thread; wait() returns the next line matching a pattern, or None at the deadline."""

    def __init__(self, stream):
        self.lines, self.pos, self.cv = [], 0, threading.Condition()
        threading.Thread(target=self._read, args=(stream,), daemon=True).start()

    def _read(self, stream):
        for line in stream:
            with self.cv:
                self.lines.append(line)
                self.cv.notify_all()

    def wait(self, pattern, timeout=SIGNAL_TIMEOUT_S):
        end = time.monotonic() + timeout
        with self.cv:
            while True:
                while self.pos < len(self.lines):
                    line = self.lines[self.pos]
                    self.pos += 1
                    if pattern.search(line):
                        return line
                left = end - time.monotonic()
                if left <= 0:
                    return None
                self.cv.wait(left)


# ---------- infrastructure

def use_project(project, ports=None):
    global PROJECT, PORTS, PG, APP, S3MOCK, S3, URL
    isolated = check_project(project)
    PORTS = dict(ISOLATED_PORTS if isolated else DEV_PORTS)
    if isolated:
        PORTS.update({k: v for k, v in (ports or {}).items() if v})
    PROJECT = project
    PG, APP, S3MOCK = (f"{project}-{service}-1" for service in ("postgres", "pipeline", "s3mock"))
    S3, URL = f"http://127.0.0.1:{PORTS['s3']}", f"http://127.0.0.1:{PORTS['app']}"


def compose_files(*extra):
    files = [ROOT / "compose.yaml"]
    if PROJECT != DEV_PROJECT:
        files.append(HERE / "compose.isolated.yaml")
    args = []
    for f in files + list(extra):
        args += ["-f", str(f)]
    return args


def port_env(env=None):
    return dict(env or os.environ, BENCH_PG_PORT=str(PORTS["pg"]), BENCH_S3_PORT=str(PORTS["s3"]),
                BENCH_APP_PORT=str(PORTS["app"]))


def compose_version():
    return sh("docker", "compose", "version", "--short").strip()


def isolated(action):
    """Start or remove an isolated project; never the dev project, and only volumes with its label and name prefix."""
    if not check_project(PROJECT):
        raise RuntimeError(f"isolated works only on doclens-p5det* projects, never on {DEV_PROJECT}")
    version = compose_version()
    if not version_at_least(version):
        raise RuntimeError(f"docker compose {version} < {MIN_COMPOSE} (ports: !override)")
    base = ["docker", "compose", "-p", PROJECT, *compose_files()]
    if action == "up":
        sh(*base, "up", "-d", "--wait", "postgres", "s3mock", env=port_env(), cwd=ROOT)
        try:
            s3("PUT", bucket=BUCKET)
        except urllib.error.HTTPError as e:
            if e.code != 409:
                raise
        print(json.dumps({"project": PROJECT, "compose": version, "ports": PORTS}))
        return
    # The bench pipeline runs under the app profile, which down without .env cannot load, so remove it by name
    sh("docker", "rm", "-f", APP, check=False)
    sh(*base, "down", "--remove-orphans", env=port_env(), cwd=ROOT)
    rows = sh("docker", "volume", "ls", "--filter", f"label=com.docker.compose.project={PROJECT}",
              "--format", '{{.Name}}\t{{.Label "com.docker.compose.project"}}').splitlines()
    volumes = owned_volumes(PROJECT, rows)
    print("removing volumes:", volumes)
    if volumes:
        sh("docker", "volume", "rm", *volumes)


def snapshot_export(snap, folder):
    """doclens-bench objects of snap/SHA256SUMS into a new folder: objects/<key>, SHA256SUMS, ready-run.json, snapshot.json."""
    if folder.exists():
        raise RuntimeError(f"{folder} exists; export writes a new folder")
    pairs = [line.split("  ", 1) for line in (snap / "SHA256SUMS").read_text().splitlines() if line]
    for digest, key in pairs:
        body = s3("GET", key)
        if hashlib.sha256(body).hexdigest() != digest:
            raise RuntimeError(f"{key}: bucket object differs from SHA256SUMS")
        f = folder / "objects" / safe_key(key)
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_bytes(body)
    for name in ("SHA256SUMS", "ready-run.json", "snapshot.json"):
        (folder / name).write_bytes((snap / name).read_bytes())
    read_sums(folder)
    print(f"{len(pairs)} objects exported to {folder}")


def snapshot_import(folder, snap):
    """Check folder against its SHA256SUMS, load the objects into doclens-bench of this project, copy the metadata."""
    pairs = read_sums(folder)
    # Keeps the dev metadata safe: an --out with another snapshot needs its own folder
    if (snap / "SHA256SUMS").exists() and (snap / "SHA256SUMS").read_bytes() != (folder / "SHA256SUMS").read_bytes():
        raise RuntimeError(f"{snap} holds another snapshot; use another --out")
    try:
        s3("PUT", bucket=BUCKET)
    except urllib.error.HTTPError as e:
        if e.code != 409:
            raise
    for digest, key in pairs:
        s3("PUT", key, data=(folder / "objects" / key).read_bytes())
        if hashlib.sha256(s3("GET", key)).hexdigest() != digest:
            raise RuntimeError(f"{key}: copy differs")
    snap.mkdir(parents=True, exist_ok=True)
    for name in ("SHA256SUMS", "ready-run.json", "snapshot.json"):
        (snap / name).write_bytes((folder / name).read_bytes())
    print(f"{len(pairs)} objects imported into {PROJECT} {BUCKET}")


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
    def __init__(self, out, jar_dir=None, model_dir=None, embed_mem="3g", threads=4, cpus=4, build_timeout=900):
        self.out = out
        self.snap = out / "snapshot"
        self.jar_dir = (jar_dir or ROOT / "pipeline/build/libs").resolve()
        if not (self.jar_dir / "pipeline.jar").is_file():
            raise RuntimeError(f"no pipeline.jar in {self.jar_dir}")
        self.token = secrets.token_urlsafe(32)
        self.env = dict(os.environ, BENCH_CALLER_TOKENS="scheduler:" + hashlib.sha256(self.token.encode()).hexdigest(),
                        BENCH_JAR_DIR=str(self.jar_dir), BENCH_CPUS=str(cpus))
        self.build_timeout = build_timeout
        # Recorded in every result
        self.settings = {"cpus": cpus, "threads": threads, "timeout": build_timeout}
        # EMBED on: the model folder is mounted read-only and a second override file adds the settings
        self.model_dir = model_dir.resolve() if model_dir else None
        if self.model_dir:
            if not (self.model_dir / "onnx/model.onnx").is_file():
                raise RuntimeError(f"no onnx/model.onnx in {self.model_dir}")
            self.env.update(BENCH_MODEL_DIR=str(self.model_dir), BENCH_EMBED_MEM=embed_mem,
                            BENCH_EMBED_THREADS=str(threads))
        self.env = port_env(self.env)
        self.admin = Psql("doclens")
        self.db = None

    def compose(self, *args):
        extra = [HERE / "compose.bench.yaml"] + ([HERE / "compose.bench-embed.yaml"] if self.model_dir else [])
        return sh("docker", "compose", "-p", PROJECT, *compose_files(*extra), *args, env=self.env, cwd=ROOT)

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
            with urllib.request.urlopen(req, timeout=self.build_timeout) as r:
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
        done, sample = threading.Event(), {}
        sampler = threading.Thread(target=self.embed_sample, args=(done, sample), daemon=True)
        if self.model_dir:
            sampler.start()
        ms, status, receipt = self.post(data)
        done.set()
        if self.model_dir:
            sampler.join(timeout=30)
        stats = [dict(zip(("name", "cpu", "mem"), row.split("\t"))) for row in sample.get("rows", [])]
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
             "nondeterminism": sum("StageNondeterminismException" in l for l in window), **self.settings,
             "embed_mem": next((mem_bytes(s.get("mem")) for s in stats if s.get("name") == APP), None),
             "embed_stats": stats or None}
        if status != 200:
            r["receipt"] = receipt[-2000:]
        if cold:
            r["memory_peak_bytes"] = int(cgroup("memory.peak") or 0) or None
            gc = sh("docker", "exec", APP, "cat", "/tmp/gc.log", check=False)
            after = [int(x) for x in re.findall(r"Pause.*?\d+M->(\d+)M\(", gc)]
            r["heap_after_gc_max_mb"] = max(after) if after else None
        return r

    def embed_sample(self, done, sample):
        """One docker stats --no-stream of every container at the EMBED midpoint by work (HALF_EMBEDDED, polled each second)."""
        db = Psql(DB)
        try:
            while not done.wait(1):
                if db.one("select to_regclass('pipeline.chunk_vectors') is not null") == "t" and db.one(HALF_EMBEDDED) == "t":
                    sample["rows"] = sh("docker", "stats", "--no-stream", "--format",
                                        "{{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}", check=False).splitlines()
                    return
        except RuntimeError:
            pass
        finally:
            db.close()

    # ----- scenarios

    def versions(self, config_hash, data):
        jar = self.jar_dir / "pipeline.jar"
        return {"jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
                "image": sh("docker", "inspect", "-f", "{{.Image}}", APP).strip(),
                "docker": sh("docker", "version", "-f", "{{.Server.Version}}").strip(),
                "macos": platform.mac_ver()[0], "processingConfigHash": config_hash,
                "project": PROJECT, "compose": compose_version(),
                "embed": {"mem": self.env.get("BENCH_EMBED_MEM"), "threads": self.env.get("BENCH_EMBED_THREADS")}
                if self.model_dir else None,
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

    def pause_s3(self, hit):
        sh("docker", "pause", S3MOCK)
        hit["paused"] = True

    def kill(self, point):
        self.cold_reset()
        startup = self.start_cold()
        data, h = self.body()
        n_before = len(logs())
        follower = subprocess.Popen(["docker", "logs", "-f", "--tail", "0", APP], stdout=subprocess.PIPE,
                                    stderr=subprocess.STDOUT, text=True, bufsize=1)
        follow = Follow(follower.stdout)
        first = {}
        poster = threading.Thread(target=lambda: first.update(zip(("ms", "http", "receipt"), self.post(data))))
        poster.start()
        hit, lock, signal_at = {}, None, None
        # EMBED on CPU takes minutes, so the kill points wait longer with a model
        deadline = time.monotonic() + (1200 if self.model_dir else 300)
        try:
            if point == "k1":
                while time.monotonic() < deadline:
                    n = int(self.db.one("select count(*) from pipeline.document_artifacts") or 0) if self.schema_ready() else 0
                    if n >= 45:
                        break
                    time.sleep(0.1)
            elif point in ("k2", "k2b"):
                # The start line comes before PackWriter.create, so wait until the temp Pack file exists
                if follow.wait(stage_start("PACK_WRITE"), timeout=deadline - time.monotonic()):
                    seen = time.perf_counter()
                    while time.perf_counter() - seen < 5:
                        found = sh("docker", "exec", APP, "find", "/tmp/doclens", "-name", "*.pack.tmp", check=False).split()
                        if found:
                            # k2b: the atomic move needs no S3, so the first upload call (HEAD) waits on the paused S3Mock
                            if point == "k2b":
                                self.pause_s3(hit)
                            hit.update(tmp_seen_after_start_ms=round((time.perf_counter() - seen) * 1000, 1), tmp_path=found[0])
                            break
                if hit.get("paused"):
                    if follow.wait(stage_start("UPLOAD")):
                        signal_at = time.perf_counter()
                        time.sleep(KILL_AFTER_SIGNAL_S)
            elif point == "ke":
                # Half of the DONE documents have vectors: EMBED is running and PARSE_CHUNK is over
                while time.monotonic() < deadline:
                    if self.schema_ready() and self.has_vectors() and self.db.one(HALF_EMBEDDED) == "t":
                        break
                    time.sleep(0.05)
            elif point in ("k3", "k3w", "k4"):
                lock = Psql(DB)
                while time.monotonic() < deadline:
                    if self.schema_ready() and self.db.one("select status from pipeline.builds") == "SEALED":
                        break
                    time.sleep(0.05)
                bid = self.db.one("select build_id from pipeline.builds")
                lock.q(f"set idle_in_transaction_session_timeout = '{LOCK_IDLE_S}s'")
                lock.q("begin")
                hit["locked_status"] = lock.one(f"select status from pipeline.builds where build_id = '{bid}' for no key update")
                locked_at = time.perf_counter()
                lock_pid = lock.one("select pg_backend_pid()")
                while time.perf_counter() - locked_at < LOCK_IDLE_S - 2:
                    packs = [k for k in s3_keys(f"packs/{PACK_ID}/{bid}/") if k.endswith(".pack")]
                    blocked = int(self.admin.one(
                        f"select count(*) from pg_stat_activity where {lock_pid} = any(pg_blocking_pids(pid))"))
                    if packs and blocked:
                        hit.update(s3_pack=packs, blocked_by_lock=blocked)
                        break
                    time.sleep(0.05)
                if point == "k4" and hit.get("s3_pack"):
                    # Paused before the release: MARK_SUCCEEDED commits, then the manifest's first S3 call waits
                    self.pause_s3(hit)
                    try:
                        lock.q("rollback")
                        hit["lock_released"] = True
                    except RuntimeError as e:
                        hit["lock_release_error"] = str(e)[-300:]
                    hit["lock_held_ms"] = round((time.perf_counter() - locked_at) * 1000, 1)
                    if follow.wait(stage_start("MANIFEST")):
                        signal_at = time.perf_counter()
                        time.sleep(KILL_AFTER_SIGNAL_S)
            if signal_at is not None:
                hit["kill_after_signal_ms"] = round((time.perf_counter() - signal_at) * 1000, 1)
            hit["memory_peak_bytes"] = int(cgroup("memory.peak") or 0) or None
            sh("docker", "kill", "-s", "KILL", APP, check=False)
        finally:
            if hit.get("paused"):
                sh("docker", "unpause", S3MOCK, check=False)
            follower.kill()
        poster.join(timeout=30)
        kill_ts = sh("docker", "inspect", "-f", "{{.State.FinishedAt}}", APP).strip()
        window = logs()[n_before:]
        hit["s3_errors"] = sum(bool(S3_ERROR.search(l)) for l in window)
        if lock:
            hit["canceling_statement"] = sum("canceling statement" in l for l in window)
            if not hit.get("lock_released"):
                lock.q("rollback")
            lock.close()
        for _ in range(100):
            if not self.app_backends():
                break
            time.sleep(0.1)
        hit["app_backends_after_kill"] = self.app_backends()
        rows, builds = self.db_state() if self.schema_ready() else ({}, [])
        hit.update(rows=rows, builds=builds, s3_after_kill=s3_counts(s3_keys(f"packs/{PACK_ID}/")),
                   last_artifact_at=self.db.one("select max(created_at) from pipeline.document_artifacts") if self.schema_ready() else None)
        if point == "k2":
            tmp = self.out / "tmp-k2-packs"
            sh("rm", "-rf", str(tmp))
            sh("docker", "cp", f"{APP}:/tmp/doclens", str(tmp), check=False)
            hit["pack_tmp_files"] = len(list(tmp.rglob("*.pack.tmp"))) if tmp.exists() else 0
            sh("rm", "-rf", str(tmp))
        hit["hit"] = judge(point, hit)
        before_ends, _, in_flight = parse_stages(window)
        restart = time.perf_counter()
        if point == "k3w":
            # Work dir lost (G9): a new container has an empty /tmp/doclens
            self.compose("rm", "-f", "pipeline")
            self.compose("up", "-d", "--no-deps", "pipeline")
        else:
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
        publication_tmp = sh("docker", "exec", APP, "find", "/tmp", "-maxdepth", "1", "-name", "publication-*.json",
                             check=False).split()
        return {**self.settings, "startup_s": round(startup, 2), "meta": self.versions(h, data), "first": {k: v for k, v in first.items() if k != "receipt"},
                "kill_ts": kill_ts, "hit": hit, "before_stages": before_ends, "in_flight": in_flight,
                "reprocess": again, "reprocess_build_ms_ex_engine": round(again["build_ms"] - engine, 1),
                "restart_health_s": round(restart_health, 2), "recovery_s": round(recovery, 2),
                "lost_work_ms": round(sum(redone.values()) + sum(lost_in_flight.values()), 1),
                "lost_detail": {"redone": redone, "in_flight": lost_in_flight}, "orphan_pack_tmp": len(orphans),
                "orphan_publication_tmp": len(publication_tmp),
                "s3_after_rerun": s3_counts(s3_keys(f"packs/{PACK_ID}/"))}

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


KILLS = ("k1", "k2", "k2b", "k3", "k3w", "k4", "ke")
PRIMARY = dict({k: "reprocess_build_ms_ex_engine" for k in KILLS}, cold="build_ms", warm="build_ms",
               determinism="build_ms")


def summary(out):
    groups, misses = {}, {}
    for f in sorted((out / "runs").glob("*/result.json")):
        r = json.loads(f.read_text())
        if r.get("discard"):
            continue
        if r.get("hit", {}).get("hit", True):
            groups.setdefault(r["scenario"], []).append(r)
        else:
            misses[r["scenario"]] = misses.get(r["scenario"], 0) + 1
    print("| scenario | metric | n | misses | median | IQR | CV | CI (coverage) |\n|---|---|---|---|---|---|---|---|")
    for sc, rs in groups.items():
        ys = [r[PRIMARY[sc]] for r in rs]
        dropped = 0
        while sc == "warm" and len(ys) > 3 and dropped < 3 and abs(spearman(ys)) > 0.5:
            ys, dropped = ys[1:], dropped + 1
        d = describe(ys)
        ci = f"[{d['ci'][0]}, {d['ci'][1]}] ({d['ci'][2]:.3f})" if d["ci"] else "n too small"
        print(f"| {sc} | {PRIMARY[sc]} | {d['n']} | {misses.get(sc, 0)} | {d['median']} | {d['q1']}–{d['q3']} "
              f"| {d['cv']:.3f} | {ci} |" + (f" dropped {dropped}" if dropped else ""))


def same_pack(r, reference):
    builds = (r.get("reprocess") or r)["builds"]
    sha = builds[-1]["packLogicalSha256"] if builds else ""
    if not reference.exists() and sha:
        reference.write_text(json.dumps({"packLogicalSha256": sha}))
    r["same_pack"] = bool(sha) and json.loads(reference.read_text())["packLogicalSha256"] == sha
    return sha


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("command", choices=["snapshot", "run", "summary", "isolated", "determinism"])
    ap.add_argument("arg", nargs="?", help="run: scenario; snapshot: export|import; isolated: up|down")
    ap.add_argument("-n", type=int, default=1)
    ap.add_argument("--hits", type=int, help="kill points: run until this many hits, at most --max-attempts")
    ap.add_argument("--max-attempts", type=int, default=20)
    ap.add_argument("--out", type=Path, default=Path.home() / "doclens-ops/bench/pipeline")
    ap.add_argument("--dir", type=Path, help="snapshot export/import folder (determinism: the folder to import)")
    ap.add_argument("--project", default=DEV_PROJECT, help="compose project: doclens (dev) or doclens-p5det*")
    ap.add_argument("--pg-port", type=int, help="isolated host port for PostgreSQL (default 15432)")
    ap.add_argument("--s3-port", type=int, help="isolated host port for S3Mock (default 19090)")
    ap.add_argument("--app-port", type=int, help="isolated host port for the pipeline (default 18080)")
    ap.add_argument("--jar-dir", type=Path, help="directory with the pipeline.jar to mount (default pipeline/build/libs)")
    ap.add_argument("--warm-discard", type=int, default=1, help="warm Builds discarded after the priming cold Build")
    ap.add_argument("--reference", type=Path, help="same_pack reference file (default <out>/reference.json)")
    ap.add_argument("--model-dir", type=Path, help="embedding model folder (onnx/model.onnx, tokenizer.json): EMBED on")
    ap.add_argument("--embed-mem", help="EMBED memory limit (default 4g for ke, 3g otherwise)")
    ap.add_argument("--threads", type=int, default=4, help="EMBED ONNX Runtime intra-op threads (default 4)")
    ap.add_argument("--cpus", type=int, default=4, help="pipeline container CPU limit (default 4)")
    ap.add_argument("--build-timeout", type=int, default=900, help="Build request wait in seconds (default 900)")
    ap.add_argument("--keep", action="store_true", help="determinism: keep the isolated project afterwards")
    a = ap.parse_args()
    if a.command == "summary":
        return summary(a.out)
    try:
        use_project(a.project, {"pg": a.pg_port, "s3": a.s3_port, "app": a.app_port})
    except ValueError as e:
        ap.error(str(e))
    if a.command == "isolated":
        if a.arg not in ("up", "down"):
            ap.error("isolated up|down")
        return isolated(a.arg)
    if a.command == "snapshot" and a.arg in ("export", "import"):
        if not a.dir:
            ap.error(f"snapshot {a.arg} needs --dir")
        if a.arg == "export":
            return snapshot_export(a.out / "snapshot", a.dir)
        return snapshot_import(a.dir, a.out / "snapshot")
    if a.command == "snapshot" and a.arg:
        ap.error("snapshot [export|import]")
    if a.command == "run" and a.arg not in ("cold", "warm") + KILLS:
        ap.error("run cold|warm|" + "|".join(KILLS))
    if a.arg == "ke" and not a.model_dir:
        ap.error("ke needs --model-dir")
    embed_mem = a.embed_mem or ("4g" if a.arg == "ke" else "3g")
    reference = a.reference or a.out / "reference.json"
    if a.command == "determinism":
        if not check_project(a.project) or not a.dir:
            ap.error("determinism needs --project doclens-p5det* and --dir")
        # A fresh project: drop what an earlier run left, start, import the exported snapshot
        isolated("down")
        isolated("up")
        try:
            snapshot_import(a.dir, a.out / "snapshot")
            r = Bench(a.out, a.jar_dir, a.model_dir, embed_mem, a.threads, a.cpus, a.build_timeout).cold()
            same_pack(r, reference)
            save(a.out, "determinism", 1, r)
        finally:
            if not a.keep:
                isolated("down")
        return
    b = Bench(a.out, a.jar_dir, a.model_dir, embed_mem, a.threads, a.cpus, a.build_timeout)
    if a.command == "snapshot":
        return b.snapshot()
    if a.arg == "warm":
        prime = b.cold()
        save(a.out, "warm", 0, dict(prime, discard="prime cold Build"))
        data, _ = b.body()
        for k in range(1, a.warm_discard + 1):
            save(a.out, "warm", f"d{k}", dict(b.warm(data), discard=f"warm Build {k} of {a.warm_discard} discarded"))
    hits = misses = 0
    attempts = a.max_attempts if a.hits else a.n
    for i in range(1, attempts + 1):
        if a.arg == "cold":
            r = b.cold()
        elif a.arg == "warm":
            r = b.warm(data)
        else:
            r = b.kill(a.arg)
        same_pack(r, reference)
        save(a.out, a.arg, i, r)
        if a.arg in KILLS:
            hits, misses = hits + r["hit"]["hit"], misses + (not r["hit"]["hit"])
            if a.hits and hits >= a.hits:
                break
    if a.arg in KILLS:
        print(f"{a.arg}: {hits} hits, {misses} misses")
        if a.hits and hits < a.hits:
            print(f"{a.arg}: {a.max_attempts} attempts without {a.hits} hits, harness defect")
            return 1


if __name__ == "__main__":
    sys.exit(main())
