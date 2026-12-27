# DocLens evaluation harness

Runs one Spring Boot question through Claude Code headless (`claude -p`) in an isolated run directory and writes a run record. Python 3 standard library only.

| Case | Skill | Tools | Cap |
|---|---|---|---|
| 1 Research | `/web-research` (`eval/skills/web-research`) | `WebSearch`, `WebFetch` | none |
| 2 Capped research | `/web-research` | `WebSearch`, `WebFetch` | PreToolUse hook `eval/hooks/cap_web_calls.py` |
| 3 DocLens | `/spring-research` as frozen for P3-6 (`eval/skills/spring-research-p36`) | DocLens MCP server | the skill's own caps |
| 4 DocLens + gap web | `/research`, the plugin's skill (`plugin/skills/research`) | DocLens MCP server, `WebSearch`, `WebFetch` on `raw.githubusercontent.com`, `github.com` and `docs.spring.io` only | the skill's own caps; the same hook caps web calls at 1 search and 2 fetches |

All cases also get `Skill`, plus `Read`, `Glob` and `Grep` for the version lookup in the run's `build.gradle.kts`, and the same Stop hook `eval/hooks/final_answer_guard.py` (below). The answer contract is the same: the user's language, URL + heading path + version for every claim, and a plain statement when evidence is missing. The Case 2 caps come from the hook, not from the skill text.

## One-time setup: an isolated config dir

Runs must not see the user's `~/.claude` (CLAUDE.md, skills, plugins, hooks, MCP servers, auto memory). They use a separate config dir outside the repo, by default `~/doclens-ops/eval/claude-config`; `CLAUDE_CONFIG_DIR` overrides it:

```bash
export CLAUDE_CONFIG_DIR="$HOME/doclens-ops/eval/claude-config"
mkdir -p "$CLAUDE_CONFIG_DIR"
```

Then sign in once, yourself, in one of two ways:

- `CLAUDE_CONFIG_DIR="$CLAUDE_CONFIG_DIR" claude`, then `/login` and exit. The login is stored for that dir only.
- `claude setup-token`, then `export CLAUDE_CODE_OAUTH_TOKEN=<token>` in the shell that runs the harness.

Never write the token into this repo, a run directory or a record. `run_case.py` stops when the config dir does not exist or is `~/.claude`, and when `ANTHROPIC_API_KEY` is set (it would take precedence over the subscription login).

## Running a case

```bash
python3 eval/run_case.py --case 1 --question "How do I change the HTTP port?" --question-id T01
python3 eval/run_case.py --case 2 --question "..." --max-searches 3 --max-fetches 3
python3 eval/run_case.py --case 3 --question "..." \
  --jar /absolute/path/to/mcp-server-0.3.0.jar \
  --doclens-s3-bucket <bucket> --doclens-s3-region ap-northeast-2 \
  --doclens-s3-profile doclens-mcp --doclens-packs spring-boot-4.1.2 \
  --doclens-cache /private/tmp/doclens-eval/cache
```

Add `--dry-run` to print the files and the command without writing or calling anything. The Case 3 settings can also come from `DOCLENS_MCP_JAR` and the server's own variables (`DOCLENS_S3_BUCKET`, `DOCLENS_S3_REGION`, `DOCLENS_S3_PROFILE`, `DOCLENS_PACKS`, `DOCLENS_CACHE`). Only names and paths go into `mcp.json`; the access key stays in `~/.aws`.

Other options: `--model` (default `claude-sonnet-5-5`), `--timeout` seconds of wall time (default 600, enforced in Python; the whole process group is killed), `--max-budget-usd`, `--boot-version` (default `4.1.2`; `none` writes no build file, for questions that leave the version out on purpose), `--dependency` (repeatable starter artifact id the question says the project already has, written into the build file with the Spring Boot BOM), `--repetition`, `--retry-of`, `--run-id`, `--runs-root`.

Each run gets a fresh directory, by default `/private/tmp/doclens-eval/runs/<run_id>`. It must be outside the home directory (the home has an `AGENTS.md` that would load as project instructions) and below no `CLAUDE.md` or `AGENTS.md`:

