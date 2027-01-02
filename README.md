<p align="center">
  <img src="docs/assets/doclens-banner.png" alt="DocLens" width="760">
</p>

<p align="center">
  <em>The exact Spring docs your project uses, searched locally by your AI agent.</em>
</p>

<p align="center">
  <a href="https://github.com/KangWooJu/DocLens/releases/latest"><img src="https://img.shields.io/github/v/release/KangWooJu/DocLens?style=flat-square&labelColor=0E1512&color=A6E15E" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/java-21-F3E7D3?style=flat-square&labelColor=0E1512" alt="Java 21">
  <img src="https://img.shields.io/badge/spring_boot-4.1-F3E7D3?style=flat-square&labelColor=0E1512" alt="Spring Boot 4.1">
  <img src="https://img.shields.io/badge/python-3.13-F3E7D3?style=flat-square&labelColor=0E1512" alt="Python 3.13">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-F3E7D3?style=flat-square&labelColor=0E1512" alt="Apache-2.0 license"></a>
</p>

<p align="center">
  <a href="#quick-start">Quick Start</a> ·
  <a href="#why">Why</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#use-the-agent-skill">Agent Skill</a> ·
  <a href="#use-the-mcp-server">MCP server</a> ·
  <a href="#development-and-operations">Development</a> ·
  <a href="#license-and-notices">License</a>
</p>

<p align="center">
  <sub>English · <a href="README.ko.md">한국어</a></sub>
</p>

---

Ask a coding agent about Spring Boot and it searches the web, opens pages, and pays tokens for them. It also has to work out by itself which pages match the version in your `build.gradle`.

DocLens gives the agent the official reference docs for the exact version your project uses, from a local file, with a source link on every result.

| Same question, same model | Web research | DocLens | Difference |
|---|---:|---:|---:|
| Time per answer | 29.5 s | **21.1 s** | −29% |
| Input tokens per answer | 110,630 | **75,011** | −32% |
| Estimated API cost per answer | **$0.083** | $0.112 | +35% |
| Answer score (0 to 1) | 0.978 | 0.983 | +0.005 |

<sub>Mean of 16 questions × 5 runs per side, DocLens v1.4.0, Claude Code with Claude Sonnet 5.5, Spring Boot 4.1.2, 2026-12-27.</sub>

<details>
<summary><b>How this was measured, and what it does not show</b></summary>

- **Setup.** Web research used `WebSearch` and `WebFetch`. DocLens used the Agent Skill, which may also make one web search and open two official web pages per question. Run order was random. Input tokens include the pages `WebFetch` hands to a second model.
- **Scoring.** An LLM judge (Claude Opus 5.5, two passes) scored each answer against a fixed checklist without being told which side wrote it.
- **95% confidence intervals** (bootstrap over questions): time −10.6 to −6.3 s, input tokens −49,520 to −21,003, cost +$0.023 to +$0.035, score −0.025 to 0.039.
- **Faster, not cheaper.** The tokens saved are the pages that `WebFetch` hands to a cheaper second model. The answering model itself read more with DocLens: 69,395 input tokens per answer against 50,763.
- **Not better answers.** The average scores were close, and no answer on either side was marked as having a serious error. DocLens scored higher on 2 of the 16 questions and lower on 1 (0.725 against 0.875). DocLens answers had fewer sentences marked as unverified: 1.5 per answer against 3.6.
- **Not a fresh test.** Earlier runs of the same 16 questions showed us problems that this version fixes, so other questions may do worse. With v1.3.0, 4 of the 80 DocLens answers had a serious error, and the time and token savings were 28% and 10%.
- **Smaller savings than before.** On 2026-12-08 the same comparison, with BM25 search and an older Claude Code, showed 40% less time and 46% fewer input tokens at the same cost. Since then web research opens fewer pages per question (2.1 instead of 5.5) and takes less than half the time. We have not established why.
- **Narrow.** One agent, one model, one version. The harness is in [`eval/`](eval/README.md); the final questions and the raw runs are not published.

