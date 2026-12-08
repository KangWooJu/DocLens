# Pipeline baseline bench

Repeats the local pipeline Build against one fixed snapshot and records stage times, CPU, memory, WAL bytes and recovery after a forced kill. The design and the measured numbers live outside this repository; raw results go to `~/doclens-ops/bench/pipeline` (change with `--out`).

## Setup

- `docker compose up -d --wait postgres s3mock` (the default `doclens` project), and no scheduler or collector container running.
- `./gradlew :pipeline:bootJar`. The bench mounts `pipeline/build/libs` of this checkout.
- The bench uses its own database `doclens_bench` and bucket `doclens-bench`, and never writes to the `doclens` database or bucket. It starts the pipeline with `compose.bench.yaml` (4 CPUs, 2 GB, `-Xms1g -Xmx1g`, G1, GC log) and a throwaway caller token; no `.env` is read.

## Commands

```bash
python3 bench/pipeline/bench.py snapshot          # copy the readyRun objects from the doclens bucket, write SHA256SUMS
python3 bench/pipeline/bench.py run cold -n 10    # new container, dropped schema, one Build each
python3 bench/pipeline/bench.py run warm -n 10    # one container; one primed and one warm Build discarded first
python3 bench/pipeline/bench.py run k1 -n 10      # kill when 45 documents are stored, restart, send again
python3 bench/pipeline/bench.py run k2 -n 10      # kill while the temporary Pack file exists
python3 bench/pipeline/bench.py run k3 -n 10      # hold the builds row lock, kill after the upload and before publication
python3 bench/pipeline/bench.py summary           # median, IQR, CV and order-statistic CI per scenario
```

Each attempt writes `runs/<time>-<scenario>-<n>/result.json` and the pipeline log. Kill attempts that miss their point keep `hit.hit = false` and are left out of the summary.

## Check

```bash
python3 -m unittest discover -s bench/pipeline -v
```
