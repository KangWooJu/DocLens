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
- `search_docs` gets `topK` 10 and `maxContextTokens` 16384 (results past the budget are dropped by the server; `truncated_calls` counts them). Add arguments with `--arg KEY=JSON` and server environment with `--env KEY=VALUE`; every other `DOCLENS_` and `AWS_` variable is removed. JVM arguments go before `-jar` with `--jvm-arg=VALUE` (the `=` keeps argparse from reading the value as an option) and are recorded in `jvm_args`.
- Budget-free auxiliary run (hit@5 under the default budget): `--top-k 5 --max-context-tokens 4096 --arg includeProvenance=false`.
- Checks before the run, from `get_status` attributes: the cache serves only `--expect-build`; every Pack file in the cache has `--expect-pack-sha`; `search.packs[]` for that build reports `modeEffective` equal to `--expect-mode`; `search.modelKey` and the Pack's `modelKey` equal `--expect-model-key`. Without a `search` attribute (v0.4.0) only `--expect-mode bm25` passes and `--expect-model-key` fails.
- Checks on every call: `resolved.buildId` equals `--expect-build`, and `retrieval.used`, when present, equals `--expect-mode`. A response without a `retrieval` object (v0.4.0, or `includeProvenance=false`) records `used` as `unknown` and relies on the `get_status` check; `--require-retrieval` makes it fail instead.
- A section counts once, at its best rank. Metrics: nDCG@10 (gain 2^grade - 1, primary), Recall@10, MRR@10, hit@5 (a grade 2 section in the top 5). Means come per query and question-equal, each with a seeded bootstrap 95% CI. Within a question, queries are averaged per set first and then the sets weigh equally.
- Groups: `all`, each set, the set crossed with `qtype`, `lang`, `category` and `identifier-query`, and `lang/<lang>` across sets. `lang/en` (criterion 2) holds Q-en and Q-agent, so a question's value is the mean of its Q-en score and the mean of its Q-agent scores.
- Cold start: `cold_start_ms.ready` (process start to a ready `get_status`) and `cold_start_ms.first_search` (first search after ready, before warm-up).
- Timing: 20 warm-up calls, then 3 repetitions in seeded shuffled order; p50 and p95 per call. Heap used from `jcmd GC.heap_info` after `GC.run`, before and after, maximum RSS of the JVM from macOS `/usr/bin/time -l` (`time_max_rss_bytes`), and process RSS sampled every 0.2 s with `ps` as a second reading (`rss_max_kb`). Rankings must be the same in every repetition (`ranking_mismatches_across_reps`).
- `compare` pairs queries by key, averages the differences within each question, and tests with the question as the unit: mean difference, two-sided bootstrap 95% CI, one-sided 95% lower bound (for non-inferiority margins) and a two-sided sign-flip randomization p, all with 10,000 resamples and seed 20261209. When a run holds both `orig` and `en` rows, the `ko-en effect` group is d_ko - d_en per question.
- `ranks` compares the chunk order of each shared query over the shorter of the two lists. The lists may differ in length only when the shorter response was `truncated`. Exits 1 on any mismatch.
- ABAB order: run the conditions in turn with `--block`, which goes into the results and the run directory name, for example

```bash
for block in 1 2; do
  python3 bench/retrieval/bench.py run Q.select.jsonl --jar A.jar --cache CACHE_A --label a --block $block
  python3 bench/retrieval/bench.py run Q.select.jsonl --jar B.jar --cache CACHE_B --label b --block $block
done
```

## Check

```bash
python3 -m unittest discover -s bench/retrieval -v
```