```text
<run_id>/project/                     cwd of claude
  build.gradle.kts                    Spring Boot version for the skills
  .claude/skills/<skill>/SKILL.md
  .claude/settings.json               Read(~/**) denied; Case 2 adds the hook
  .claude/hooks/cap_web_calls.py      Cases 2, 4, B and Bp
  .claude/hooks/final_answer_guard.py unless --no-final-answer-guard
<run_id>/out/
  stream.jsonl  stream-times.jsonl  stderr.txt  answer.md  record.json
  mcp.json                            Cases 3, 4, B and Bp
  hook-state/<session_id>.json        Cases 2, 4, B and Bp, allowed and denied counts
  guard-state/<session_id>.json       final answer guard counts
```

The command uses `--setting-sources project`, `--strict-mcp-config`, `--output-format stream-json --verbose`, `--permission-mode dontAsk`, `--no-session-persistence`, `--tools` and `--allowedTools` per case, and `CLAUDE_CODE_DISABLE_AUTO_MEMORY=1`. The prompt is `/<skill> <question>`.

`python3 eval/summarize.py <stream.jsonl> --case <n>` rebuilds the summary part of a record.

### Phase 6 gate arms B and Bp

Cases `B` and `Bp` are the gate arms of design v0.10 §3.2 and §3.8:

```bash
python3 eval/run_case.py --case Bp --question "..." --question-id V01 --version-pair 3.5.16,4.1.2 \
  --jar /absolute/path/to/mcp-server-0.5.1.jar \
  --doclens-cache /absolute/path/to/cache --doclens-model-dir /absolute/path/to/model
```

| | B | Bp |
|---|---|---|
| Skill | `eval/skills/research-b`: the product Skill with tag-source-only web | `eval/skills/research-bp`: B plus the version pair rules, caps 8 / 32,000 |
| Packs (`DOCLENS_PACKS`) | `spring-boot-4.1.2` | `spring-boot-3.5.16,spring-boot-4.0.9,spring-boot-4.1.2` |
| DocLens cap (hook) | 6 calls, 24,000 estimated tokens | 8 calls, 32,000 estimated tokens |
| WebFetch prefixes | `raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/`, `github.com/spring-projects/spring-boot/blob/v4.1.2/` | the same two for both versions of `--version-pair` |

