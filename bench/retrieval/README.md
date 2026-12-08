# Retrieval bench

Offline check of `search_docs` ranking against rubric qrels. It starts one mcp-server jar over stdio with its own `DOCLENS_CACHE` and no S3 settings, sends every query, and scores the ranked sections. Questions, rubrics, run streams and results stay outside this repository; results go to `~/doclens-ops/bench/retrieval` (change with `--out`).

## Query set

```bash
python3 bench/retrieval/bench.py queries \
  --questions QUESTIONS.jsonl ... --rubrics RUBRICS.jsonl ... \
  --runs RAW_RUN_ROOT ... --out QUERIES.jsonl
```

- `orig`: the question text itself. `agent`: each distinct `search_docs` query a Case 3 or 4 agent sent for that question (from `*/out/stream.jsonl`).
- Qrels per question, by section: 2 for a section in the basis of a mandatory item or of a fact that item uses, 1 for any other Pack basis (facts, conditional and optional items). Questions without a Pack basis are left out and listed.
- Labels: `category` A to H from the question, `qtype` (`identifier` for B, `symptom` for G, `other`), `lang` (`ko` when the query has Hangul).

## Run and compare

```bash
python3 bench/retrieval/bench.py run QUERIES.jsonl --jar mcp-server.jar --cache CACHE_DIR --label bm25
python3 bench/retrieval/bench.py compare RUN_DIR_A RUN_DIR_B
```

- `search_docs` gets `topK` 20 and `maxContextTokens` 16384 (results past the budget are dropped by the server; `truncated_calls` counts them). Add arguments with `--arg KEY=JSON`, for example `--arg 'mode="hybrid"'`.
- A section counts once, at its best rank. Metrics: nDCG@10 (gain 2^grade - 1), Recall@5, Recall@20, MRR@10. Means come per query and question-equal (each question's queries averaged first), each with a seeded bootstrap 95% CI.
- Timing: 20 warm-up calls, then 3 repetitions in seeded shuffled order; p50 and p95 per call. Heap used from `jcmd GC.heap_info` before and after, process RSS sampled every 0.2 s. Rankings must be the same in every repetition (`ranking_mismatches_across_reps`).
- `compare` pairs queries by key and reports the mean difference, bootstrap CI and a two-sided sign-flip randomization p (10,000 permutations), per query and per question.

## Check

```bash
python3 -m unittest discover -s bench/retrieval -v
```
