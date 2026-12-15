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

## Split

```bash
python3 bench/retrieval/bench.py split QUERIES.jsonl --pack PACK_FILE --out-dir DIR [--stem queries]
```

- Writes `DIR/<stem>.select.jsonl` (T and D questions, used for decisions) and `DIR/<stem>.final.jsonl` (F questions, sealed) and prints their sha256.
- Each row gets `split` (first letter of the question id) and `identifier`: true when the whole query or one of its whitespace-separated words is in the Pack `identifiers` table, the same candidates mcp-server `SearchTermsConverter` sends to the exact-identifier lookup.
- The port follows the Java whitespace rules (`String.strip()`, ASCII-only `\s+`); `test_identifier_candidates_match_the_java_converter_tests` holds the cases of `SearchTermsConverterTests`.
- Also writes `DIR/<stem>.identifiers.jsonl` (question id, key, split and the Pack identifiers each query hits), the frozen identifier query list.
- The rule is the server rule, so it is broad: common words such as `metrics`, `properties` or a version number are also Pack identifiers, and most natural-language queries get the flag. Read the `identifier-query` group as "the server would run an exact lookup", not as "the query names an API".

## Q-en

```bash
python3 bench/retrieval/bench.py en QUERIES.select.jsonl --translations TRANSLATIONS.jsonl --pack PACK_FILE --out QEN.select.jsonl
```

- `TRANSLATIONS.jsonl` holds one `{"question_id", "query"}` per orig question of the split file, in English. Missing or extra questions and Hangul in a translation are refused.
- Each row copies its orig row (qrels, category, qtype) with `set` and `lang` `en`, key `en:<question>:<sha12>`, and the identifier flag from the same Pack.

## Run and compare

```bash
python3 bench/retrieval/bench.py run QUERIES.select.jsonl [QEN.select.jsonl] --jar mcp-server.jar --cache CACHE_DIR --label bm25 \
  [--expect-build BUILD_ID] [--expect-pack-sha SHA256] [--expect-mode bm25] [--expect-model-key KEY] [--require-retrieval] [--env DOCLENS_SEARCH_MODE=hybrid] [--jvm-arg=-Xmx512m] [--block 1]
python3 bench/retrieval/bench.py compare RUN_DIR_A RUN_DIR_B
python3 bench/retrieval/bench.py ranks RUN_DIR_A RUN_DIR_B
```

