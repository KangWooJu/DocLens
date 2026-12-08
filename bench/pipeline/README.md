# Pipeline baseline bench

Repeats the local pipeline Build against one fixed snapshot and records stage times, CPU, memory, WAL bytes and recovery after a forced kill. The design and the measured numbers live outside this repository; raw results go to `~/doclens-ops/bench/pipeline` (change with `--out`).

## Setup

- `docker compose up -d --wait postgres s3mock` (the default `doclens` project), and no scheduler or collector container running.
- `./gradlew :pipeline:bootJar`. The bench mounts `pipeline/build/libs` of this checkout, or the directory given with `--jar-dir` (it must hold a `pipeline.jar`).
- The bench uses its own database `doclens_bench` and bucket `doclens-bench`, and never writes to the `doclens` database or bucket. It starts the pipeline with `compose.bench.yaml` (4 CPUs, 2 GB, `-Xms1g -Xmx1g`, G1, GC log) and a throwaway caller token; no `.env` is read.

## Commands

```bash
python3 bench/pipeline/bench.py snapshot          # copy the readyRun objects from the doclens bucket, write SHA256SUMS
python3 bench/pipeline/bench.py run cold -n 10    # new container, dropped schema, one Build each
python3 bench/pipeline/bench.py run warm -n 10    # one container; one primed and one warm Build discarded first
python3 bench/pipeline/bench.py run k1 -n 10      # kill when 45 documents are stored, restart, send again
python3 bench/pipeline/bench.py run k2 -n 10      # kill while the temporary Pack file exists
python3 bench/pipeline/bench.py run k3 -n 10      # hold the builds row lock, kill after the upload and before publication
python3 bench/pipeline/bench.py run ke -n 3 --model-dir DIR  # EMBED on, kill when half of the DONE documents have vectors
python3 bench/pipeline/bench.py summary           # median, IQR, CV and order-statistic CI per scenario
```

Each attempt writes `runs/<time>-<scenario>-<n>/result.json` and the pipeline log. Kill attempts that miss their point keep `hit.hit = false` and are left out of the summary.

Options for comparing two jars on the same day:

- `--jar-dir DIR`: mount `DIR/pipeline.jar` instead of `pipeline/build/libs`; `meta.jar_sha256` records which jar ran.
- `--warm-discard N`: discard N warm Builds after the priming cold Build (default 1).
- `--reference FILE`: compare `same_pack` with this file instead of `<out>/reference.json`, so two output directories can share one reference.
- `--model-dir DIR`: turn the EMBED stage on with the model folder `DIR` (`onnx/model.onnx`, `tokenizer.json`), mounted read-only through `compose.bench-embed.yaml` (memory limit 3 GB); works with every scenario. `EMBED_INIT`, like `ENGINE_INIT`, is left out of unstaged time and lost work, and `rows.chunk_vectors` is added when the table exists.
- A `batch` schema (Spring Batch JobRepository of an experiment jar) is dropped on cold starts and truncated on warm starts when it exists, and its six table row counts and `batch_bytes` are added to `rows`.

## Check

```bash
python3 -m unittest discover -s bench/pipeline -v
```
