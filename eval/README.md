# DocLens evaluation harness

Runs one Spring Boot question through Claude Code headless (`claude -p`) in an isolated run directory and writes a run record. Python 3 standard library only.

| Case | Skill | Tools | Cap |
|---|---|---|---|
| 1 Research | `/web-research` (`eval/skills/web-research`) | `WebSearch`, `WebFetch` | none |
| 2 Capped research | `/web-research` | `WebSearch`, `WebFetch` | PreToolUse hook `eval/hooks/cap_web_calls.py` |
| 3 DocLens | `/spring-research` (`skills/spring-research`) | DocLens MCP server | the skill's own caps |

All cases also get `Skill`, plus `Read`, `Glob` and `Grep` for the version lookup in the run's `build.gradle.kts`. The answer contract is the same: the user's language, URL + heading path + version for every claim, and a plain statement when evidence is missing. The Case 2 caps come from the hook, not from the skill text.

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
  .claude/hooks/cap_web_calls.py      Case 2 only
<run_id>/out/
  stream.jsonl  stream-times.jsonl  stderr.txt  answer.md  record.json
  mcp.json                            Case 3 only
  hook-state/<session_id>.json        Case 2 only, allowed and denied counts
```

The command uses `--setting-sources project`, `--strict-mcp-config`, `--output-format stream-json --verbose`, `--permission-mode dontAsk`, `--no-session-persistence`, `--tools` and `--allowedTools` per case, and `CLAUDE_CODE_DISABLE_AUTO_MEMORY=1`. The prompt is `/<skill> <question>`.

`python3 eval/summarize.py <stream.jsonl> --case <n>` rebuilds the summary part of a record.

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

## Batches

`run_batch.py` runs every (question, case, repetition) of a questions JSONL through `run_case.py`, one run at a time, in an order shuffled with a fixed seed:

```bash
python3 eval/run_batch.py <questions.tuning.jsonl> --ids T01,T05 --cases 1,2,3 --repetitions 3 --seed 20261208 \
  --runs-root /private/tmp/doclens-eval/p3-1 \
  --jar /absolute/path/to/mcp-server-0.3.0.jar --doclens-packs spring-boot-4.1.2 ...
```

Each question line needs `question_id` and `user_input` (the only text the agent gets); `project_version` becomes `--boot-version` (`null` → `none`, no build file) and `project_dependencies` become `--dependency`. Options `run_batch.py` does not know are passed to every `run_case.py` call (Case 3 MCP settings, `--timeout`, `--max-searches`, ...). Run ids are `<question_id>-c<case>-r<repetition>`.

`<runs-root>/batch.json` records the seed, the order, the questions file sha256, the passed options and the environment (`sysctl machdep.cpu.brand_string hw.memsize hw.ncpu`, `sw_vers -productVersion`, `java -version`, `claude --version`, model, jar sha256 for Case 3). `batch.log` gets one line per run. The same command resumes an interrupted batch: runs with an `out/record.json` are skipped, a run dir without one is renamed to `<run_id>.incomplete-<time>` and run again, and the environment at each resume is appended to `resumed`. A different order, dataset or option set on an existing runs root stops the batch.

The questions file stays outside the repository; pass its path.

## Questions and rubrics

Tuning questions may live here later. The final evaluation questions and rubrics are not stored in this repository until after the final run; only their hashes are recorded before it.

## Tests

```bash
python3 -m unittest discover -s eval/tests -v
```

The CI job `Eval harness tests` runs the same command. The tests use a synthetic stream and never call claude.

## Not verified yet (pilot runs)

- Whether the hook `deny` shows up in `permission_denials`, and whether the `web-fetch` subagent's WebFetch calls reach the hook with the parent `session_id`.
- Whether leaving `Task` out of `--tools` (Case 1 and 2 do) blocks the `web-fetch` subagent path or keeps WebFetch usable: the trivial run without `--tools` listed `Task` and the `web-fetch` agent but no `WebFetch` tool. Also whether direct WebFetch summary calls appear in `modelUsage`.
- What `webSearchRequests` and `server_tool_use.web_search_requests` / `web_fetch_requests` count (one WebSearch call can run several backend searches).
- `--allowedTools mcp__doclens` as a server-wide rule, in-project `Read` under `dontAsk` without an allow rule, and `Read(~/**)` blocking reads under the home directory.
- Managed settings on this machine.
- A Case 2 cap on returned size: not implemented, the hook caps call counts only.
