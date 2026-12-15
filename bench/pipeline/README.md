# Pipeline baseline bench

Repeats the local pipeline Build against one fixed snapshot and records stage times, CPU, memory, WAL bytes and recovery after a forced kill. The design and the measured numbers live outside this repository; raw results go to `~/doclens-ops/bench/pipeline` (change with `--out`).

## Setup

- `docker compose up -d --wait postgres s3mock` (the default `doclens` project), and no scheduler or collector container running.
- `./gradlew :pipeline:bootJar`. The bench mounts `pipeline/build/libs` of this checkout, or the directory given with `--jar-dir` (it must hold a `pipeline.jar`).
- The bench uses its own database `doclens_bench` and bucket `doclens-bench`, and never writes to the `doclens` database or bucket. It starts the pipeline with `compose.bench.yaml` (4 CPUs unless `--cpus`, 2 GB, `-Xms1g -Xmx1g`, G1, GC log) and a throwaway caller token; no `.env` is read.

## Commands

```bash
python3 bench/pipeline/bench.py snapshot          # copy the readyRun objects from the doclens bucket, write SHA256SUMS
python3 bench/pipeline/bench.py run cold -n 10    # new container, dropped schema, one Build each
python3 bench/pipeline/bench.py run warm -n 10    # one container; one primed and one warm Build discarded first
python3 bench/pipeline/bench.py run k1 -n 10      # kill when 45 documents are stored, restart, send again
python3 bench/pipeline/bench.py run k2 -n 10      # kill while the temporary Pack file exists
python3 bench/pipeline/bench.py run k3 -n 10      # hold the builds row lock, kill after the upload and before publication
python3 bench/pipeline/bench.py run k2b -n 10     # pause S3Mock when the temporary Pack file appears, kill 1 s after UPLOAD starts
python3 bench/pipeline/bench.py run k3w -n 3      # k3, then remove the container so the local work folder is lost
python3 bench/pipeline/bench.py run k4 -n 10      # k3 lock, pause S3Mock, release, kill 1 s after MANIFEST starts
python3 bench/pipeline/bench.py run ke -n 3 --model-dir DIR  # EMBED on (4 GB limit), kill when half of the DONE documents have vectors
python3 bench/pipeline/bench.py run k4 --hits 10  # until 10 hits, at most --max-attempts (default 20); exit 1 if not reached
python3 bench/pipeline/bench.py summary           # median, IQR, CV and order-statistic CI per scenario, misses counted
```

Each attempt writes `runs/<time>-<scenario>-<n>/result.json` and the pipeline log. Kill attempts that miss their point keep `hit.hit = false` and are left out of the summary. Log signals (`stage=PACK_WRITE start`, `stage=UPLOAD start`, `stage=MANIFEST start`) are waited for at most 60 s, so a missing signal is a miss. Every kill result also records `s3_after_kill` and `s3_after_rerun` (object, Pack and publication counts under `packs/<packId>/`, read only while S3Mock runs), `memory_peak_bytes` before the kill, `orphan_pack_tmp` and `orphan_publication_tmp` (`/tmp/publication-*.json`; a k4 kill leaves one under compose, which has no `PrivateTmp`).

## Isolated projects and determinism

The dev project `doclens` holds the real `doclens` bucket and the bench snapshot, so it is never stopped or wiped. Fresh environments run as separate compose projects named `doclens-p5det*` (any other name is refused) on host ports 15432, 19090 and 18080 (`--pg-port`, `--s3-port`, `--app-port`), through `compose.isolated.yaml` (`ports: !override`, Docker Compose 2.24.4 or later; the version is recorded).

```bash
python3 bench/pipeline/bench.py snapshot export --dir ~/doclens-ops/bench/p5-snapshot   # new folder, objects + SHA256SUMS
python3 bench/pipeline/bench.py isolated up --project doclens-p5det-a
python3 bench/pipeline/bench.py snapshot import --dir ~/doclens-ops/bench/p5-snapshot --project doclens-p5det-a --out ~/doclens-ops/bench/p5-a
python3 bench/pipeline/bench.py run k2b -n 10 --project doclens-p5det-a --out ~/doclens-ops/bench/p5-a
python3 bench/pipeline/bench.py isolated down --project doclens-p5det-a   # removes only volumes with its label and name prefix
python3 bench/pipeline/bench.py determinism --project doclens-p5det-a --dir ~/doclens-ops/bench/p5-snapshot \
  --out ~/doclens-ops/bench/p5-det --reference ~/doclens-ops/bench/pipeline/reference.json [--model-dir DIR --threads 1]
```

`snapshot import` checks every object against `SHA256SUMS` before loading it and refuses an `--out` that already holds another snapshot. `determinism` removes what an earlier run of the project left, starts it, imports the folder, runs one cold Build, compares `same_pack` with `--reference` and removes the project again (`--keep` keeps it).

Options for comparing two jars on the same day:

- `--jar-dir DIR`: mount `DIR/pipeline.jar` instead of `pipeline/build/libs`; `meta.jar_sha256` records which jar ran.
- `--warm-discard N`: discard N warm Builds after the priming cold Build (default 1).
- `--reference FILE`: compare `same_pack` with this file instead of `<out>/reference.json`, so two output directories can share one reference.
- `--model-dir DIR`: turn the EMBED stage on with the model folder `DIR` (`onnx/model.onnx`, `tokenizer.json`), mounted read-only through `compose.bench-embed.yaml` (memory limit 4 GB for ke and 3 GB otherwise, `--embed-mem`; ONNX Runtime threads `--threads`, default 4); works with every scenario. `EMBED_INIT`, like `ENGINE_INIT`, is left out of unstaged time and lost work, and `rows.chunk_vectors` is added when the table exists.
- `--cpus N`: CPU limit of the pipeline container (`cpus` in `compose.bench.yaml` through `BENCH_CPUS`, default 4).
- `--build-timeout S`: wait at most `S` seconds for the Build request (default 900).
- With `--model-dir`, one `docker stats --no-stream` of every container is taken when half of the DONE documents have vectors (the EMBED midpoint by work, polled each second); `embed_stats` keeps the rows and `embed_mem` the pipeline memory in bytes (null when not sampled). Every result records `cpus`, `threads` and `timeout`.
- A `batch` schema (Spring Batch JobRepository of an experiment jar) is dropped on cold starts and truncated on warm starts when it exists, and its six table row counts and `batch_bytes` are added to `rows`.

## Check

```bash
python3 -m unittest discover -s bench/pipeline -v
```
