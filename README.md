<p align="center">
  <img src="docs/assets/doclens-banner.png" alt="DocLens" width="760">
</p>

<p align="center">
  <em>Official docs, focused for AI agents.</em>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/status-early_development-A6E15E?style=flat-square&labelColor=0E1512" alt="Status: early development">
  <a href="https://github.com/KangWooJu/DocLens/releases/tag/v0.5.1"><img src="https://img.shields.io/badge/release-v0.5.1-A6E15E?style=flat-square&labelColor=0E1512" alt="Release v0.5.1"></a>
  <img src="https://img.shields.io/badge/java-21-F3E7D3?style=flat-square&labelColor=0E1512" alt="Java 21">
  <img src="https://img.shields.io/badge/spring_boot-4.1-F3E7D3?style=flat-square&labelColor=0E1512" alt="Spring Boot 4.1">
  <img src="https://img.shields.io/badge/python-3.13-F3E7D3?style=flat-square&labelColor=0E1512" alt="Python 3.13">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-F3E7D3?style=flat-square&labelColor=0E1512" alt="Apache-2.0 license"></a>
</p>

<p align="center">
  <a href="#why">Why</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#install-as-a-claude-code-plugin">Install</a> ·
  <a href="#status">Status</a> ·
  <a href="#repository-layout">Layout</a> ·
  <a href="#build-from-source">Build</a> ·
  <a href="#license-and-notices">License</a>
</p>

<p align="center">
  <sub>English · <a href="README.ko.md">한국어</a></sub>
</p>

---

Your agent asks the web about Spring Security 7. The web answers with a 2019 blog post about `WebSecurityConfigurerAdapter`. Your agent believes it.

DocLens hands your agent the official Spring docs for the exact version your project uses, already collected, cleaned and indexed into a local file. The docs are built from the documentation sources in the Spring project's own GitHub repository (Apache-2.0), not scraped from the docs website. Every result carries its source: URL, heading path, version. The agent reads the right page of the right version, and says where it read it.

> [!NOTE]
> DocLens is in early development. From `v0.5.0` it installs as a Claude Code plugin: two commands, no keys, no Java to install on macOS and Linux. The plugin's first session downloads the local MCP server, a Java runtime and the search model, and the server installs the newest Pack from this repository's public GitHub Releases and searches it with hybrid (BM25 and vector) search. The `/doclens:research` skill guides Claude Code through it. The build side (scheduler, collector, pipeline) runs locally or on three AWS VMs. Covered today: the Spring Boot 4.1.2 reference documentation. Anything marked *planned* does not work yet.

## Why

Ask a coding agent about a Spring API and it usually does one of three things: answers from memory trained on several major versions at once, runs web searches until something looks plausible, or pulls whole doc pages into its context. All three cost tokens and time, and none of them check that the version matches your `build.gradle`.

DocLens moves the repeatable parts out of the model:

| Code does | The agent still does |
|---|---|
| Collect, clean and index official docs ahead of time | Understand what the question means |
| Match the version your project uses to an installed Pack | Judge whether a source actually supports the answer |
| Check that every cited source exists | Connect several sources into an explanation |
| Return only the relevant sections, within a context budget | Say plainly what the docs do not confirm |

A cited source that exists is not the same as a source that supports the claim. DocLens checks the first; the agent is still responsible for the second.

## How it works

```
 build side (maintainer)                         your machine
┌────────────────────────────────────┐          ┌──────────────────────────────────────┐
│ scheduler   when to collect        │          │ coding agent (Claude Code, Codex ..) │
│ collector   fetch docs from GitHub │          │   │  Agent Skill: how to research    │
│ pipeline    parse · chunk · index  │          │   ▼                                  │
│             export one Pack        │──Pack──▶ │ mcp-server   read-only, local, STDIO │
└────────────────────────────────────┘          │   ▼                                  │
                                                │ spring-boot@4.1.2.pack (SQLite)      │
                                                └──────────────────────────────────────┘
```

- **Knowledge Pack.** One SQLite file per documentation version: documents, sections, chunks, code variants, identifiers, links and a full-text index. A logical content hash identifies the same content across builds. The reader validates a Pack completely before anything searches it.
- **Local MCP server**. Runs on your machine over STDIO and answers from installed Packs only. No remote search service: searches never leave your machine. Read-only: it never edits your project or runs shell commands.
- **Agent Skill**. A plain prompt file that tells your agent which version to check, how to search within a budget, and how to cite. No extra LLM API: your own agent does the writing.

Search result shape, trimmed from a `search_docs` call on the Spring Boot 4.1.2 Pack:

```
spring-boot@4.1.2 · Endpoints › Hypermedia for Actuator Web Endpoints
https://docs.spring.io/spring-boot/4.1/reference/actuator/endpoints.html#actuator.endpoints.hypermedia
source: https://github.com/spring-projects/spring-boot/blob/634e6fd…/actuator/endpoints.adoc?plain=1#L344
  (section text, code variants, block ids and source pointers follow)
```