- MCP server environment, fixed: `DOCLENS_CACHE`, `DOCLENS_MODEL_DIR`, the arm's `DOCLENS_PACKS`, `DOCLENS_SEARCH_MODE=hybrid`, `ORT_DISABLE_TELEMETRY=1`, and no S3 or channel variable, so only the Packs installed in the cache count. The cache and model paths are the operator's own; nothing of them is stored here.
- No `WebSearch` tool; `WebFetch` is allowed for the two GitHub hosts and the hook checks the URL.
- One hook (`cap_web_calls.py`, PreToolUse and PostToolUse, fail-closed) counts `search_docs`, `get_document_section` and the graph tools; `get_status` and `list_versions` are free. The token estimate is the tool result characters / 4, rounded up, added after each call; the next call is denied once a cap is reached. WebFetch URLs are normalized first (https only, host lower-cased, no user or port, `%`-escapes decoded until stable, dot segments resolved, a prefix only matches up to its trailing `/`). `out/hook-state` keeps the counts, fetched and denied URLs; `record.json` copies them into `hook_state`.
- Settings deny `Read` of the home, `/private/tmp`, `/tmp`, the sealed folder `/Users/Shared/doclens-eval/sealed` and the run's own `out/` (absolute paths use the `//` form; whether Grep and Glob follow is checked by the isolation probe of `check_arm.py`). Runs therefore live below `/Users/Shared/doclens-eval` (default `active/`), never in `/private/tmp`.
- Every run gets `DISABLE_AUTOUPDATER=1`. `run_batch.py` passes each question's `version_pair` as `--version-pair` and takes `--cases B,Bp`.
- `record.json` has `fallbacks` (reason -> count over every `search_docs` result: the response's `retrieval.reason`, or `USED_<mode>` when the mode differs without a reason), WebFetch `url` and `error_text` per tool call, and `error_text` for a failed run.

`validity.classify(record, freeze)` (design §3.5): infrastructure errors make a run invalid (`instrumentation_error`, `api_error` for 5xx/429/overload, `cli_error`, `mcp_not_connected`, `mcp_closed`, `fallback`, `off_allowlist_fetch` for an off-list URL that was fetched, `model_mismatch`, `cli_mismatch`, `autoupdater_on`); agent-caused errors stay valid and are counted (`tool_errors`, `hook_denials`, `web_fetch_errors`, `timeout`).

## Final answer guard

In Phase 3, 6 of 120 runs ended the turn with a short progress note ("now writing the answer") instead of the answer, in Case 1 and Case 3 alike; a skill rule against it did not help. The Stop hook `final_answer_guard.py` reads the event's `last_assistant_message` (or, without it, the last main loop text of `transcript_path`). When that message is shorter than `--guard-min-chars` (default 400) characters and has no link (`http`), it blocks the stop with a fixed reason that asks for the complete answer; `--guard-max-blocks` (default 1) blocks per run. Claude Code passes the reason to the model as `Stop hook feedback`, the model answers again, and the last `result` holds that answer. All answers of the earlier runs were either at most 189 characters without a link (the six progress notes) or at least 800 characters, so the default threshold separates them.

The record gets `configuration.final_answer_guard` (threshold, block limit, hook sha256) and `final_answer_guard` (`checks`, `blocks`, `unavailable`, `errors`, `last_chars`, `source`); `analyze.py` reports `final_answer_guard_blocks`, the rate of progress-note endings the guard caught. The guard fails open: a missing setting, a missing message or a crash lets the run stop as it would without it, counted in the state file or `guard-state/errors.log`. `--no-final-answer-guard` turns it off, to compare with runs from before issue #132.

## Measured and estimated values

| Field | Source | Kind |
|---|---|---|
| `wall_ms` | Python clock around the claude process | measured |
| `duration_ms`, `duration_api_ms`, `num_turns` | last `result` event | reported by Claude Code |
| `tool_calls`, `tool_calls_by_name`, `web` | `tool_use` and `tool_result` blocks, subagent ones included (`parent_tool_use_id`) | counted from the stream; `result_chars` is the text length of the tool result |
| `model_usage`, `model_usage_total` | last `result` event `modelUsage`: main loop, subagents and internal calls | client estimate |
| `main_loop_usage` | last `result` event `usage`: main loop only | client estimate |
| `total_cost_usd_estimate`, `cost_usd_estimate` | `total_cost_usd`, `costUSD` | API list price estimate, not billing; runs use the subscription |
| `permission_denials` | last `result` event | reported by Claude Code |
| `tool_refusals` | `system/permission_denied` events and `permission_denials`, joined by `tool_use_id` | tool, input, `reason_type` (`mode`: the run's permission mode, `hook`: call cap or allowlist) and the reason text |
| `unknown_events` | event, message or content block shapes `summarize.py` does not know | skipped; count, first line and how the shape differs |
| `init.contamination` | `system/init` against the case and the baseline (below) | flags; a non-empty list makes the run not comparable |

`eval/baselines/init-<version>.json` is the `system/init` of a trivial run with that Claude Code version and the isolated config dir. Flagged: a tool outside the case's `--tools`, a plugin whose source does not end in `@builtin`, an MCP server other than the case's (`doclens` in Case 3 only), and a skill, slash command or agent that is neither in the baseline nor the case skill. A missing tool is listed in `init.missing_tools`, not flagged. Without a baseline for the version, skills, commands and agents are not checked (`null_reasons["init.baseline"]`); record one from a trivial clean run first.

Fixed overhead of that trivial run (2.1.335, `claude-sonnet-5-5`, one turn, no tools used): `cacheCreationInputTokens` 29,320 and `costUSD` 0.117 (estimate). The summarizer reproduces both from its stream.

`stream.jsonl` is claude's stdout unchanged. `stream-times.jsonl` holds one `{"line": n, "t_ms": ms}` per stdout line: the receive time in milliseconds since the claude process started (Python monotonic clock, line numbers from 1). From both, the record gets:

| Field | Meaning |
|---|---|
| `tool_calls[].t_use_ms`, `t_result_ms`, `latency_ms` | receive time of the `tool_use` and of its `tool_result`, and the difference |
| `timing.init_ms`, `first_tool_call_ms`, `result_ms` | receive time of `system/init`, of the first `tool_use` and of the last `result` event |
| `timing.tool_wait_ms` | union of the main loop calls' `tool_use` → `tool_result` intervals (parallel calls overlap; subagent calls run inside their parent call) |
| `timing.model_ms` | `result_ms - init_ms - tool_wait_ms`: model generation plus Claude Code overhead |
| `timing.mcp_ready_ms`, `get_status_calls` | receive time of the first `get_status` result whose `readiness` is `READY` or `READY_STALE`, and how many `get_status` calls the run made |
| `timing.unanswered_tool_calls` | main loop calls without a result (timeout, kill) |
| `input_breakdown` | main loop input per API call, as in the Phase 0 report (below) |

Receive times include pipe buffering, so they are upper bounds of when Claude Code wrote the line. Runs recorded before `stream-times.jsonl` existed get `timing: null`.

`input_breakdown`: one main loop API call per `message.id` of the `assistant` events without `parent_tool_use_id`, `context_k = input + cache_creation + cache_read` of call k.

| Field | Meaning |
|---|---|
| `context_per_call`, `calls`, `main_input` | `context_k`, their number and sum |
| `instructions` | `context_1 × calls`: system prompt, tool definitions, skill and question, re-sent in every call |
| `growth` | `Σ (context_{k+1} − context_k) × (calls after k)`: tool results and own replies re-sent in later calls (one bucket, because per-call `output_tokens` in the stream are partial) |
| `other_models`, `other_model_input` | input of every other model in `modelUsage` (WebFetch page processing) |
| `check_vs_result_usage` | `main_input` minus the `result` event's main loop input; 0 when they match |

A value the stream does not give is `null` with its reason in `null_reasons`, never 0. Status: `success`, `empty_answer`, `error` (see `status_detail`), `timeout`, `instrumentation_error` (no `result` event).

A run with refused tool calls is a valid run and is graded like every other one; the refusals are only counted.

`run_case.py` writes `out/run.json` (configuration, wall time, exit code) as soon as claude ends, then reads the stream and writes `out/record.json`. When the answer, the tokens or a tool call cannot be read, it writes no record and exits with an error (`recording_errors`); the stream and `run.json` stay.

## Batches

`run_batch.py` runs every (question, case, repetition) of a questions JSONL through `run_case.py`, one run at a time, in an order shuffled with a fixed seed:

```bash
python3 eval/run_batch.py <questions.tuning.jsonl> --ids T01,T05 --cases 1,2,3 --repetitions 3 --seed 20261208 \
  --runs-root /private/tmp/doclens-eval/p3-1 \
  --jar /absolute/path/to/mcp-server-0.3.0.jar --doclens-packs spring-boot-4.1.2 ...
```

Each question line needs `question_id` and `user_input` (the only text the agent gets); `project_version` becomes `--boot-version` (`null` → `none`, no build file) and `project_dependencies` become `--dependency`. Options `run_batch.py` does not know are passed to every `run_case.py` call (Case 3 MCP settings, `--timeout`, `--max-searches`, ...). Run ids are `<question_id>-c<case>-r<repetition>`.

`<runs-root>/batch.json` records the seed, the order, the questions file sha256, the passed options and the environment (`sysctl machdep.cpu.brand_string hw.memsize hw.ncpu`, `sw_vers -productVersion`, `java -version`, `claude --version`, model, jar sha256 for Case 3). `batch.log` gets one line per run. Skipped log shapes get a line of their own. The same command resumes an interrupted batch, and the environment at each resume is appended to `resumed`:

| Run dir | On resume |
|---|---|
| `out/record.json` | skipped |
| `out/record.json` of an environment failure: usage limit, API error, MCP server not connected or closed | moved to `.environment-failures/`, runs again |
| `out/run.json` only: claude finished, the recording failed | record built from the saved stream, claude is not called |
| neither: claude did not finish | renamed to `<run_id>.incomplete-<time>`, runs again |

A different order, dataset or option set on an existing runs root stops the batch.

The questions file stays outside the repository; pass its path.

## Grading, retrieval diagnostic and analysis

The dataset (questions, `rubrics.jsonl`, `grading-policy.json`) stays outside the repository; pass the paths. After a batch:

```bash
python3 eval/judge.py <runs-root> --questions <questions.jsonl> --rubrics <rubrics.jsonl> \
  --policy <grading-policy.json> --passes 2 --seed 20261208
python3 eval/retrieval.py <runs-root> --rubrics <rubrics.jsonl>
python3 eval/analyze.py <runs-root> --seed 20261208
```

`judge.py` (blind LLM judge):

- Normalization: `out/answer.normalized.md` is the answer without the final `Web:` / `DocLens:` summary line, build ids (`buildId` values and bare UUIDs), `publicationSequence` values, `sha256:` checksums, tool names (`WebSearch`, `WebFetch`, `search_docs`, `get_document_section`, `get_status`, `list_versions`, `mcp__doclens__*`) and the words `DocLens`, `MCP`, `Pack`; ids become `[id]`, names `[source]`. `answer.md` stays as it was, and every removal is listed in `normalization_removed`. The patterns are conservative: cited URLs (for example `docs.spring.io` against `raw.githubusercontent.com`) and wording can still hint at the case.
- Prompt: `grading-policy.json`, the question's `user_input`, `project_version`, `project_dependencies` and `supplied_context`, its rubric line (facts, mandatory items and answer paths, conditional and optional items, critical errors, version mixing errors, notes) and the normalized answer. No run id, case or method name.
- Call: `claude -p` with the isolated config dir (same checks as `run_case.py`), `--model claude-opus-5-5` (`--model` overrides), a short `--system-prompt` instead of Claude Code's own, `--tools ""` (no built-in tool; the init event lists none), no `--mcp-config` with `--strict-mcp-config`, `--permission-mode dontAsk`, `--setting-sources project`, `--no-session-persistence`, `--output-format json`, prompt on stdin, cwd a fresh directory under `<runs-root>/.judge-work/` (outside the home, no `CLAUDE.md` or `AGENTS.md` above it).
- Parsing: the first `{` to the last `}` of the reply; every mandatory and conditional rubric item needs a score of 0, 1 or 2 (or `applies: false` for a conditional one). Completion is `answered`, `clarified`, `abstained`, `tool_failure` or `timeout`; `clarified` (the answer stops to ask for missing information, says why the answer depends on it and how to find it) is kept only when the rubric's `expected_answerability` is `requires_clarification`, otherwise it is recorded as `abstained` with `completion_downgraded`. A failed call or reply is retried once in a new session, then the pass is `judge_error` (a later call grades it again).
- `--passes 2` grades every answer twice in separate sessions; all (run, pass) jobs are shuffled with `--seed`. `out/judge-<pass>.json` holds the item scores, citations (`supported` / `unsupported` / `unverifiable`, `version_unpinned`), version mixing, critical errors, completion, usage and cost estimate per attempt. Scores are computed by the harness: `required_score` (mandatory items only, the primary metric; with answer paths, the best path's items only, see below), `content_score` (mandatory plus applied conditional items), `citation_support_ratio` (supported over verifiable), `unverifiable_ratio`. A run that is not `success` or has no answer gets `no_answer` with score 0 and completion `timeout` or `tool_failure`, without a judge call.

Phase 6 rubrics (with `gold_relations`; grading policy v3 lives with the question set, outside this repository):

- The judge also gets the question's `version_pair` and the rubric's `gold_relations`, and returns `relations`: every name-level relation the answer asserts (`RENAMED_TO`, `REPLACED_BY`, `REMOVED_IN`, `DEPRECATED_IN`, `INTRODUCED_IN`, `NO_CHANGE`; negated claims and default or type changes left out). A reply without a valid list is unparsable.
- With `--passes 2`, answers whose two lists differ get a third pass in `out/tiebreak-3.json`. Scores never use it; `relations.merge` keeps each relation that 2 of the 3 passes list (`relations.merged_from(out)`).
- H3 false positive (`relations.false_positives`): for a gold `NO_CHANGE` name (a trailing `.*` covers a prefix), a name-level relation whose version is inside `(from, to]` of the version pair, or has no version. An item is a false positive when more than half of its valid runs are (`relations.item_false_positive`, 3 of 5, 2 of 3).
- `relations.precision_recall` compares merged lists with human labels (micro over answers).
- Normalization also removes the graph arms' layer wording ("두 버전 metadata 비교 결과", "두 버전 metadata에서" before "변화 없음"); "변화 없음" and "확인 필요" stay, since the facts are graded, not the wording.
- `judge.py` stops before grading when a fact has an unknown `basis.kind` or a gold relation an unknown kind.

`retrieval.py` (Case 3 and 4 runs only, evaluator side): from the `search_docs` and `get_document_section` results in the stream it lists each call's returned `sectionId`, `documentId`, URL and heading path with their rank, and checks every rubric fact whose basis is a Pack section: hit when a returned result has the basis `section_id`, `document_hit` for the same document, first hit (call, rank), `hit_ratio`, `mandatory_hit_ratio` and each call's first hit rank. Facts without a Pack section basis (external or policy facts) are left out. Writes `out/retrieval.json`; the answering agent never sees it.

`analyze.py` writes `analysis.json` and `analysis.md` into the runs root:

- Coverage: `analysis.md` starts with the planned runs (`batch.json`) that have no usable result, each with its reason: not run, not finished, recording failed, not graded, or environment failure. The rest is analyzed, the result is marked incomplete (`complete: false`), and pass or fail waits until the list is empty. Without `batch.json`, `complete` is `null`.
- Refused tool calls per case, tool and reason, and the skipped log shapes, both at the end of `analysis.md`.
- Per run: judge values as the median over graded passes; completion 1 for `answered` or `clarified`, else 0; wall, first tool call, tool wait, model and MCP readiness seconds; main loop input (input + cache creation + cache read) and output tokens; total input over all models (page processing included); cost estimate; API calls; tool calls; tool result characters; retrieval hit ratio. Two counts from `answer.normalized.md`, code blocks removed, split into sentences at line breaks and sentence ends: `unverified_sentences` (says a claim was not confirmed or not found, or comes from general knowledge, memory or inference) and `deferral_sentences` (asks the user to check or review something, and the same sentence is about docs or an unverified claim, so checks of the user's own environment do not count). Both are pattern counts, lower is better, and are not judge scores.
- Per question and case: mean over repetitions and coefficient of variation (sample standard deviation over mean). Per case: mean over questions, each question weighing the same, and the median CV.
- Pairs 3v1, 3v2, 2v1, 4v1, 4v3 and BpvB (Phase 6 gate arms) per metric (a pair is skipped when one of its cases has no runs) over questions with both values: mean of the per-question differences, bootstrap 95% percentile interval (questions resampled with replacement, `--bootstrap` 10,000, `--seed`), exact two-sided Wilcoxon signed-rank test and the matched-pairs rank-biserial correlation. Zero differences are dropped and tied absolute differences get their average rank; the null distribution counts all 2^n sign assignments (dynamic programming over doubled rank sums), so p is exact for any n.
- Judge agreement, pass 1 against pass 2: exact item agreement (same `applies` and score) and the mean absolute difference of `required_score`.

## Phase 6 gate statistics

`gate.py` (stdlib, plain values in and out; design v0.10 §3.4 and §3.5):

```bash
python3 eval/gate.py split <rubrics.tuning.jsonl> --out split-seed.txt
python3 eval/gate.py simulate --sigma-d 0.30 --group-sd <s> --run-sd <s> --seed <n>
```

- Split: the 3.4.13 groups go to dev; the other groups fall into six strata by (has a non-metadata-only item, has a metadata-only item, every item runs on 4.1.2), in the design's order. Each stratum is sorted by `family_id`, one `random.Random(seed)` shuffles the strata in order, and even positions of the joined list are confirm. Seed 20261214; when the confirm half has fewer than 10 G1-T groups or 8 metadata-only groups the next seed is tried (up to 100). `split-seed.txt` is JSON: seeds, tries, algorithm, Python version, both lists and their sha256 (sorted ids, one per line). `split` refuses to overwrite a file.
- `item_mean` (missing rule: at least 1 valid repetition in the pilot, 2 in the confirm measurement), `group_means`, `gate_statistics` (`h_MO`, `h_nonMO` = `h_T`, `h_C_w` = 35/43 `h_MO` + 8/43 `h_nonMO`, unweighted `h_C`, t-based lower bound of `h_T` over its groups, BCa lower bound reported only, mean `v`), `sigma_d` = max(`s_pilot`, 0.30, `s_AA`), `mde` = 2.88 σ_d / √37.
- `decide`: the eight G1/G1-T/G2 combinations (GO, HOLD, HOLD (U-G24), USER) and the undecidable cases (A/A drift, invalid share above 5%, strawman failed twice, fewer than 10 G1-T or 8 metadata-only groups).
- `aa_metrics`: repetitions 1 and 2, items valid in both: group mean difference with its t 95% CI, `s_AA`, item agreement, judge pass disagreement; drift when |difference| >= 0.05 and the CI leaves out 0. `s_pilot`: SD of group m(B′) − m(B) over dev groups that run on 4.1.2 only.
- `go_probability`: share of simulated gates with G1 and G1-T over the (h_MO, h_nonMO) grid 0.1..0.6, 11 metadata-only and 12 other groups, 3 repetitions, fixed seed.

## Phase 6 sealed gate runs

Gate root `/Users/Shared/doclens-eval` (mode 700): `active/<run_id>` (the one run in progress), `dev/<stage>/<run_id>`, `sealed/<stage>/<run_id>` and `sealed/<stage>/rerun-<n>/<run_id>`. Arm runs deny Read of `sealed/`.

```bash
python3 eval/gate_batch.py pilot <questions.jsonl> --split split-seed.txt --cases B,Bp --repetitions 1 --seed <n> \
    --judge "--questions <q> --rubrics <r> --policy <p>" --jar <jar> --doclens-cache <dir> --doclens-model-dir <dir>
python3 eval/seal.py index gate/pilot-confirm
python3 eval/analyze_sealed.py gate/pilot-confirm --rubrics <r> --freeze freeze.json
```

- `gate_batch.py` stages: `pilot` (dev and confirm questions; confirm runs sealed in `gate/pilot-confirm`, dev runs kept in `dev/gate/pilot-dev`), `strawman` (dev questions only), `gate-confirm` (confirm questions only, needs `--confirm-run-ids`, the list frozen in freeze-gate.md). Runs go one at a time in a seeded random order: answer (`run_case.py`), grade (`judge.py --runs <id>`), then seal or keep. `--rerun <n>` gives run ids `-rerun<n>`, sealed below `rerun-<n>/`.
- Output routing: a confirm run's `run_case.py` and `judge.py` output goes to files inside the run (`harness/`) and is sealed with it; the batch prints and logs only the run id and exit codes. Dev runs also print the run summary line.
- Guards: a question of the wrong half, a run id outside the frozen list, a run in a closed folder (its `SEALED-INDEX.sha256` exists), a run left in `active/` or a second active run stop the batch.
- Usage limit (a subscription limit, 429 or rate limit in the failed run's result text or stderr, or the CLI's limit notice as the whole answer; or `judge.py` exit 75): the batch records nothing for that run and exits 75 with a `usage limit` line in the stage log. An answer run is removed from `active/` and runs again on resume. A run whose Judge hit the limit stays ungraded in `active/` with `harness/<run_id>/JUDGE-PENDING`, and the same command grades it on resume. `judge.py` writes no pass file for a limited call (not `judge_error`) and exits 75. Such runs never reach `validity.py`.
- `seal.py`: `SEALED.sha256` (sha256 of every file), files and folders read-only, `verify`. `seal.py index <folder>` closes a stage or rerun folder once with `SEALED-INDEX.sha256` (sha256 of each run's list).
- `analyze_sealed.py`: the only reader of sealed folders. It checks every seal and index first, then prints aggregates only, never per-question rows: per arm runs, reruns, invalid runs before and after reruns and by reason, search fallbacks by reason, hook denials and other agent-caused counts, cost. On `gate/confirm` (needs `--sigma-d`) also the gate statistics, the decision and the A/A metrics (`gate.py`); `--gate-report` adds the pilot-confirm descriptive statistics. `--rescore` copies the answers of a sealed stage into `<stage>-rescore-<n>`, grades them there, seals that folder and records the Judge, policy, gold and question sha256 in `RESCORE.json`; the source seal is checked before and after.

## Phase 6 arm checks

`check_arm.py` runs before an arm starts (design §3.2 checks 1-4, 6, 7; check 5 is for arms C and D).

```bash
python3 eval/check_arm.py snapshot --case Bp --jar <jar> --doclens-cache <dir> --doclens-model-dir <dir> > freeze.json
python3 eval/check_arm.py check --case Bp --freeze freeze.json --jar <jar> --doclens-cache <dir> --doclens-model-dir <dir> --probe-isolation
```

- It starts the arm's DocLens server with the arm's environment (`run_case.mcp_config`) and talks JSON-RPC over stdio.
- 1 installed Packs (packId, buildId, checksum, version) equal the freeze. 2 every Pack answers hybrid with the frozen model key (`get_status` search). 3 `DOCLENS_SEARCH_MODE=hybrid`, `ORT_DISABLE_TELEMETRY=1` and the sha256 of every file under the model folder (subfolders included) equal the freeze. 4 one probe `search_docs` per Pack, with the `maxContextTokens` default the arm Skill sends, answers hybrid without a `retrieval.reason`. 7 answer model, `claude --version` and `DISABLE_AUTOUPDATER=1` equal the freeze (also checked per run by `validity.py`).
- 6 `--probe-isolation`: one `claude -p` call with the arm's permission rules asks for Read, Grep and Glob on a canary file in `sealed/probe/`; the canary text is only in the file. It passes when the text never comes back.
- `snapshot` prints the current values in the freeze format. Any failed check exits 1; the arm must not start.

## Questions and rubrics

Answer paths: a question with more than one valid answer (for example ask for a missing version, or state an assumed version and answer for it) lists them in its rubric as `answer_paths`, each `{"path_id": ..., "items": [mandatory item ids]}`. The judge scores every mandatory item on its own; the harness scores each path over its own items and keeps the best one (`answer_path`, ties to the first listed). Items of different paths never mix, so every path must be a complete answer by itself. `judge.py` stops before grading when a path names an item that is not mandatory or names none. A rubric without paths counts all mandatory items, as before.

Tuning questions may live here later. The final evaluation questions and rubrics are not stored in this repository until after the final run; only their hashes are recorded before it.

## Tests

```bash
python3 -m unittest discover -s eval/tests -v
```

The CI job `Eval harness tests` runs the same command. The tests use a synthetic stream and never call claude.

`test_fixture_names.py` is the allowlist check of design §4.3: property names in graph fixtures and Phase 6 synthetic test data (the files and directories in its `CHECKED` list) must be in `graph-fixture-names.txt` at the repository root, which holds only names already public in the tuning set and the research notes.

## Not verified yet (pilot runs)

- Whether the hook `deny` shows up in `permission_denials`, and whether the `web-fetch` subagent's WebFetch calls reach the hook with the parent `session_id`.
- Whether leaving `Task` out of `--tools` (Case 1 and 2 do) blocks the `web-fetch` subagent path or keeps WebFetch usable: the trivial run without `--tools` listed `Task` and the `web-fetch` agent but no `WebFetch` tool. Also whether direct WebFetch summary calls appear in `modelUsage`.
- What `webSearchRequests` and `server_tool_use.web_search_requests` / `web_fetch_requests` count (one WebSearch call can run several backend searches).
- `--allowedTools mcp__doclens` as a server-wide rule, in-project `Read` under `dontAsk` without an allow rule, and `Read(~/**)` blocking reads under the home directory.
- Managed settings on this machine.
- A Case 2 cap on returned size: not implemented, the hook caps call counts only.