- Only the T and D splits run by default (`--split`). A file that mixes select and final questions is refused, and final questions need `--allow-final`, used only after the freeze decision is logged.
- `search_docs` gets `topK` 10 and `maxContextTokens` 16384 (results past the budget are dropped by the server; `truncated_calls` counts them). Add arguments with `--arg KEY=JSON` and server environment with `--env KEY=VALUE`; every other `DOCLENS_` and `AWS_` variable is removed. Servers after `v0.4.0` default to `hybrid`, so a BM25 run of such a jar needs `--env DOCLENS_SEARCH_MODE=bm25`. JVM arguments go before `-jar` with `--jvm-arg=VALUE` (the `=` keeps argparse from reading the value as an option) and are recorded in `jvm_args`.
- Budget-free auxiliary run (hit@5 under the default budget): `--top-k 5 --max-context-tokens 4096 --arg includeProvenance=false`.
- Checks before the run, from `get_status` attributes: the cache serves only `--expect-build`; every Pack file in the cache has `--expect-pack-sha`; `search.packs[]` for that build reports `modeEffective` equal to `--expect-mode`; `search.modelKey` and the Pack's `modelKey` equal `--expect-model-key`. Without a `search` attribute (v0.4.0) only `--expect-mode bm25` passes and `--expect-model-key` fails.
- Checks on every call: `resolved.buildId` equals `--expect-build`, and `retrieval.used`, when present, equals `--expect-mode`. A response without a `retrieval` object (v0.4.0, or `includeProvenance=false`) records `used` as `unknown` and relies on the `get_status` check; `--require-retrieval` makes it fail instead.
- A section counts once, at its best rank. Metrics: nDCG@10 (gain 2^grade - 1, primary), Recall@10, MRR@10, hit@5 (a grade 2 section in the top 5). Means come per query and question-equal, each with a seeded bootstrap 95% CI. Within a question, queries are averaged per set first and then the sets weigh equally.
- Groups: `all`, each set, the set crossed with `qtype`, `lang`, `category` and `identifier-query`, and `lang/<lang>` across sets. `lang/en` (criterion 2) holds Q-en and Q-agent, so a question's value is the mean of its Q-en score and the mean of its Q-agent scores.
- Cold start: `cold_start_ms.ready` (process start to a ready `get_status`) and `cold_start_ms.first_search` (first search after ready, before warm-up).
- Timing: 20 warm-up calls, then 3 repetitions in seeded shuffled order; p50 and p95 per call. Heap used from `jcmd GC.heap_info` after `GC.run`, before and after, maximum RSS of the JVM from macOS `/usr/bin/time -l` (`time_max_rss_bytes`), and process RSS sampled every 0.2 s with `ps` as a second reading (`rss_max_kb`). Rankings must be the same in every repetition (`ranking_mismatches_across_reps`).
- `compare` pairs queries by key, averages the differences within each question, and tests with the question as the unit: mean difference, two-sided bootstrap 95% CI, one-sided 95% lower bound (for non-inferiority margins) and a two-sided sign-flip randomization p, all with 10,000 resamples and seed 20261209. When a run holds both `orig` and `en` rows, the `ko-en effect` group is d_ko - d_en per question.
- `ranks` compares the chunk order of each shared query over the shorter of the two lists. The lists may differ in length only when the shorter response was `truncated`. Exits 1 on any mismatch.
- Many-Pack caches: `--expect-builds B1,B2,...` checks the cache build set, and `--expect-build` then only checks the build that answers each call. `--expect-pack-shas S1,S2,...` checks the set of Pack sha256. `--project` and `--version` default to `spring-boot` and `4.1.2` only when the cache holds one packId; with more they must both be given. `--ready-timeout` (seconds, default 120) bounds the wait for ready.
- The ready wait asks `get_status` with `maxContextTokens` 16384 and fails at once on `BUDGET_TOO_SMALL`. After ready, one `get_status` with the default budget is recorded in `status_default_budget`: `ok`, and `min_budget` when refused or `estimated_tokens` and `wire_bytes` when it fits.
- Results also record `installed_packs` (packId, buildId, sha256, chunk count, modification time), `max_heap_size_bytes` (`jcmd <pid> VM.flags`, null without jcmd), `target`, `latency_ms.p95_ci95` (query-unit bootstrap of p95, 10,000 resamples, `--bootstrap-seed`, default 20261215; `--seed` still shuffles the queries) and `latency_median_ms_by_query`. `timings.json` stays a flat list; `timings_by_query.json` holds `key`, `rep` and `ms` per call.
- `--gc-log` adds `-Xlog:gc*:file=<run dir>/gc-%p.log` and writes `gc` to the results: pauses, total pause ms, `Pause Full` by cause, and `judged_full`, the Full GCs other than `Diagnostic Command` (the bench's `jcmd GC.run`) and `System.gc()`. A `--jvm-arg` starting with `-Xlog` without `file=` is refused, because stdout carries JSON-RPC.
- ABAB order: run the conditions in turn with `--block`, which goes into the results and the run directory name, for example

```bash
for block in 1 2; do
  python3 bench/retrieval/bench.py run Q.select.jsonl --jar A.jar --cache CACHE_A --label a --block $block
  python3 bench/retrieval/bench.py run Q.select.jsonl --jar B.jar --cache CACHE_B --label b --block $block
done
```

## Pooled judging and rescore

```bash
python3 bench/retrieval/bench.py pool RUN_DIR ... --rubrics RUBRICS.jsonl ... --pack PACK_FILE --dry-run
python3 bench/retrieval/bench.py pool RUN_DIR ... --rubrics RUBRICS.jsonl ... --pack PACK_FILE --out POOL_DIR
python3 bench/retrieval/bench.py rescore RUN_DIR --qrels POOL_DIR/pooled-qrels.jsonl [--out NEW_RUN_DIR]
```

- Pool: every top 10 section of every given run (all modes and select sets) that is not in the original qrels, once per (question_id, section_id). Each run's share of unjudged top 10 slots is reported.
- Calibration controls go into the same batches, blind: positives are every grade 2 original pair; negatives are, per question, as many sections as it has positives, drawn with the seed from documents of other questions' qrels, outside its own qrels documents and outside every top list.
- A batch holds one question and at most `--batch-size` (20) sections. The judge sees the question, the rubric facts with a mandatory flag, and the section heading and text; never a run, mode or rank. Section text goes through the Phase 3 judge normalization plus a rule that hides `hybrid`, `vector`, `retrieval` and `bm25`.
- Judge: `claude -p` with `claude-opus-5-5`, no tools, in the isolated config dir (`eval/judge.py` `call_judge`, `CLAUDE_CONFIG_DIR` or `~/doclens-ops/eval/claude-config`). Grades 2 (basis of a mandatory fact), 1 (basis of another fact or directly relevant support), 0 (unrelated).
- Two passes with batches shuffled by different seeds; items the two disagree on get a third pass, and the majority wins (three different grades give 1). `pool.json` reports agreement and Cohen's kappa of passes 1 and 2.
- Thresholds, frozen: positives given 1 or more >= 0.90, negatives given 2 = 0, negatives given 1 or more <= 0.10. If any fails, `decision_qrels` is `original` and the pooled qrels are reported only.
- Output in `POOL_DIR`: `pooled-qrels.jsonl` (original qrels plus pooled sections graded 1 or 2), `judgments.jsonl` (every item with its pass grades), `pool.json`, and each batch reply under `judge/pass-N/`. A rerun with the same inputs reuses the saved replies, so a stopped run resumes.
- `--dry-run` prints pairs, controls, batches and calls per pass, the third pass maximum, input tokens (`utf8-div3-v1`) and a rough API-equivalent cost at the `claude-opus-5-5` list price.
- `rescore` scores the saved rankings of a run against another qrels file without searching again. Query files and their sha256 stay as they are; the new `results.json` records `qrels_file` and `rescored_from`, so `compare` works on two rescored runs.

## Check

```bash
python3 -m unittest discover -s bench/retrieval -v
```