## Status

| Step | What | State |
|---|---|---|
| A | Cross-language contracts, Pack v1 writer and validating reader | Done |
| B | `mcp-server`: search over installed Packs | Done |
| C | `pipeline`: parse and chunk official docs | Done |
| D | `pipeline`: store and export Packs | Done |
| E | `collector`: fetch official docs (source: the Spring Boot GitHub repository) | Done |
| F | `scheduler-server` and a local end-to-end run | Done ([`v0.1.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.1.0), 2026-11-27) |
| G | Deployment on AWS | Done ([`v0.2.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.2.0), 2026-12-02) |
| | MCP: update from S3 at startup, `get_document_section`, optional source pointers | Done ([`v0.3.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.3.0), 2026-12-02) |
| | Agent Skill: [`plugin/skills/research`](plugin/skills/research/SKILL.md) (`spring-research` up to `v0.4.0`) | Done ([`v0.3.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.3.0), 2026-12-02; gap web step in [`v0.4.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.4.0), 2026-12-08) |
| | MCP: compact search results (`includeProvenance` default `false`) | Done ([`v0.4.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.4.0), 2026-12-08) |
| | Agent evaluation harness ([`eval/`](eval/README.md)) and pipeline bench ([`bench/pipeline/`](bench/pipeline/README.md)) | Done ([`v0.4.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.4.0), 2026-12-08) |
| | Claude Code plugin with first-run downloads, public Pack Release channel, hybrid search by default, jlink Java runtimes, Apache-2.0 | Done ([`v0.5.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.5.0), 2026-12-10) |
| | Pipeline legal gate blocks a Build with license violations before upload (pipeline migration V006) | Done ([`v0.5.1`](https://github.com/KangWooJu/DocLens/releases/tag/v0.5.1), 2026-12-11) |

## Repository layout

| Path | What |
|---|---|
| `knowledge-core/` | Pack format: canonical JSON, Pack writer and reader, shared by `pipeline` and `mcp-server` |
| `mcp-server/` | Local STDIO MCP server |
| `pipeline/` | Parse, chunk, store and export Packs |
| `scheduler-server/` | Schedules collection and processing |
| `collector/` | Python collector for the documentation sources on GitHub |
| `contracts/` | JSON Schemas, examples and golden vectors shared across languages |
| `tools/` | Contract checker |
| `plugin/` | Claude Code plugin: the Agent Skill, the MCP server definition and the first-run download script (from `v0.5.0`) |
| `.claude-plugin/` | Marketplace file that lists the plugin |
| `maintenance-cli/` | Operator tool *(planned)* |

## Build from source

Requires JDK 21 and [uv](https://docs.astral.sh/uv/).

```bash
./gradlew build
```

```bash
cd collector && uv sync && uv run pytest
```

```bash
uv run --no-project --python 3.13 --with jsonschema==4.26.0 python tools/check_contracts.py
```

## Run the local stack

Requires Docker with Compose. Copy `.env.example` to `.env` and fill in the collector and S3 values; everything below runs from the repository root.

1. Tokens: run this once for `scheduler` and once for `operator`. Put the first line of the scheduler run in `.env` as `DOCLENS_SCHEDULER_TOKEN`, keep the operator one in your shell as `DOCLENS_OPERATOR_TOKEN`, and set `DOCLENS_CALLER_TOKENS=scheduler:<hash>,operator:<hash>` from the second lines.

   ```bash
   python3 -c "import secrets,hashlib;t=secrets.token_urlsafe(32);print(t);print(hashlib.sha256(t.encode()).hexdigest())"
   ```

2. Request template, after approving the sources with `registry import`, `probe` and `approve`:

   ```bash
   mkdir -p .local && (cd collector && uv run python -m collector request <sourceId>...) > .local/collection-request.json
   ```

3. Start, then copy the `sha256:…` from `docker compose logs pipeline | grep 'processing config'` into `.env` as `DOCLENS_SCHEDULER_PROCESSING_CONFIG_HASH` and restart the scheduler (`docker compose --profile app up -d scheduler`). Repeat this after every update that changes the hash (a parser, profile, pinned legal copy or fixed legal text change); until then the pipeline rejects processing requests with a `processingConfigHash` mismatch:

   ```bash
   ./gradlew :pipeline:bootJar :scheduler-server:bootJar
   docker compose --profile app --profile worker up -d --wait
   ```

4. Collect now (prints `{"result":"CREATED|DUPLICATE_SLOT|ACTIVE_RUN_EXISTS","runId":…}`):

   ```bash
   docker compose run --rm scheduler --spring.profiles.active=command collect-now <label>
   ```

The postgres service runs PostgreSQL 17 with pgvector (`pgvector/pgvector:0.8.7-pg17-trixie`, same Debian base as `postgres:17`), so an existing `postgres-data` volume opens unchanged; `docker compose up -d postgres` recreates the container on the new image.

The pipeline and scheduler containers run the jars in `pipeline/build/libs` and `scheduler-server/build/libs`. Do not rebuild them while the stack runs; stop it first with `docker compose --profile app --profile worker down`.

The local stack talks plain HTTP. Outside it, `collector api` serves HTTPS when given a certificate and key (`--ssl-certfile <cert.pem> --ssl-keyfile <key.pem>`), and the collector signs S3 requests for `DOCLENS_S3_REGION` (unset means `us-east-1`).

## Install as a Claude Code plugin

In Claude Code:

```text
/plugin marketplace add KangWooJu/DocLens
/plugin install doclens@doclens
```

Or in a terminal: `claude plugin marketplace add KangWooJu/DocLens` and `claude plugin install doclens@doclens`.

The plugin bundles the `/doclens:research` skill and the DocLens MCP server. Its first session downloads, in the background, a Java runtime, the server jar and the search model (`intfloat/multilingual-e5-small`, 487,351,240 bytes) into `~/.claude/plugins/data/doclens-doclens/`, and checks each file against the byte size and SHA-256 pinned in [`plugin/scripts/assets.lock`](plugin/scripts/assets.lock). The server installs Packs from this repository's public GitHub Releases, with no keys or environment variables. The first session has no DocLens tools yet; see [If DocLens tools are missing](#if-doclens-tools-are-missing). To skip the model (searches then use BM25), set `DOCLENS_SKIP_MODEL=1` in your shell or in the `env` of your Claude Code settings. Newer versions arrive with `/plugin marketplace update doclens`; a running session keeps the version it started with.

Then ask in Claude Code, for example `/doclens:research How do I expose only the health endpoint over HTTP?`

### Supported platforms

| Platform | Status | Java |
|---|---|---|
| macOS on Apple silicon (arm64) | Supported | Downloaded by the plugin (jlink runtime) |
| Linux x64 and arm64 with glibc | Supported | Downloaded by the plugin (jlink runtime) |
| Windows x64 | In testing | Your own Java 21 or later (`JAVA_HOME` or `java` on `PATH`), copied into the plugin's data directory; needs Git for Windows |
| Intel Mac (osx-x64) | **Not supported** | ONNX Runtime 1.32.0 ships no osx-x64 native library |
| Linux with musl libc (Alpine and others) | Not supported | |

### Moving from v0.4.0

Up to `v0.4.0` the server jar, the model and the `spring-research` skill were installed by hand. Before installing the plugin:

1. `claude mcp remove doclens` (with the scope you added it in), so the plugin's server and tools do not appear twice.
2. `rm -r ~/.claude/skills/spring-research`: the old skill names the old tool names (`mcp__doclens__…`).
3. Install the plugin as above.
4. Optional, to skip downloading the model again: `mkdir -p ~/.claude/plugins/data/doclens-doclens/cache/models` and
   `cp -R ~/Library/Caches/doclens/models/de8f265ef64a80615389630b4c7c8fc42965532653f38bf0702984c89b75ff27 ~/.claude/plugins/data/doclens-doclens/cache/models/`.
   The plugin checks the copied files' size and hash once and downloads them again if they differ.
5. Optional: delete `~/Library/Caches/doclens`; the plugin uses its own cache.

Operators with their own S3 bucket keep registering the server by hand with `DOCLENS_S3_*` ([Use the MCP server](#use-the-mcp-server)); vector Packs need a `v0.5.0` or later server.

### If DocLens tools are missing

The first session after installing downloads the Java runtime and the server in the background,
so DocLens tools are missing in that session. This is expected.

1. When the download finishes, the plugin passes a note to Claude, and Claude tells you on your next message.
   You can also check `~/.claude/plugins/data/doclens-doclens/fetch.log` for an `ok` line for `mcp-server.jar`.
   If you installed the plugin inside a running session, run `/clear` first.
2. Run `/mcp`, select `plugin:doclens:doclens` and reconnect it.
3. Restarting Claude Code does not help here. Claude Code skips a plugin server that failed in the last
   15 minutes, so a new session within 15 minutes still has no DocLens tools. Reconnect it with `/mcp`.
4. In a terminal, `claude mcp list` tries every server once, regardless of the 15-minute rule,
   and shows whether DocLens can start.
5. Download problems: read the last lines of `~/.claude/plugins/data/doclens-doclens/fetch.log`.
   `fail` shows the curl exit code and HTTP status, `busy` means another session is downloading.
6. To start over, delete `~/.claude/plugins/data/doclens-doclens/` and start a new session.

Headless use (`claude -p` only): a `-p` run stops the background download when it ends, so the search
model may never finish. Run the download once in a terminal (it prints one line of JSON when it is done):

    CLAUDE_PLUGIN_DATA=~/.claude/plugins/data/doclens-doclens \
      sh ~/.claude/plugins/cache/doclens/doclens/<version>/scripts/fetch.sh runtime server model

Behind a proxy: the download script uses curl, which reads `HTTPS_PROXY`. Java does not, and on Linux
`-Djava.net.useSystemProxies=true` does not either. Set `JAVA_TOOL_OPTIONS=-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>`.
On macOS and Windows `-Djava.net.useSystemProxies=true` uses the system proxy settings instead.
If your network replaces TLS certificates with a corporate CA:
- Windows: `-Djavax.net.ssl.trustStoreType=Windows-ROOT` uses the Windows ROOT certificate store.
- macOS: `-Djavax.net.ssl.trustStoreType=KeychainStore` only when every connection goes through the corporate CA
  and that CA is in your keychain (with JDK 21.0.2 the Keychain store did not hold the public roots).
- Any OS: copy `<java.home>/lib/security/cacerts`, add the CA with
  `keytool -importcert -keystore <copy> -storepass changeit -alias corporate-ca -file <ca.pem>`
  and pass `-Djavax.net.ssl.trustStore=<copy>`.

## Use the MCP server

The plugin above sets all of this up. Use this section to run the server by hand: with your own deployment's S3 bucket, with the public Pack channel outside the plugin, or with a Pack you install yourself. See [Supported platforms](#supported-platforms). Without the plugin, every platform needs JDK 21.

Public Packs are published as GitHub Releases of this repository (the public channel below, no credentials). The server can also install them from your own deployment's S3 bucket at startup, or you install one by hand. Download the server jar from the [`v0.5.1` release](https://github.com/KangWooJu/DocLens/releases/tag/v0.5.1) and check it, or build it with `./gradlew :mcp-server:bootJar` (`mcp-server/build/libs/mcp-server-<version>.jar`).

```bash
curl -fLO https://github.com/KangWooJu/DocLens/releases/download/v0.5.1/mcp-server-0.5.1.jar
curl -fLO https://github.com/KangWooJu/DocLens/releases/download/v0.5.1/SHA256SUMS
shasum -a 256 -c --ignore-missing SHA256SUMS
```

1. Update from S3 at startup. Store the read-only `doclens-mcp` access key (`packs/*` GetObject only) in a named profile; the key stays in `~/.aws/credentials`, not in the agent configuration. Then register the server, for example with Claude Code:

   ```bash
   aws configure --profile doclens-mcp
   claude mcp add doclens \
     -e DOCLENS_S3_BUCKET=<bucket> \
     -e DOCLENS_S3_REGION=ap-northeast-2 \
     -e DOCLENS_S3_PROFILE=doclens-mcp \
     -e DOCLENS_PACKS=spring-boot-4.1.2 \
     -- java -jar /absolute/path/to/mcp-server-<version>.jar
   ```

   | Variable | Meaning | When missing |
   |---|---|---|
   | `DOCLENS_S3_BUCKET` | Bucket with `packs/<packId>/publications/<n>.json` | No update, installed Packs only (`READY_STALE`, `STALE_SOURCE`) |
   | `DOCLENS_S3_REGION` | Signing region | Required with a bucket, otherwise `UPDATE_FAILED` |
   | `DOCLENS_S3_PROFILE` | Profile in `~/.aws/credentials` or `~/.aws/config`. `AWS_PROFILE` and the default credential chain are never used. A profile without credentials gives `UPDATE_FAILED` | Required with a bucket, otherwise `UPDATE_FAILED` |
   | `DOCLENS_S3_ENDPOINT` | Optional S3-compatible endpoint, path-style (local S3Mock: `http://127.0.0.1:9090`). Endpoint URLs configured elsewhere (`AWS_ENDPOINT_URL*`, `endpoint_url` in a profile) are ignored | The regional AWS S3 endpoint |
   | `DOCLENS_CHANNEL_URL` | Public GitHub Release channel instead of S3, no credentials: `https://github.com/<owner>/<repo>/releases/download` (one trailing `/` is ignored). Setting it together with `DOCLENS_S3_BUCKET` gives `UPDATE_FAILED` (`CONFIG_INVALID`) | No channel |
   | `DOCLENS_PACKS` | Comma-separated packIds, `<project>-<x.y.z>` | The packIds already installed |
   | `DOCLENS_UPDATE_TIMEOUT` | Limit for the whole update, waiting for the install lock included (`60s`, `2m`; a bare number is seconds). An invalid value keeps `60s` and gives `UPDATE_FAILED` | `60s` |
   | `DOCLENS_CACHE` | Cache root, an absolute path | `~/Library/Caches/doclens` on macOS, `%LOCALAPPDATA%\doclens\cache` on Windows, `$XDG_CACHE_HOME/doclens` or `~/.cache/doclens` elsewhere |
   | `DOCLENS_SEARCH_MODE` | `bm25`, `vector` or `hybrid`. An unknown value answers with `bm25` | `hybrid` |
   | `DOCLENS_MODEL_DIR` | Folder with the search model files below, an absolute path (a relative path is ignored) | `<cache>/models/de8f265ef64a80615389630b4c7c8fc42965532653f38bf0702984c89b75ff27` |

   Without `DOCLENS_S3_ENDPOINT` the server uses the standard AWS partition endpoint `s3.<region>.amazonaws.com` only; for any other endpoint set `DOCLENS_S3_ENDPOINT`.

   Search mode. From `v0.5.0` the default is `hybrid`: exact identifier matches first, then BM25 and vector results merged by reciprocal rank fusion (k = 60). The model is never bundled with the jar or a Pack; download `intfloat/multilingual-e5-small` (MIT) at revision `ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3` from Hugging Face into `DOCLENS_MODEL_DIR`:

   ```bash
   dir="$DOCLENS_CACHE/models/de8f265ef64a80615389630b4c7c8fc42965532653f38bf0702984c89b75ff27"
   base=https://huggingface.co/intfloat/multilingual-e5-small/resolve/ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3
   mkdir -p "$dir/onnx"
   curl -fL -o "$dir/onnx/model.onnx" "$base/onnx/model.onnx"
   curl -fL -o "$dir/tokenizer.json" "$base/tokenizer.json"
   ```

   | File | Bytes | SHA-256 |
   |---|---:|---|
   | `onnx/model.onnx` | 470,268,510 | `ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665` |
   | `tokenizer.json` | 17,082,730 | `0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39` |

   The server checks both hashes at startup. Without the model, with a wrong file, or for a Pack built without vectors, that Pack answers with BM25 and the server still becomes `READY`: `get_status` shows `search.modeRequested` and, per Build, `modeEffective` with a `reason` (`MODEL_NOT_INSTALLED`, `MODEL_MISMATCH`, `MODEL_UNAVAILABLE`, `PACK_HAS_NO_VECTORS`), and each `search_docs` response that differs from the request carries `retrieval` with the same reason. Set `DOCLENS_SEARCH_MODE=bm25` to keep the `v0.4.0` behaviour and output byte for byte. The server sets `ORT_DISABLE_TELEMETRY=1` itself before loading ONNX Runtime. On the `spring-boot` `4.1.2` Pack with vectors (macOS, measured 2026-12-09), `hybrid` added about 680 MiB of resident memory and moved `READY` from 1.9 s to 4.2 s.

   These settings are read only from the server's environment variables; `application.*`, `config/` and `.env` files in the directory the agent starts it from are ignored. The server answers `initialize` at once. Until the update ends, `get_status` reports `CHECKING`, `DOWNLOADING` or `VERIFYING` and the other tools return `NOT_READY`. It reads the immutable publication manifests upward from the installed number until the first missing one, downloads only the newest Pack into `<cache>/tmp`, checks its size, sha256 and contents, moves it into `packs/<packId>/<buildId>/` and writes `publication.json` last. Then `get_status` shows `READY` and `CURRENT`.

   If anything fails (network, permissions, an invalid manifest or Pack, the time limit), nothing installed is replaced and the server starts with the Packs it has: `READY_STALE` and `UPDATE_FAILED`, or `NOT_READY` and `UPDATE_FAILED` with an empty cache. The reason is in `<cache>/update-state.json` (`errorCode`) and `<cache>/logs/server.log`. When another server process holds `<cache>/install.lock` past the limit, this start skips the update (`STALE_SOURCE`). Older Builds stay on disk.

   Public channel. The first public Pack Release, [`pack-spring-boot-4.1.2`](https://github.com/KangWooJu/DocLens/releases/tag/pack-spring-boot-4.1.2), holds publication 1 with vectors (`DOCLENS_CHANNEL_URL=https://github.com/KangWooJu/DocLens/releases/download`). With `DOCLENS_CHANNEL_URL` the server reads the same manifests and Packs from Release `pack-<packId>` of that repository: `packs/<packId>/publications/<n>.json` becomes asset `publication-<n>.json` and `packs/<packId>/<buildId>/<sha256>.pack` becomes `<buildId>.<sha256>.pack`. It uses the JDK's `HttpURLConnection`, https only, and follows exactly one redirect, to `release-assets.githubusercontent.com` or `objects.githubusercontent.com`; any other redirect fails with `REDIRECT_REFUSED`. The size, sha256 and content checks are the same as for S3. `packs/`, `tmp/`, `install.lock` and `update-state.json` then live under `<cache>/channels/<first 12 hex digits of the URL's SHA-256>/`, so switching between the channel and S3 keeps each one's installed Packs and never gives `MANIFEST_CHANGED`. Models and logs stay under `<cache>`. Switching from one S3 bucket to another still needs a different `DOCLENS_CACHE`.

   Proxy and TLS. Java does not read `HTTPS_PROXY`, and on Linux `-Djava.net.useSystemProxies=true` does not either (checked with JDK 21 on macOS and Temurin 21 on Linux). Pass the proxy as system properties, for example `claude mcp add doclens -e JAVA_TOOL_OPTIONS="-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>" …`; the JVM prints `Picked up JAVA_TOOL_OPTIONS` on stderr, never on the protocol stdout. On macOS and Windows `-Djava.net.useSystemProxies=true` uses the system proxy settings instead. If your network replaces TLS certificates with a corporate CA:
   - Windows: `-Djavax.net.ssl.trustStoreType=Windows-ROOT` uses the current user's Windows ROOT certificate store instead of the JDK's CA list.
   - macOS: `-Djavax.net.ssl.trustStoreType=KeychainStore` uses the macOS Keychain instead of the JDK's CA list. With JDK 21.0.2 it did not hold the public roots (the TLS handshake with github.com failed), so use it only when every connection goes through the corporate CA and that CA is in your keychain.
   - Any OS: copy `<java.home>/lib/security/cacerts`, add the CA with `keytool -importcert -keystore <copy> -storepass changeit -alias corporate-ca -file <ca.pem>` and pass `-Djavax.net.ssl.trustStore=<copy>`.

2. Manual install, with updates off (no `DOCLENS_S3_BUCKET`). The server reads `packs/<packId>/<buildId>/<sha256>.pack` under `DOCLENS_CACHE` and checks each file's sha256 at startup:

   ```bash
   export DOCLENS_CACHE="$HOME/Library/Caches/doclens"
   key=$(curl -sf http://127.0.0.1:9090/doclens/packs/<packId>/publications/<sequence>.json | python3 -c "import json,sys;print(json.load(sys.stdin)['objectKey'])")
   mkdir -p "$DOCLENS_CACHE/$(dirname "$key")" && curl -sf -o "$DOCLENS_CACHE/$key" "http://127.0.0.1:9090/doclens/$key"
   claude mcp add doclens -e DOCLENS_CACHE="$DOCLENS_CACHE" -- java -jar /absolute/path/to/mcp-server-0.5.1.jar
   ```

3. Tools: `get_status`, `list_projects`, `list_versions`, `search_docs`, `get_document_section` (`exactVersion` is required). Packs are read once at startup; restart the server to pick up a new publication.
   `get_document_section` returns a section and all its subsections in document order; when the budget runs out it drops whole sections from the end and returns `nextFromOrdinal` to pass back as `fromOrdinal`. Each `search_docs` result carries `parentSectionId` (null for a top-level section), so a hit in a leaf section can be expanded to its parent.
   Both tools take `includeSourcePointer` (boolean, default `false`): `citation.sourcePointer` (DOM path and character offsets per block) is an empty list unless it is `true`.
   Both tools also take `includeProvenance` (boolean, default `false`). Unless it is `true`, each result leaves out the fields (absent, not null) `citation.sourceUrl`, `originalUrl`, `finalUrl`, `blockIds`, `packId`, `buildId` and `checksum`; `search_docs` results also leave out `attributes.chunkId` (same as the result `id`), `lexicalScore`, `vectorScore`, `rrfScore` and `retrievalMode`, and `get_document_section` chunks leave out `chunkId`. The top-level `resolved` block still names the Pack, Build and checksum. With `true` the output is the same as before. `schemaVersion` stays `1`; this changes the default output from `v0.4.0` on.
   `budget.estimatedTokens` and `truncated` cover the whole JSON-RPC response line, citations included. `truncated: true` on `search_docs` means some of the `topK` hits did not fit the budget. On the `spring-boot` `4.1.2` Pack, five queries at the default budget returned 4 to 5 results instead of 2 to 3 (one query stayed at 2), and the same five results at budget 16,384 took 30 to 40% fewer characters ([#130](https://github.com/KangWooJu/DocLens/issues/130)).

## Use the Agent Skill

[`plugin/skills/research/SKILL.md`](plugin/skills/research/SKILL.md) is a Claude Code skill for the MCP server above. The plugin installs it as `/doclens:research` (from `v0.5.0`); up to `v0.4.0` it was a separate file named `spring-research`. It tells the agent to check `get_status`, read the Spring Boot version from your Gradle or Maven build and list the installed versions in one first turn, confirm that exact version is installed without switching versions, batch independent searches in one turn, search with `search_docs`, widen a hit with `get_document_section`, cite URL, heading path and version for each claim and the `buildId` once per answer, and end with the complete answer, never a progress note. When the Pack does not confirm a claim, the agent drops it if the answer does not depend on it, checks it on the web if the conclusion or fix depends on it (at most 1 `WebSearch` and 2 `WebFetch`, official sources only: the Spring Boot source on GitHub at the project's version tag first, then the docs.spring.io page of that version), and lists whatever is still open in a short "Further lookups" list at the end (what, version, where, how the answer changes). It never tells the user to check something themselves. The skill in `v0.3.0` is the earlier one without this web step.

It needs an MCP server with `get_document_section`, `parentSectionId` and `includeSourcePointer`: `v0.3.0` or later, or one built from source. The `v0.2.0` jar does not work with it.

Without the plugin (for example with a server you registered by hand), install the `v0.4.0` skill from the [`v0.4.0` release](https://github.com/KangWooJu/DocLens/releases/tag/v0.4.0):

```bash
curl -fLO https://github.com/KangWooJu/DocLens/releases/download/v0.4.0/spring-research-SKILL.md
curl -fLO https://github.com/KangWooJu/DocLens/releases/download/v0.4.0/SHA256SUMS
shasum -a 256 -c --ignore-missing SHA256SUMS
mkdir -p ~/.claude/skills/spring-research && mv spring-research-SKILL.md ~/.claude/skills/spring-research/SKILL.md
```

Run it in Claude Code as `/spring-research <question>` (`/doclens:research <question>` with the plugin). Per question it tells the agent to stop at 6 `search_docs` and `get_document_section` calls combined or 24,000 estimated tokens in total. These caps are temporary and not measured yet. It also asks for two last lines: the DocLens call counts and estimated tokens, then `Web: <s>/1 search, <f>/2 fetch`. The web caps are instructions only; Claude Code does not enforce them unless you add a hook.

## Deploy to AWS

[`deploy/aws/README.md`](deploy/aws/README.md) is a manual runbook for three Lightsail VMs in Seoul with systemd units, internal TLS and one private S3 bucket. Whoever deploys provisions the AWS resources (account, S3 bucket, Lightsail VMs, static IPs, IAM users and keys) and keeps their own values in local git-ignored files (`deploy/aws/local.env`, `~/doclens-ops/`). Nothing deployment-specific is committed: the files hold `${NAME}` placeholders only.

First run on AWS (2026-12-01, Lightsail 1 GB / 1 GB / 2 GB): the same Spring Boot `v4.1.2` input gave the same Pack as the Phase 1 run below (89 documents, 710 chunks, 8,216,576 B; only run IDs differ). Collection took 36 min 21 s for 956 requests, the Build 51 s. The runbook's security checks, restart tests, restore drill and MCP path passed.

## Phase 2 measurement

MCP server startup against the real S3 bucket in Seoul on 2026-12-02 (KST), macOS on a home connection, server jar built from `dev` at `a2726a5`. The bucket then held `spring-boot-4.1.2` publications 1 to 3 (8,216,576 B each). One run per case. "Ready after" runs from process start to the first `get_status` that is no longer `STARTING`, `CHECKING`, `DOWNLOADING` or `VERIFYING` (polled every 0.1 s). The server answered `initialize` after 1.2 to 1.4 s in every case.

| Case | Cache before | Manifest GETs | Download | Result | Ready after |
|---|---|---|---|---|---|
| Existing cache (a copy of this PC's cache) | publication 2 installed by hand, no `publication.json` | 4 (1 to 4) | publication 3 | `READY`, `CURRENT`, publication 3 | 3.87 s |
| Empty cache | empty | 4 (1 to 4) | publication 3 | `READY`, `CURRENT` | 3.56 s |
| Second start | publication 3 | 2 (3, 4) | none | `READY`, `CURRENT` | 2.38 s |
| Pack present, `publication.json` missing | publication 3 Pack only | 4 (1 to 4) | none, only `publication.json` written | `READY`, `CURRENT` | 2.63 s |
| Network down (`DOCLENS_S3_ENDPOINT` set to a closed local port) | publication 3 | first GET fails | none | `READY_STALE`, `UPDATE_FAILED`; search answers from publication 3 | 2.10 s |

- GET counts follow from the probe rule and the logged `installed publication n, latest m`; they are not from a request trace.
- Every installed Pack's sha256 matched its file name. `search_docs` for `server.port` returned 3 results with `resolved.publicationSequence` 3 in each `READY` case.
- A GET for a publication that does not exist (4 and 5) with the read-only `doclens-mcp` key returns `403 AccessDenied`, because that key has no `s3:ListBucket`. The server treats it as "not published yet".
- Server jar size: 27,668,889 B (`v0.2.0`) to 36,628,988 B with the AWS SDK S3 client.
- Default budget (4,096 tokens) with `includeSourcePointer` off: fixed queries return up to one more result each than before ([#114](https://github.com/KangWooJu/DocLens/pull/114)).
- A listing with the admin profile showed publications 1, 2 and 3 only, with no gap.

Skill smoke run, same day: Claude Code `2.1.301` in headless mode (`claude -p "/spring-research <question>"`), the skill copied into a scratch project whose `build.gradle.kts` declares Spring Boot `4.1.2`, the server on a copy of the cache above, web tools turned off. Three development questions, one run each. These are not evaluation results and not a baseline.

| Question | DocLens calls (capped / total) | Capped `estimatedTokens` | `get_document_section` | Citations | Wall time |
|---|---|---|---|---|---|
| Change the embedded server port and bind address | 2 / 4 | 6,519 | no | URL, heading path, version, `buildId`, `publicationSequence` | 20.9 s |
| Expose only `health` and `info` over HTTP | 1 / 3 | 3,915 | no | same | 17.5 s |
| Relaxed binding from environment variables | 2 / 4 | 9,118 | yes, by a leaf hit's `parentSectionId` | same | 21.8 s |

- Every run read the version from `build.gradle.kts`, called `get_status` and `list_versions` first, stayed under the caps and ended with the `DocLens:` line.
- Each answer named what the Pack did not confirm. The first run did not find the "Change the HTTP Port" how-to section in two searches, so its answer said `server.port=0` and `-1` were not confirmed.

## Phase 1 measurement

One real run on 2026-11-27 (KST): Spring Boot `v4.1.2` reference docs at commit `634e6fd`, fetched from GitHub by the collector and built by the pipeline jar. The values come from that single run.

| Item | Value |
|---|---|
| Requests / collection time | 956 (951 documents, 4 discovery, 1 robots) / 45 min 47 s |
| Files fetched / bytes | 951 / 1,451,750 B |
| Ready run size | 350,325 B |
| `INVALID_BODY` | 0 |
| Documents (DONE / HELD) | 89 (89 / 0) |
| Sections | 714 |
| Chunks | 710 |
| Pack size | 8,216,576 B (about 7.84 MiB) |
| Build time | 13.3 s, JVM included (10.3 s from Build start to export) |
| `pack_meta` matches the Build row | Yes |
| Processing config hash | `sha256:c1acd88a783105b173d11f0ee4d0c9e384f7e32d82dbedf9bcdd9654b1dcb6e6` |
| Publication / latest `buildId` | 1 / `7f889261-d773-4d86-9df6-76cf42b79010` |

The Build stays well under the 120 s processing read timeout, so the timeout is unchanged.

## License and notices

DocLens code is licensed under the [Apache License 2.0](LICENSE). Releases up to and including
`v0.4.0` were published under the MIT License, and those grants stay as they were.

- [LICENSE](LICENSE): Apache License 2.0 for DocLens code.
- [NOTICE](NOTICE): required notices, including the Spring Boot NOTICE for the documentation in Packs.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md): licenses and notices of the libraries bundled in the `mcp-server` jar and of the Java runtime archives.
- [Disclaimer](docs/legal/DISCLAIMER.md): purpose, non-affiliation and trademark attribution.
- [Sources and collection policy](docs/legal/SOURCES_AND_COLLECTION_POLICY.md): where Pack content comes from and how it is collected.
- [Model attribution](docs/legal/MODEL_ATTRIBUTION.md): the search model, its license and how it is downloaded.

<details>
<summary>Documentation inside Packs</summary>

Packs contain text and code examples from the Spring Boot reference documentation in
[spring-projects/spring-boot](https://github.com/spring-projects/spring-boot), licensed under the
Apache License 2.0. DocLens converts the AsciiDoc sources and splits them into sections and chunks.
Every Pack carries this attribution, and every document URL pins the source commit.

The source is GitHub only: DocLens does not collect from docs.spring.io. Citation links may point
there so you can read the rendered page. Automated access follows the GitHub Terms of Service and
rate limits, a fixed allow-list of hosts and paths, and a minimum interval between requests to the
same host.

</details>

<details>
<summary>Purpose, trademarks and affiliation</summary>

DocLens is a non-commercial personal project that aims to cut the tokens AI agents spend on
documentation lookups and to make their answers more reliable. Rights to the source documentation
stay with its original authors (the Spring project contributors, VMware and Broadcom).
This describes the project; it does not restrict anyone's use under the licenses above.
DocLens is not affiliated with or endorsed by the Spring project, VMware or Broadcom.
Spring is a trademark of Broadcom Inc. and/or its subsidiaries.

</details>

<details>
<summary>Search model</summary>

The `hybrid` search mode uses `intfloat/multilingual-e5-small` (MIT, per its model card) at revision
`ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3`. It is never bundled; it is downloaded from Hugging Face
on your machine, and the server checks its SHA-256.

</details>