</details>

> [!NOTE]
> Covered today: the reference documentation of **Spring Boot** 2.7, 3.5, 4.0, 4.1 and 4.2, and of **Spring Framework** 5.3, 6.2, 7.0 and 7.1. See the [exact versions](#choose-packs). Spring Security, Spring Data and other projects are not covered yet; you can [request a Pack](https://github.com/KangWooJu/DocLens/issues/new?template=pack-request-issue-template.md).

## Quick Start

Runs on macOS (Apple silicon) and Linux (x64 and arm64, glibc). [Other platforms](#supported-platforms)

**1. Install.** Run these in Claude Code. No keys and no Java to install.

```text
/plugin marketplace add KangWooJu/DocLens
/plugin install doclens@doclens
```

**2. Wait for the download.** Run `/clear` to start it in the background: about 630 MB in total, of which 487 MB is the search model. Claude tells you on your next message when the server is ready. You can [skip the model](#installation-details); search then uses BM25. This happens only when you install or update.

**3. Connect.** Run `/mcp`, select `plugin:doclens:doclens` and reconnect it.

**4. Ask.**

```text
/doclens:research How do I expose only the health endpoint over HTTP?
```

The skill reads the Spring version from your project, searches the official docs of that version and answers with sources. If it does not connect, see [If DocLens tools are missing](#if-doclens-tools-are-missing).

### Installation details

<details>
<summary><b>Terminal install, downloaded files, skipping the model, updates</b></summary>

- Install from a terminal: `claude plugin marketplace add KangWooJu/DocLens`, then `claude plugin install doclens@doclens`.
- Download location: `~/.claude/plugins/data/doclens-doclens/`. Each file is checked against the byte size and SHA-256 pinned in [`plugin/scripts/assets.lock`](plugin/scripts/assets.lock).
- Packs: the server installs them from this repository's public GitHub Releases. The plugin installs the Spring Boot 4.1.2 Pack unless you [choose other Packs](#choose-packs).
- To skip the search model (`intfloat/multilingual-e5-small`, 487,351,240 bytes), set `DOCLENS_SKIP_MODEL=1` in your shell or in the `env` of your Claude Code settings. Searches then use BM25.
- Update: `/plugin marketplace update doclens`. A running session keeps the version it started with.

</details>

### Choose Packs

A Pack holds the docs of one project version. The plugin installs `spring-boot-4.1.2` unless you choose others: run `/plugin configure doclens@doclens`, list the packIds you want in **Knowledge Packs**, separated by commas, and start a new session.

<details>
<summary><b>All 19 public Packs</b></summary>

| Project | Public packIds |
|---|---|
| Spring Boot | `spring-boot-2.7.18`, `spring-boot-3.5.13`, `spring-boot-3.5.14`, `spring-boot-3.5.15`, `spring-boot-3.5.16`, `spring-boot-4.0.9`, `spring-boot-4.0.10`, `spring-boot-4.0.11`, `spring-boot-4.1.2` (default), `spring-boot-4.1.3`, `spring-boot-4.1.4`, `spring-boot-4.2.0`, `spring-boot-4.2.1` |
| Spring Framework | `spring-framework-5.3.39`, `spring-framework-6.2.19`, `spring-framework-7.0.11`, `spring-framework-7.0.12`, `spring-framework-7.1.0`, `spring-framework-7.1.1` |

</details>

<details>
<summary><b>Terminal command, requirements and limits</b></summary>

- In Claude Code: run `/plugin configure doclens@doclens`.
- In a terminal (Claude Code 2.1.285 or later):

  ```bash
  echo '{"packs":"spring-boot-4.2.0,spring-framework-7.1.0"}' | claude plugin configure doclens@doclens --values-stdin
  ```

Then start a new session. The server downloads the missing Packs (9 to 25 MB each) at startup.

- The setting needs plugin version 1.2.0 or later and Claude Code 2.1.119 or later.
- The list replaces the default, so add `spring-boot-4.1.2` if you still want it. Packs you take off the list stay installed and searchable, but are no longer updated.
- Copy the packIds exactly. With an unknown packId, DocLens reports `UPDATE_FAILED` and says in every answer that it could not confirm freshness. The reason is in `~/.claude/plugins/data/doclens-doclens/cache/logs/server.log`.
- One start downloads for 60 seconds at most. If some Packs are still missing, start another session, or set `DOCLENS_UPDATE_TIMEOUT=5m` in the `env` of your Claude Code settings.
- Without the plugin, list the packIds in `DOCLENS_PACKS` of the [server you register by hand](#use-the-mcp-server).

</details>

### Supported platforms

macOS on Apple silicon and Linux with glibc are supported. Windows x64 is in testing. Intel Macs and Alpine Linux are not supported.

<details>
<summary><b>Platform table</b></summary>

| Platform | Status | Java |
|---|---|---|
| macOS on Apple silicon (arm64) | Supported | Downloaded by the plugin (jlink runtime) |
| Linux x64 and arm64 with glibc | Supported | Downloaded by the plugin (jlink runtime) |
| Windows x64 | In testing | Your own Java 21 or later (`JAVA_HOME` or `java` on `PATH`), copied into the plugin's data directory; needs Git for Windows |
| Intel Mac (osx-x64) | **Not supported** | ONNX Runtime 1.32.0 ships no osx-x64 native library |
| Linux with musl libc (Alpine and others) | Not supported | |

</details>

### If DocLens tools are missing

In the first session after installing, this is expected: the server is still downloading. Wait for Claude's note, then run `/mcp`, select `plugin:doclens:doclens` and reconnect it.

<details>
<summary><b>Still missing: logs, the 15-minute rule, starting over</b></summary>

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

</details>

<details>
<summary><b><code>claude -p</code> only, proxies and corporate CAs</b></summary>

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

</details>

## Why

DocLens moves the repeatable parts of a docs lookup out of the model.

| Code does | The agent still does |
|---|---|
| Collect, clean and index official docs ahead of time | Understand what the question means |
| Match the version your project uses to an installed Pack | Judge whether a source actually supports the answer |
| Check that every cited source exists | Connect several sources into an explanation |
| Return only the relevant sections, within a context budget | Say plainly what the docs do not confirm |

A cited source that exists is not the same as a source that supports the claim. DocLens checks the first; the agent is still responsible for the second.

**A good fit** if you use Claude Code or another MCP client on a Spring project, want answers tied to your exact version, and want doc searches to run on your machine. The skill may still check official web pages for what the docs leave open.

**Not a fit** if you need tutorials, blog posts or Stack Overflow answers, or a project or version without a Pack.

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

The maintainer builds one Pack per documentation version. Your machine downloads it and searches it locally: no remote search service, no extra LLM API, and no writes to your project.

<details>
<summary><b>Packs, the server, the skill and a sample result</b></summary>

- **Sources.** Packs are built from the documentation sources in the project's own GitHub repository (Apache-2.0), not scraped from the docs website. Every result carries its URL, heading path and version.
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

</details>

## Use the Agent Skill

Run `/doclens:research <question>`. The agent checks your version, searches within a budget, cites every claim and lists what the docs did not confirm.

<details>
<summary><b>What the skill tells the agent, and its limits</b></summary>

The skill text is [`plugin/skills/research/SKILL.md`](plugin/skills/research/SKILL.md). It tells the agent to:

- **Check the version.** Pick Spring Boot or Spring Framework by what you ask, read that project's version from your Gradle or Maven build, and search only that exact version. If it is not installed, the agent says so. It never switches to another version.
- **Search.** Split the question into points, search them together with `search_docs`, and widen them with `get_document_section`. Per question it stops at 6 calls of the two tools combined or 24,000 estimated tokens in total.
- **Cite.** Give the URL, heading path and version for each claim.
- **Handle what the docs do not confirm.** Drop it if the answer does not need it. If the conclusion depends on it or you asked for it, check official sources on the web (at most 1 `WebSearch` and 2 `WebFetch` per question). List whatever is still open under "Further lookups" at the end of the answer.
- **Report usage.** End with two lines that count the DocLens and web calls.

These caps are instructions in the prompt. To enforce them, add a Claude Code hook.

</details>

<details>
<summary><b>Install only the skill, without the plugin</b></summary>

For a server you registered by hand. Run it as `/research <question>`.

```bash
mkdir -p ~/.claude/skills/research
curl -fL -o ~/.claude/skills/research/SKILL.md \
  https://raw.githubusercontent.com/KangWooJu/DocLens/v1.4.0/plugin/skills/research/SKILL.md
```

</details>

## Use the MCP server

With the plugin there is nothing to set up. The server provides these tools:

| Tool | What it does |
|---|---|
| `get_status` | Server readiness, installed Builds and search mode |
| `list_projects` | Installed projects |
| `list_versions` | Installed versions of a project |
| `search_docs` | Search within one exact version (`exactVersion`) |
| `get_document_section` | Read a hit's whole section with its subsections |

<details>
<summary><b>Response format and optional arguments</b></summary>

- `get_document_section` returns a section and all its subsections in document order; when the budget runs out it drops whole sections from the end and returns `nextFromOrdinal` to pass back as `fromOrdinal`. Each `search_docs` result carries `parentSectionId` (null for a top-level section), so a hit in a leaf section can be expanded to its parent.
- Both tools take `includeSourcePointer` (boolean, default `false`): `citation.sourcePointer` (DOM path and character offsets per block) is an empty list unless it is `true`.
- Both tools also take `includeProvenance` (boolean, default `false`). Unless it is `true`, each result leaves out the fields (absent, not null) `citation.sourceUrl`, `originalUrl`, `finalUrl`, `blockIds`, `packId`, `buildId` and `checksum`; `search_docs` results also leave out `attributes.chunkId` (same as the result `id`), `lexicalScore`, `vectorScore`, `rrfScore` and `retrievalMode`, and `get_document_section` chunks leave out `chunkId`. The top-level `resolved` block still names the Pack, Build and checksum.
- When two or more subsections of one section are among the `topK` results of `search_docs` and the section itself is not, its first chunk is added after them, so a response can hold more than `topK` results. With `includeProvenance`, such a result has `retrievalMode` `PARENT_INTRO` and no scores. It only takes budget left over by the other results.
- `budget.estimatedTokens` and `truncated` cover the whole JSON-RPC response line, citations included. `truncated: true` on `search_docs` means some of the results did not fit the budget.
- Packs are read once at startup; restart the server to pick up a new publication.

</details>

<details>
<summary><b>Run the server by hand, without the plugin (S3, public channel, environment variables, search model)</b></summary>

For your own deployment's S3 bucket, a Pack you install yourself, or the public Pack channel outside the plugin. Every platform needs JDK 21; see also [Supported platforms](#supported-platforms).

Public Packs are published as GitHub Releases of this repository (the public channel below, no credentials). The server can also install them from your own deployment's S3 bucket at startup, or you install one by hand. Download the server jar from the [latest release](https://github.com/KangWooJu/DocLens/releases/latest) and check it, or build it with `./gradlew :mcp-server:bootJar` (`mcp-server/build/libs/mcp-server-<version>.jar`).

```bash
version=1.4.0
curl -fLO "https://github.com/KangWooJu/DocLens/releases/download/v$version/mcp-server-$version.jar"
curl -fLO "https://github.com/KangWooJu/DocLens/releases/download/v$version/SHA256SUMS"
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

   Search mode. The default is `hybrid`: exact identifier matches first, then BM25 and vector results merged by reciprocal rank fusion (k = 60). The model is never bundled with the jar or a Pack; download `intfloat/multilingual-e5-small` (MIT) at revision `ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3` from Hugging Face into `DOCLENS_MODEL_DIR`:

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

   The server checks both hashes at startup. Without the model, with a wrong file, or for a Pack built without vectors, that Pack answers with BM25 and the server still becomes `READY`: `get_status` shows `search.modeRequested` and, per Build, `modeEffective` with a `reason` (`MODEL_NOT_INSTALLED`, `MODEL_MISMATCH`, `MODEL_UNAVAILABLE`, `PACK_HAS_NO_VECTORS`), and each `search_docs` response that differs from the request carries `retrieval` with the same reason. Set `DOCLENS_SEARCH_MODE=bm25` to use BM25 only. The server sets `ORT_DISABLE_TELEMETRY=1` itself before loading ONNX Runtime. On the `spring-boot` `4.1.2` Pack with vectors (macOS, measured 2026-12-09), `hybrid` added about 680 MiB of resident memory and moved `READY` from 1.9 s to 4.2 s.

   These settings are read only from the server's environment variables; `application.*`, `config/` and `.env` files in the directory the agent starts it from are ignored. The server answers `initialize` at once. Until the update ends, `get_status` reports `CHECKING`, `DOWNLOADING` or `VERIFYING`, and the other tools hold their answer for up to 30 seconds, then return `NOT_READY`. It reads the immutable publication manifests upward from the installed number until the first missing one, downloads only the newest Pack into `<cache>/tmp`, checks its size, sha256 and contents, moves it into `packs/<packId>/<buildId>/` and writes `publication.json` last. Then `get_status` shows `READY` and `CURRENT`. Installed Packs of different pack ids are checked in parallel at startup. After a Pack passes the full check, a release build writes `validated.json` (the file's sha256 and the server version) next to it; a later start of the same release still checks the sha256 against the file name but skips the content checks when the record matches. A new release, a changed file or a missing or broken record means a full check again.

   If anything fails (network, permissions, an invalid manifest or Pack, the time limit), nothing installed is replaced and the server starts with the Packs it has: `READY_STALE` and `UPDATE_FAILED`, or `NOT_READY` and `UPDATE_FAILED` with an empty cache. The reason is in `<cache>/update-state.json` (`errorCode`) and `<cache>/logs/server.log`. When another server process holds `<cache>/install.lock` past the limit, this start skips the update (`STALE_SOURCE`). Older Builds stay on disk.

   Public channel. Each [public Pack](#choose-packs) has its own Release, `pack-<packId>`, which holds publication 1 with vectors (`DOCLENS_CHANNEL_URL=https://github.com/KangWooJu/DocLens/releases/download`). With `DOCLENS_CHANNEL_URL` the server reads the same manifests and Packs from Release `pack-<packId>` of that repository: `packs/<packId>/publications/<n>.json` becomes asset `publication-<n>.json` and `packs/<packId>/<buildId>/<sha256>.pack` becomes `<buildId>.<sha256>.pack`. It uses the JDK's `HttpURLConnection`, https only, and follows exactly one redirect, to `release-assets.githubusercontent.com` or `objects.githubusercontent.com`; any other redirect fails with `REDIRECT_REFUSED`. The size, sha256 and content checks are the same as for S3. `packs/`, `tmp/`, `install.lock` and `update-state.json` then live under `<cache>/channels/<first 12 hex digits of the URL's SHA-256>/`, so switching between the channel and S3 keeps each one's installed Packs and never gives `MANIFEST_CHANGED`. Models and logs stay under `<cache>`. Switching from one S3 bucket to another still needs a different `DOCLENS_CACHE`.

   Proxy and corporate CA. Add the Java properties from [If DocLens tools are missing](#if-doclens-tools-are-missing) to the server registration, for example `claude mcp add doclens -e JAVA_TOOL_OPTIONS="-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>" …`. The JVM prints `Picked up JAVA_TOOL_OPTIONS` on stderr, never on the protocol stdout.

2. Manual install, with updates off (no `DOCLENS_S3_BUCKET`). The server reads `packs/<packId>/<buildId>/<sha256>.pack` under `DOCLENS_CACHE` and checks each file's sha256 at startup:

   ```bash
   export DOCLENS_CACHE="$HOME/Library/Caches/doclens"
   key=$(curl -sf http://127.0.0.1:9090/doclens/packs/<packId>/publications/<sequence>.json | python3 -c "import json,sys;print(json.load(sys.stdin)['objectKey'])")
   mkdir -p "$DOCLENS_CACHE/$(dirname "$key")" && curl -sf -o "$DOCLENS_CACHE/$key" "http://127.0.0.1:9090/doclens/$key"
   claude mcp add doclens -e DOCLENS_CACHE="$DOCLENS_CACHE" -- java -jar /absolute/path/to/mcp-server-<version>.jar
   ```

</details>

## Development and operations

You do not need this to use DocLens. Click a title to expand it.

<details>
<summary><b>Repository layout</b></summary>

| Path | What |
|---|---|
| `knowledge-core/` | Pack format: canonical JSON, Pack writer and reader, shared by `pipeline` and `mcp-server` |
| `embedding-onnx/` | Runs the search model (ONNX Runtime), shared by `pipeline` and `mcp-server` |
| `mcp-server/` | Local STDIO MCP server |
| `pipeline/` | Parse, chunk, store and export Packs |
| `scheduler-server/` | Schedules collection and processing |
| `collector/` | Python collector for the documentation sources on GitHub |
| `contracts/` | JSON Schemas, examples and golden vectors shared across languages |
| `tools/` | Contract checker and release scripts |
| [`eval/`](eval/README.md) | Agent evaluation harness |
| [`bench/`](bench/) | Pipeline and retrieval benches |
| [`deploy/aws/`](deploy/aws/README.md) | AWS deployment runbook |
| `plugin/` | Claude Code plugin: the Agent Skill, the MCP server definition and the first-run download script |
| `.claude-plugin/` | Marketplace file that lists the plugin |
| [`maintenance-cli/`](maintenance-cli/README.md) | Operator tool |

</details>

<details>
<summary><b>Build from source</b></summary>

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

</details>

<details>
<summary><b>Run the local stack</b></summary>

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

</details>

Whoever runs DocLens locally or on AWS provisions the resources it needs (S3 bucket, VMs, accounts and keys). Keep real values only in local git-ignored files; this repository holds `${NAME}` placeholders only.

## Contributing

Bug reports, Pack requests and pull requests are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md) to build and test. Ask questions in [Discussions](https://github.com/KangWooJu/DocLens/discussions). Report security problems privately, as described in [SECURITY.md](SECURITY.md).

## License and notices

DocLens code is licensed under the [Apache License 2.0](LICENSE). Releases up to and including
`v0.4.0` were published under the MIT License, and those grants stay as they were.

- [LICENSE](LICENSE): Apache License 2.0 for DocLens code.
- [NOTICE](NOTICE): required notices, including the Spring Boot and Spring Framework NOTICE texts for the documentation in Packs.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md): licenses and notices of the libraries bundled in the `mcp-server` jar and of the Java runtime archives.
- [Disclaimer](docs/legal/DISCLAIMER.md): purpose, non-affiliation and trademark attribution.
- [Sources and collection policy](docs/legal/SOURCES_AND_COLLECTION_POLICY.md): where Pack content comes from and how it is collected.
- [Model attribution](docs/legal/MODEL_ATTRIBUTION.md): the search model, its license and how it is downloaded.

<details>
<summary>Documentation inside Packs</summary>

Packs contain text and code examples from the Spring Boot reference documentation in
[spring-projects/spring-boot](https://github.com/spring-projects/spring-boot) and the Spring Framework
reference documentation in
[spring-projects/spring-framework](https://github.com/spring-projects/spring-framework), licensed under the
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
