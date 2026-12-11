<p align="center">
  <img src="docs/assets/doclens-banner.png" alt="DocLens" width="760">
</p>

<p align="center">
  <em>AI 에이전트를 위한, 초점 맞춘 공식 문서.</em>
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
  <a href="#왜-필요한가">왜 필요한가</a> ·
  <a href="#동작-방식">동작 방식</a> ·
  <a href="#claude-code-plugin으로-설치">설치</a> ·
  <a href="#진행-상황">진행 상황</a> ·
  <a href="#저장소-구성">구성</a> ·
  <a href="#소스에서-빌드">빌드</a> ·
  <a href="#라이선스와-고지">라이선스</a>
</p>

<p align="center">
  <sub><a href="README.md">English</a> · 한국어</sub>
</p>

---

에이전트가 웹에 Spring Security 7을 묻습니다. 웹은 `WebSecurityConfigurerAdapter`를 쓰는 2019년 블로그 글로 답합니다. 에이전트는 그 글을 믿습니다.

DocLens는 프로젝트가 쓰는 바로 그 버전의 Spring 공식 문서를, 미리 수집·정제·색인한 로컬 파일로 에이전트에게 건넵니다. 문서는 문서 사이트를 긁어 오지 않고, Spring 프로젝트의 GitHub 저장소에 있는 문서 원본(Apache-2.0)으로 만듭니다. 모든 결과에는 출처(URL, 제목 경로, 버전)가 붙습니다. 에이전트는 맞는 버전의 맞는 쪽을 읽고, 어디서 읽었는지 밝힙니다.

> [!NOTE]
> DocLens는 개발 초기 단계입니다. `v0.5.0`부터 Claude Code plugin으로 설치합니다. 명령 두 줄이면 되고, 키가 필요 없으며, macOS와 Linux에서는 Java를 따로 설치하지 않습니다. plugin의 첫 세션이 로컬 MCP 서버, Java 런타임, 검색 모델을 받고, 서버는 이 저장소의 공개 GitHub Release에서 최신 Pack을 설치해 hybrid(BM25와 벡터) 검색으로 찾습니다. `/doclens:research` Skill이 Claude Code의 검색을 안내합니다. 빌드 쪽(scheduler, collector, pipeline)은 로컬 또는 AWS VM 3대에서 실행합니다. 지금 다루는 문서는 Spring Boot 4.1.2 Reference입니다. *예정*으로 표시된 기능은 아직 동작하지 않습니다.

## 왜 필요한가

코딩 에이전트에게 Spring API를 물으면 보통 셋 중 하나를 합니다. 여러 주 버전이 섞인 학습 기억으로 답하거나, 그럴듯한 결과가 나올 때까지 웹 검색을 반복하거나, 문서 페이지를 통째로 컨텍스트에 넣습니다. 셋 모두 토큰과 시간이 들고, 어느 쪽도 버전이 `build.gradle`과 맞는지 확인하지 않습니다.

DocLens는 반복되는 일을 모델 밖으로 옮깁니다.

| 코드가 하는 일 | 에이전트에 남는 일 |
|---|---|
| 공식 문서를 미리 수집·정제·색인 | 질문의 의도 이해 |
| 프로젝트 버전과 설치된 Pack의 일치 확인 | 출처가 실제로 답을 뒷받침하는지 판단 |
| 인용한 출처의 존재 확인 | 여러 출처를 이어 설명 |
| 관련 절만 컨텍스트 예산 안에서 반환 | 문서로 확인되지 않은 내용을 그대로 밝히기 |

출처가 존재한다는 것과 그 출처가 주장을 뒷받침한다는 것은 다릅니다. DocLens는 앞의 것을 확인하고, 뒤의 판단은 여전히 에이전트의 몫입니다.

## 동작 방식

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

- **Knowledge Pack.** 문서 버전마다 SQLite 파일 하나입니다. 문서, 섹션, 청크, 코드 변형, 식별자, 링크, 전문 검색 색인이 들어 있습니다. 논리 내용 해시로 빌드가 달라도 같은 내용인지 알 수 있습니다. Reader는 검색 전에 Pack 전체를 검증합니다.
- **로컬 MCP 서버**. 사용자 PC에서 STDIO로 실행되고, 설치된 Pack만으로 답합니다. 원격 검색 서비스가 없어 검색 요청이 PC 밖으로 나가지 않습니다. 읽기 전용이라 프로젝트 파일을 고치거나 셸 명령을 실행하지 않습니다.
- **Agent Skill**. 어떤 버전을 확인하고, 예산 안에서 어떻게 검색하고, 어떻게 인용할지 에이전트에게 알려 주는 프롬프트 파일입니다. 별도 LLM API 없이 사용자의 에이전트가 직접 씁니다.

검색 결과 형태(Spring Boot 4.1.2 Pack에 `search_docs`를 호출한 결과를 줄임):

```
spring-boot@4.1.2 · Endpoints › Hypermedia for Actuator Web Endpoints
https://docs.spring.io/spring-boot/4.1/reference/actuator/endpoints.html#actuator.endpoints.hypermedia
source: https://github.com/spring-projects/spring-boot/blob/634e6fd…/actuator/endpoints.adoc?plain=1#L344
  (section text, code variants, block ids and source pointers follow)
```

## 진행 상황

| 단계 | 내용 | 상태 |
|---|---|---|
| A | 언어 간 계약, Pack v1 Writer와 검증 Reader | 완료 |
| B | `mcp-server`: 설치된 Pack 검색 | 완료 |
| C | `pipeline`: 공식 문서 파싱·청킹 | 완료 |
| D | `pipeline`: 저장과 Pack 내보내기 | 완료 |
| E | `collector`: 공식 문서 수집(출처: Spring Boot GitHub 저장소) | 완료 |
| F | `scheduler-server`와 로컬 전체 실행 | 완료([`v0.1.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.1.0), 2026-11-27) |
| G | AWS 배포 | 완료([`v0.2.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.2.0), 2026-12-02) |
| | MCP: 시작 시 S3 갱신, `get_document_section`, 선택형 source pointer | 완료([`v0.3.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.3.0), 2026-12-02) |
| | Agent Skill: [`plugin/skills/research`](plugin/skills/research/SKILL.md) (`v0.4.0`까지 `spring-research`) | 완료([`v0.3.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.3.0), 2026-12-02. 웹 보완 단계는 [`v0.4.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.4.0), 2026-12-08) |
| | MCP: 검색 결과 압축(`includeProvenance` 기본 `false`) | 완료([`v0.4.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.4.0), 2026-12-08) |
| | Agent 평가 도구([`eval/`](eval/README.md))와 pipeline 측정 도구([`bench/pipeline/`](bench/pipeline/README.md)) | 완료([`v0.4.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.4.0), 2026-12-08) |
| | 첫 실행 받기를 하는 Claude Code plugin, 공개 Pack Release 채널, hybrid 검색 기본값, jlink Java 런타임, Apache-2.0 | 완료([`v0.5.0`](https://github.com/KangWooJu/DocLens/releases/tag/v0.5.0), 2026-12-10) |
| | pipeline 법적 검사가 라이선스 위반 Build를 업로드 전에 막음(pipeline 마이그레이션 V006) | 완료([`v0.5.1`](https://github.com/KangWooJu/DocLens/releases/tag/v0.5.1), 2026-12-11) |

## 저장소 구성

| 경로 | 내용 |
|---|---|
| `knowledge-core/` | Pack 형식: canonical JSON, Pack Writer·Reader. `pipeline`과 `mcp-server`가 함께 사용 |
| `mcp-server/` | 로컬 STDIO MCP 서버 |
| `pipeline/` | 파싱, 청킹, 저장, Pack 내보내기 |
| `scheduler-server/` | 수집·가공 일정 관리 |
| `collector/` | GitHub 문서 원본 Python 수집기 |
| `contracts/` | 언어 간 공유 JSON Schema, 예시, golden 값 |
| `tools/` | 계약 검사 스크립트 |
| `plugin/` | Claude Code plugin: Agent Skill, MCP 서버 정의, 첫 실행 받기 스크립트(`v0.5.0`부터) |
| `.claude-plugin/` | plugin을 등록한 마켓플레이스 파일 |
| `maintenance-cli/` | 운영 도구 *(예정)* |

## 소스에서 빌드

JDK 21과 [uv](https://docs.astral.sh/uv/)가 필요합니다.

```bash
./gradlew build
```

```bash
cd collector && uv sync && uv run pytest
```

```bash
uv run --no-project --python 3.13 --with jsonschema==4.26.0 python tools/check_contracts.py
```

## 로컬 스택 실행

Docker와 Compose가 필요합니다. `.env.example`을 `.env`로 복사해 collector와 S3 값을 채우고, 아래 명령은 모두 저장소 루트에서 실행합니다.

1. 토큰: `scheduler`와 `operator`마다 한 번씩 실행합니다. scheduler 실행의 첫 줄은 `.env`의 `DOCLENS_SCHEDULER_TOKEN`에, operator 첫 줄은 셸의 `DOCLENS_OPERATOR_TOKEN`에 두고, 둘째 줄로 `DOCLENS_CALLER_TOKENS=scheduler:<hash>,operator:<hash>`를 채웁니다.

   ```bash
   python3 -c "import secrets,hashlib;t=secrets.token_urlsafe(32);print(t);print(hashlib.sha256(t.encode()).hexdigest())"
   ```

2. 요청 틀: `registry import`, `probe`, `approve`로 원본을 승인한 뒤 만듭니다.

   ```bash
   mkdir -p .local && (cd collector && uv run python -m collector request <sourceId>...) > .local/collection-request.json
   ```

3. 띄운 뒤 `docker compose logs pipeline | grep 'processing config'`의 `sha256:…`를 `.env`의 `DOCLENS_SCHEDULER_PROCESSING_CONFIG_HASH`에 넣고 scheduler를 다시 띄웁니다(`docker compose --profile app up -d scheduler`). hash가 바뀌는 업데이트(파서, 프로필, 법적 원본 고정본, 고정 법적 문구 변경) 뒤에도 같은 절차를 다시 밟습니다. 그 전까지 pipeline은 처리 요청을 `processingConfigHash` 불일치로 거절합니다.

   ```bash
   ./gradlew :pipeline:bootJar :scheduler-server:bootJar
   docker compose --profile app --profile worker up -d --wait
   ```

4. 지금 수집(출력 `{"result":"CREATED|DUPLICATE_SLOT|ACTIVE_RUN_EXISTS","runId":…}`):

   ```bash
   docker compose run --rm scheduler --spring.profiles.active=command collect-now <label>
   ```

postgres 서비스는 pgvector가 들어간 PostgreSQL 17(`pgvector/pgvector:0.8.7-pg17-trixie`, `postgres:17`과 같은 Debian 기반)입니다. 기존 `postgres-data` 볼륨을 그대로 열고, `docker compose up -d postgres`가 새 이미지로 컨테이너를 다시 만듭니다.

pipeline과 scheduler 컨테이너는 `pipeline/build/libs`, `scheduler-server/build/libs`의 jar를 그대로 실행합니다. 스택이 도는 동안 jar를 다시 빌드하지 말고, 먼저 `docker compose --profile app --profile worker down`으로 내립니다.

로컬 스택은 평문 HTTP로 통신합니다. 그 밖의 환경에서 `collector api`는 인증서와 키를 주면 HTTPS로 응답하고(`--ssl-certfile <cert.pem> --ssl-keyfile <key.pem>`), collector는 `DOCLENS_S3_REGION` 지역으로 S3 요청에 서명합니다(설정하지 않으면 `us-east-1`).

## Claude Code plugin으로 설치

Claude Code 안에서:

```text
/plugin marketplace add KangWooJu/DocLens
/plugin install doclens@doclens
```

터미널에서는 `claude plugin marketplace add KangWooJu/DocLens`, `claude plugin install doclens@doclens`입니다.

plugin에는 `/doclens:research` Skill과 DocLens MCP 서버가 함께 들어 있습니다. 첫 세션은 Java 런타임, 서버 jar, 검색 모델(`intfloat/multilingual-e5-small`, 487,351,240 바이트)을 뒤에서 `~/.claude/plugins/data/doclens-doclens/`로 받고, 파일마다 [`plugin/scripts/assets.lock`](plugin/scripts/assets.lock)에 고정한 바이트 크기와 SHA-256으로 확인합니다. 서버는 이 저장소의 공개 GitHub Release에서 키나 환경 변수 없이 Pack을 설치합니다. 첫 세션에는 아직 DocLens Tool이 없습니다([DocLens Tool이 보이지 않을 때](#doclens-tool이-보이지-않을-때) 참고). 모델을 받지 않으려면(그러면 검색은 BM25를 씁니다) 셸이나 Claude Code 설정의 `env`에 `DOCLENS_SKIP_MODEL=1`을 넣습니다. 새 버전은 `/plugin marketplace update doclens`로 받고, 실행 중인 세션은 시작할 때의 버전을 그대로 씁니다.

그다음 Claude Code에서 묻습니다. 예: `/doclens:research HTTP로 health 엔드포인트만 노출하려면 어떻게 하나요?`

### 지원 플랫폼

| 플랫폼 | 상태 | Java |
|---|---|---|
| Apple silicon(arm64) macOS | 지원 | plugin이 받음(jlink 런타임) |
| glibc 기반 Linux x64, arm64 | 지원 | plugin이 받음(jlink 런타임) |
| Windows x64 | 시험 중 | 본인의 Java 21 이상(`JAVA_HOME` 또는 `PATH`의 `java`)을 plugin 데이터 디렉터리로 복사해 씀. Git for Windows 필요 |
| Intel Mac(osx-x64) | **지원하지 않음** | ONNX Runtime 1.32.0에 osx-x64 네이티브 라이브러리가 없음 |
| musl libc Linux(Alpine 등) | 지원하지 않음 | |

### v0.4.0에서 옮기기

`v0.4.0`까지는 서버 jar, 모델, `spring-research` Skill을 직접 설치했습니다. plugin을 설치하기 전에:

1. `claude mcp remove doclens`(추가했던 scope로). plugin 서버와 Tool이 둘씩 보이지 않게 합니다.
2. `rm -r ~/.claude/skills/spring-research`. 옛 Skill은 옛 Tool 이름(`mcp__doclens__…`)을 안내합니다.
3. 위처럼 plugin을 설치합니다.
4. 선택, 모델을 다시 받지 않으려면: `mkdir -p ~/.claude/plugins/data/doclens-doclens/cache/models`,
   `cp -R ~/Library/Caches/doclens/models/de8f265ef64a80615389630b4c7c8fc42965532653f38bf0702984c89b75ff27 ~/.claude/plugins/data/doclens-doclens/cache/models/`.
   plugin이 복사한 파일의 크기와 hash를 한 번 확인하고, 다르면 다시 받습니다.
5. 선택: `~/Library/Caches/doclens`를 지웁니다. plugin은 자기 캐시를 씁니다.

자기 S3 버킷을 쓰는 운영자는 지금처럼 `DOCLENS_S3_*`로 서버를 직접 등록합니다([MCP 서버 사용](#mcp-서버-사용)). 벡터 Pack에는 `v0.5.0` 이후 서버가 필요합니다.

### DocLens Tool이 보이지 않을 때

설치 뒤 첫 세션은 Java 런타임과 서버를 뒤에서 받으므로 그 세션에는 DocLens Tool이 없습니다. 정상 동작입니다.

1. 받기가 끝나면 plugin이 Claude에게 알림을 넘기고, 다음 메시지에서 Claude가 알려 줍니다.
   `~/.claude/plugins/data/doclens-doclens/fetch.log`에 `mcp-server.jar`의 `ok` 줄이 있는지 직접 봐도 됩니다.
   실행 중인 세션 안에서 plugin을 설치했다면 먼저 `/clear`를 실행합니다.
2. `/mcp`에서 `plugin:doclens:doclens`를 골라 다시 연결합니다.
3. Claude Code를 다시 시작해도 도움이 되지 않습니다. Claude Code는 최근 15분 안에 실패한 plugin 서버를
   건너뛰므로 15분 안의 새 세션에도 DocLens Tool이 없습니다. `/mcp`로 다시 연결합니다.
4. 터미널의 `claude mcp list`는 15분 규칙과 상관없이 모든 서버를 한 번 시도하고, DocLens가 시작되는지 보여 줍니다.
5. 받기 문제: `~/.claude/plugins/data/doclens-doclens/fetch.log`의 마지막 줄을 봅니다.
   `fail`은 curl 종료 코드와 HTTP 상태를, `busy`는 다른 세션이 받는 중임을 뜻합니다.
6. 처음부터 다시 하려면 `~/.claude/plugins/data/doclens-doclens/`를 지우고 새 세션을 시작합니다.

`claude -p`만 쓰는 경우: `-p` 실행이 끝나면 뒤에서 받던 작업도 멈추므로 검색 모델 받기가 끝나지 않을 수 있습니다.
터미널에서 한 번 직접 받습니다(끝나면 JSON 한 줄을 출력합니다):

    CLAUDE_PLUGIN_DATA=~/.claude/plugins/data/doclens-doclens \
      sh ~/.claude/plugins/cache/doclens/doclens/<version>/scripts/fetch.sh runtime server model

프록시 뒤: 받기 스크립트는 `HTTPS_PROXY`를 읽는 curl을 씁니다. Java는 읽지 않고, Linux에서는
`-Djava.net.useSystemProxies=true`도 읽지 않습니다. `JAVA_TOOL_OPTIONS=-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>`를 설정합니다.
macOS와 Windows에서는 `-Djava.net.useSystemProxies=true`가 시스템 프록시 설정을 씁니다.
네트워크가 TLS 인증서를 사내 CA로 바꾸는 경우:
- Windows: `-Djavax.net.ssl.trustStoreType=Windows-ROOT`는 Windows ROOT 인증서 저장소를 씁니다.
- macOS: `-Djavax.net.ssl.trustStoreType=KeychainStore`는 모든 연결이 사내 CA를 거치고 그 CA가 키체인에 있을 때만 씁니다
  (JDK 21.0.2에서 Keychain 저장소에는 공개 루트가 없었습니다).
- 모든 OS: `<java.home>/lib/security/cacerts`를 복사하고
  `keytool -importcert -keystore <사본> -storepass changeit -alias corporate-ca -file <ca.pem>`로 CA를 더한 뒤
  `-Djavax.net.ssl.trustStore=<사본>`을 줍니다.

## MCP 서버 사용

위 plugin이 이 절의 설정을 모두 대신합니다. 이 절은 서버를 직접 실행할 때 봅니다: 본인 배포의 S3 버킷, plugin 밖에서 쓰는 공개 Pack 채널, 직접 설치한 Pack. [지원 플랫폼](#지원-플랫폼)을 봅니다. plugin 없이 쓸 때는 모든 플랫폼에 JDK 21이 필요합니다.

공개 Pack은 이 저장소의 GitHub Release로 배포합니다(아래 공개 채널, 자격 증명 없음). 서버는 시작할 때 본인 배포의 S3 버킷에서 Pack을 설치할 수도 있고, 직접 설치해도 됩니다. 서버 jar는 [`v0.5.1` 릴리스](https://github.com/KangWooJu/DocLens/releases/tag/v0.5.1)에서 받아 확인하거나, `./gradlew :mcp-server:bootJar`로 빌드합니다(`mcp-server/build/libs/mcp-server-<version>.jar`).

```bash
curl -fLO https://github.com/KangWooJu/DocLens/releases/download/v0.5.1/mcp-server-0.5.1.jar
curl -fLO https://github.com/KangWooJu/DocLens/releases/download/v0.5.1/SHA256SUMS
shasum -a 256 -c --ignore-missing SHA256SUMS
```

1. 시작 때 S3에서 갱신합니다. 읽기 전용 `doclens-mcp` 액세스 키(`packs/*` GetObject만)를 이름 있는 profile에 저장합니다. 키는 `~/.aws/credentials`에만 있고 에이전트 설정에는 넣지 않습니다. 그다음 서버를 등록합니다. Claude Code 예:

   ```bash
   aws configure --profile doclens-mcp
   claude mcp add doclens \
     -e DOCLENS_S3_BUCKET=<bucket> \
     -e DOCLENS_S3_REGION=ap-northeast-2 \
     -e DOCLENS_S3_PROFILE=doclens-mcp \
     -e DOCLENS_PACKS=spring-boot-4.1.2 \
     -- java -jar /absolute/path/to/mcp-server-<version>.jar
   ```

   | 변수 | 뜻 | 없을 때 |
   |---|---|---|
   | `DOCLENS_S3_BUCKET` | `packs/<packId>/publications/<n>.json`이 있는 버킷 | 갱신 없이 설치된 Pack만 사용(`READY_STALE`, `STALE_SOURCE`) |
   | `DOCLENS_S3_REGION` | 서명 region | 버킷을 주면 필수, 없으면 `UPDATE_FAILED` |
   | `DOCLENS_S3_PROFILE` | `~/.aws/credentials` 또는 `~/.aws/config`의 profile. `AWS_PROFILE`과 기본 자격 체인은 쓰지 않음. 자격이 없는 profile이면 `UPDATE_FAILED` | 버킷을 주면 필수, 없으면 `UPDATE_FAILED` |
   | `DOCLENS_S3_ENDPOINT` | 선택, S3 호환 endpoint, path-style(로컬 S3Mock: `http://127.0.0.1:9090`). 다른 곳에 설정한 endpoint URL(`AWS_ENDPOINT_URL*`, profile의 `endpoint_url`)은 무시 | 리전 AWS S3 endpoint |
   | `DOCLENS_CHANNEL_URL` | S3 대신 쓰는 공개 GitHub Release 채널, 자격 없음: `https://github.com/<owner>/<repo>/releases/download`(끝의 `/` 하나는 무시). `DOCLENS_S3_BUCKET`과 함께 주면 `UPDATE_FAILED`(`CONFIG_INVALID`) | 채널 없음 |
   | `DOCLENS_PACKS` | 쉼표로 나눈 packId, `<project>-<x.y.z>` | 이미 설치된 packId |
   | `DOCLENS_UPDATE_TIMEOUT` | 설치 잠금 대기를 포함한 갱신 전체 상한(`60s`, `2m`, 단위 없는 숫자는 초). 잘못된 값이면 `60s`로 시작하고 `UPDATE_FAILED` | `60s` |
   | `DOCLENS_CACHE` | 캐시 루트, 절대 경로 | macOS `~/Library/Caches/doclens`, Windows `%LOCALAPPDATA%\doclens\cache`, 그 밖에는 `$XDG_CACHE_HOME/doclens` 또는 `~/.cache/doclens` |
   | `DOCLENS_SEARCH_MODE` | `bm25`, `vector`, `hybrid`. 모르는 값이면 `bm25`로 답함 | `hybrid` |
   | `DOCLENS_MODEL_DIR` | 아래 검색 모델 파일이 있는 폴더, 절대 경로(상대 경로는 무시) | `<cache>/models/de8f265ef64a80615389630b4c7c8fc42965532653f38bf0702984c89b75ff27` |

   `DOCLENS_S3_ENDPOINT`가 없으면 표준 AWS 파티션 endpoint `s3.<region>.amazonaws.com`만 씁니다. 그 밖의 endpoint는 `DOCLENS_S3_ENDPOINT`로 지정합니다.

   검색 방식. `v0.5.0`부터 기본값은 `hybrid`입니다. 정확한 식별자 일치를 먼저 두고, BM25와 벡터 결과를 reciprocal rank fusion(k = 60)으로 합칩니다. 모델은 jar나 Pack에 넣지 않습니다. Hugging Face의 `intfloat/multilingual-e5-small`(MIT) revision `ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3`을 `DOCLENS_MODEL_DIR`에 내려받습니다.

   ```bash
   dir="$DOCLENS_CACHE/models/de8f265ef64a80615389630b4c7c8fc42965532653f38bf0702984c89b75ff27"
   base=https://huggingface.co/intfloat/multilingual-e5-small/resolve/ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3
   mkdir -p "$dir/onnx"
   curl -fL -o "$dir/onnx/model.onnx" "$base/onnx/model.onnx"
   curl -fL -o "$dir/tokenizer.json" "$base/tokenizer.json"
   ```

   | 파일 | 바이트 | SHA-256 |
   |---|---:|---|
   | `onnx/model.onnx` | 470,268,510 | `ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665` |
   | `tokenizer.json` | 17,082,730 | `0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39` |

   서버는 시작할 때 두 hash를 확인합니다. 모델이 없거나 파일이 다르거나 벡터 없이 만든 Pack이면 그 Pack은 BM25로 답하고 서버는 그대로 `READY`가 됩니다. `get_status`는 `search.modeRequested`와 Build별 `modeEffective`, `reason`(`MODEL_NOT_INSTALLED`, `MODEL_MISMATCH`, `MODEL_UNAVAILABLE`, `PACK_HAS_NO_VECTORS`)을 보여 주고, 요청과 다르게 답한 `search_docs` 응답에는 같은 사유의 `retrieval`이 붙습니다. `v0.4.0` 동작과 출력을 바이트까지 그대로 쓰려면 `DOCLENS_SEARCH_MODE=bm25`를 지정합니다. 서버는 ONNX Runtime을 올리기 전에 `ORT_DISABLE_TELEMETRY=1`을 스스로 설정합니다. 벡터가 있는 `spring-boot` `4.1.2` Pack에서(macOS, 2026-12-09 측정) `hybrid`는 상주 메모리를 약 680 MiB 늘렸고 `READY`를 1.9초에서 4.2초로 늦췄습니다.

   이 설정은 서버의 환경 변수에서만 읽습니다. 에이전트가 서버를 띄우는 디렉터리의 `application.*`, `config/`, `.env` 파일은 읽지 않습니다. 서버는 `initialize`에 바로 응답합니다. 갱신이 끝날 때까지 `get_status`는 `CHECKING`, `DOWNLOADING`, `VERIFYING`을 보여 주고 나머지 Tool은 `NOT_READY`를 돌려줍니다. 설치된 번호부터 위로 불변 publication manifest를 처음 없는 번호까지 읽고, 가장 새 Pack 하나만 `<cache>/tmp`로 받아 크기, sha256, 내용을 확인한 뒤 `packs/<packId>/<buildId>/`로 옮기고 마지막에 `publication.json`을 씁니다. 그러면 `get_status`가 `READY`, `CURRENT`가 됩니다.

   실패하면(망, 권한, 잘못된 manifest나 Pack, 시간 상한) 설치된 것을 바꾸지 않고 있는 Pack으로 시작합니다. 결과는 `READY_STALE`과 `UPDATE_FAILED`, 캐시가 비어 있으면 `NOT_READY`와 `UPDATE_FAILED`입니다. 이유는 `<cache>/update-state.json`(`errorCode`)과 `<cache>/logs/server.log`에 있습니다. 다른 서버 프로세스가 상한을 넘겨 `<cache>/install.lock`을 쥐고 있으면 이번 시작은 갱신을 건너뜁니다(`STALE_SOURCE`). 옛 Build는 디스크에 남습니다.

   공개 채널. 첫 공개 Pack Release [`pack-spring-boot-4.1.2`](https://github.com/KangWooJu/DocLens/releases/tag/pack-spring-boot-4.1.2)에 벡터가 든 발행 1이 있습니다(`DOCLENS_CHANNEL_URL=https://github.com/KangWooJu/DocLens/releases/download`). `DOCLENS_CHANNEL_URL`을 주면 서버는 같은 manifest와 Pack을 그 저장소의 Release `pack-<packId>`에서 읽습니다. `packs/<packId>/publications/<n>.json`은 자산 `publication-<n>.json`, `packs/<packId>/<buildId>/<sha256>.pack`은 `<buildId>.<sha256>.pack`입니다. JDK의 `HttpURLConnection`으로 https만 쓰고, 리다이렉트는 `release-assets.githubusercontent.com`이나 `objects.githubusercontent.com`으로 가는 한 번만 따릅니다. 그 밖의 리다이렉트는 `REDIRECT_REFUSED`로 실패합니다. 크기, sha256, 내용 확인은 S3와 같습니다. 이때 `packs/`, `tmp/`, `install.lock`, `update-state.json`은 `<cache>/channels/<URL SHA-256 앞 16진수 12자>/` 아래에 둡니다. 그래서 채널과 S3를 오가도 각자 설치한 Pack이 남고 `MANIFEST_CHANGED`가 나지 않습니다. 모델과 로그는 `<cache>` 아래 그대로입니다. S3 버킷끼리 바꿀 때는 지금처럼 `DOCLENS_CACHE`도 바꿉니다.

   프록시와 TLS. Java는 `HTTPS_PROXY`를 읽지 않고, Linux에서는 `-Djava.net.useSystemProxies=true`도 읽지 않습니다(macOS JDK 21, Linux Temurin 21에서 확인). 프록시는 시스템 속성으로 줍니다. 예: `claude mcp add doclens -e JAVA_TOOL_OPTIONS="-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>" …`. JVM은 `Picked up JAVA_TOOL_OPTIONS`를 stderr에 쓰고 프로토콜 stdout에는 쓰지 않습니다. macOS와 Windows에서는 `-Djava.net.useSystemProxies=true`로 시스템 프록시 설정을 쓸 수도 있습니다. 회사 CA가 TLS 인증서를 바꾸는 망이면:
   - Windows: `-Djavax.net.ssl.trustStoreType=Windows-ROOT`는 JDK의 CA 목록 대신 현재 사용자의 Windows ROOT 인증서 저장소를 씁니다.
   - macOS: `-Djavax.net.ssl.trustStoreType=KeychainStore`는 JDK의 CA 목록 대신 macOS 키체인을 씁니다. JDK 21.0.2에서는 공개 루트 인증서가 없어 github.com TLS 연결이 실패했으므로, 모든 연결이 회사 CA를 거치고 그 CA가 키체인에 있을 때만 씁니다.
   - 모든 OS: `<java.home>/lib/security/cacerts`를 복사하고 `keytool -importcert -keystore <사본> -storepass changeit -alias corporate-ca -file <ca.pem>`으로 CA를 더한 뒤 `-Djavax.net.ssl.trustStore=<사본>`을 줍니다.

2. 직접 설치(갱신 끔, `DOCLENS_S3_BUCKET` 없음). 서버는 `DOCLENS_CACHE` 아래 `packs/<packId>/<buildId>/<sha256>.pack`을 읽고, 시작할 때 파일마다 sha256을 확인합니다.

   ```bash
   export DOCLENS_CACHE="$HOME/Library/Caches/doclens"
   key=$(curl -sf http://127.0.0.1:9090/doclens/packs/<packId>/publications/<sequence>.json | python3 -c "import json,sys;print(json.load(sys.stdin)['objectKey'])")
   mkdir -p "$DOCLENS_CACHE/$(dirname "$key")" && curl -sf -o "$DOCLENS_CACHE/$key" "http://127.0.0.1:9090/doclens/$key"
   claude mcp add doclens -e DOCLENS_CACHE="$DOCLENS_CACHE" -- java -jar /absolute/path/to/mcp-server-0.5.1.jar
   ```

3. Tool: `get_status`, `list_projects`, `list_versions`, `search_docs`, `get_document_section`(`exactVersion` 필수). Pack은 시작할 때 한 번 읽으므로 새 발행을 쓰려면 서버를 다시 시작합니다.
   `get_document_section`은 절과 그 하위 절 전체를 문서 순서로 돌려주고, 예산을 넘으면 뒤에서부터 절 단위로 빼고 `nextFromOrdinal`을 줍니다. 이 값을 `fromOrdinal`로 넘기면 이어 읽습니다. `search_docs` 결과마다 `parentSectionId`(최상위 절이면 null)가 있어, 하위 절이 없는 절에서 찾은 결과를 부모 절 트리로 넓힐 수 있습니다.
   두 Tool 모두 `includeSourcePointer`(boolean, 기본 `false`)를 받습니다. `true`가 아니면 `citation.sourcePointer`(블록별 DOM 경로와 문자 위치)는 빈 목록입니다.
   두 Tool 모두 `includeProvenance`(boolean, 기본 `false`)도 받습니다. `true`가 아니면 결과마다 `citation.sourceUrl`, `originalUrl`, `finalUrl`, `blockIds`, `packId`, `buildId`, `checksum` 필드를 뺍니다(null이 아니라 필드 없음). `search_docs` 결과는 `attributes.chunkId`(결과 `id`와 같음), `lexicalScore`, `vectorScore`, `rrfScore`, `retrievalMode`도 빼고, `get_document_section` 청크는 `chunkId`를 뺍니다. 최상위 `resolved`에는 Pack, Build, checksum이 그대로 있습니다. `true`면 이전과 같은 출력입니다. `schemaVersion`은 `1` 그대로이고, `v0.4.0`부터 기본 출력이 바뀝니다.
   `budget.estimatedTokens`와 `truncated`는 인용을 포함한 JSON-RPC 응답 한 줄 전체 기준입니다. `search_docs`의 `truncated: true`는 `topK` 결과 일부가 예산에 들어가지 않았다는 뜻입니다. `spring-boot` `4.1.2` Pack에서 질의 다섯 개를 기본 예산으로 보내면 결과가 2~3개에서 4~5개로 늘었고(한 질의는 2개 그대로), 예산 16,384에서 같은 결과 다섯 개의 문자 수는 30~40% 줄었습니다([#130](https://github.com/KangWooJu/DocLens/issues/130)).

## Agent Skill 사용

[`plugin/skills/research/SKILL.md`](plugin/skills/research/SKILL.md)는 위 MCP 서버를 쓰는 Claude Code Skill입니다. plugin은 이 Skill을 `/doclens:research`로 설치합니다(`v0.5.0`부터). `v0.4.0`까지는 `spring-research`라는 별도 파일이었습니다. 에이전트에게 첫 턴에서 `get_status` 확인, Gradle이나 Maven 빌드 파일의 Spring Boot 버전 읽기, 설치 버전 목록 조회를 함께 하고, 버전을 바꾸지 않고 그 정확한 버전이 설치됐는지 확인하도록 지시합니다. 서로 의존하지 않는 검색은 한 턴에 함께 보내도록 지시합니다. 이어서 `search_docs`로 찾고 `get_document_section`으로 넓혀 읽은 뒤, 주장마다 URL, heading path, 버전을 인용하고 `buildId`는 답변에 한 번 적도록 지시합니다. 진행 상황 안내로 끝내지 않고 완성된 답변으로 끝내도록 지시합니다. Pack으로 확인되지 않는 주장은 답이 기대지 않으면 빼고, 결론이나 해결책이 기대면 웹으로 확인하며(질문당 `WebSearch` 1회, `WebFetch` 2회, 공식 출처만: 프로젝트 버전 태그의 Spring Boot GitHub 원본을 먼저, 다음으로 그 버전의 docs.spring.io 페이지), 그래도 남은 것은 답 끝의 짧은 "Further lookups" 목록(찾을 대상, 버전, 위치, 결과가 다르면 답이 어떻게 바뀌는지)에 적도록 지시합니다. 사용자에게 직접 확인하라는 문장은 쓰지 않도록 지시합니다. `v0.3.0`의 Skill은 이 웹 단계가 없는 이전 Skill입니다.

`get_document_section`, `parentSectionId`, `includeSourcePointer`가 있는 MCP 서버가 필요합니다. `v0.3.0` 이후 릴리스나 소스에서 빌드한 서버를 쓰고, `v0.2.0` jar로는 동작하지 않습니다.

plugin 없이 쓸 때는(예: 직접 등록한 서버) [`v0.4.0` 릴리스](https://github.com/KangWooJu/DocLens/releases/tag/v0.4.0)에서 `v0.4.0` Skill을 받습니다.

```bash
curl -fLO https://github.com/KangWooJu/DocLens/releases/download/v0.4.0/spring-research-SKILL.md
curl -fLO https://github.com/KangWooJu/DocLens/releases/download/v0.4.0/SHA256SUMS
shasum -a 256 -c --ignore-missing SHA256SUMS
mkdir -p ~/.claude/skills/spring-research && mv spring-research-SKILL.md ~/.claude/skills/spring-research/SKILL.md
```

Claude Code에서 `/spring-research <질문>`(plugin은 `/doclens:research <질문>`)으로 실행합니다. 질문 하나에 `search_docs`와 `get_document_section`을 합쳐 6회, 추정 토큰 합 24,000에서 멈추도록 지시합니다. 이 상한은 측정 전 임시값입니다. 답의 마지막 두 줄에 DocLens 호출 수와 추정 토큰 합, 그리고 `Web: <s>/1 search, <f>/2 fetch`를 적도록 지시합니다. 웹 상한은 지시일 뿐이며, hook을 따로 두지 않으면 Claude Code가 강제하지 않습니다.

## AWS 배포

[`deploy/aws/README.md`](deploy/aws/README.md)는 서울 Lightsail VM 3대에 systemd unit, 내부 TLS, 비공개 S3 버킷 하나로 배포하는 수동 runbook입니다. AWS 자원(계정, S3 버킷, Lightsail VM, 고정 IP, IAM 사용자와 키)은 배포하는 사람이 직접 만들고, 자기 값은 git이 무시하는 로컬 파일(`deploy/aws/local.env`, `~/doclens-ops/`)에 둡니다. 배포마다 다른 값은 저장소에 올리지 않으며, 파일에는 `${NAME}` 자리표시자만 있습니다.

AWS 첫 실행(2026-12-01, Lightsail 1GB / 1GB / 2GB): 같은 Spring Boot `v4.1.2` 입력에서 아래 Phase 1 실행과 같은 Pack이 나왔습니다(문서 89, 청크 710, 8,216,576 B, 실행 ID만 다름). 수집은 요청 956회에 36분 21초, Build는 51초였습니다. runbook의 보안 시험, 재시작 시험, 복원 훈련, MCP 경로 확인을 통과했습니다.

## Phase 2 측정

2026-12-02(KST)에 서울 리전의 실제 S3 버킷으로 MCP 서버 시작을 쟀습니다. 환경은 macOS, 가정용 회선이고 서버 jar는 `dev`의 `a2726a5`에서 빌드했습니다. 그때 버킷에는 `spring-boot-4.1.2` publication 1~3이 있었습니다(각 8,216,576 B). 경우마다 한 번씩 실행했습니다. "준비까지"는 프로세스 시작부터 `get_status`가 처음으로 `STARTING`·`CHECKING`·`DOWNLOADING`·`VERIFYING`이 아니게 된 때까지입니다(0.1초 간격 조회). 모든 경우에 서버는 1.2~1.4초 뒤 `initialize`에 답했습니다.

| 경우 | 시작 전 캐시 | manifest GET | 다운로드 | 결과 | 준비까지 |
|---|---|---|---|---|---|
| 기존 캐시(이 PC 캐시의 복사본) | 손으로 설치한 publication 2, `publication.json` 없음 | 4번(1~4) | publication 3 | `READY`, `CURRENT`, publication 3 | 3.87초 |
| 빈 캐시 | 없음 | 4번(1~4) | publication 3 | `READY`, `CURRENT` | 3.56초 |
| 두 번째 시작 | publication 3 | 2번(3, 4) | 없음 | `READY`, `CURRENT` | 2.38초 |
| Pack은 있고 `publication.json` 없음 | publication 3 Pack만 | 4번(1~4) | 없음, `publication.json`만 씀 | `READY`, `CURRENT` | 2.63초 |
| 망 끊김(`DOCLENS_S3_ENDPOINT`를 닫힌 로컬 포트로 지정) | publication 3 | 첫 GET 실패 | 없음 | `READY_STALE`, `UPDATE_FAILED`, 검색은 publication 3으로 답함 | 2.10초 |

- GET 횟수는 탐색 규칙과 로그의 `installed publication n, latest m`에서 계산한 값이고, 요청 추적으로 센 값이 아닙니다.
- 설치된 모든 Pack의 sha256이 파일 이름과 같았습니다. `READY`인 경우마다 `server.port` 검색이 결과 3개와 `resolved.publicationSequence` 3을 돌려주었습니다.
- 읽기 전용 `doclens-mcp` 키로 없는 publication(4, 5)을 GET하면 `403 AccessDenied`입니다. 이 키에 `s3:ListBucket`이 없기 때문이고, 서버는 이를 "아직 발행 안 됨"으로 처리합니다.
- 서버 jar 크기: 27,668,889 B(`v0.2.0`)에서 AWS SDK S3 client를 넣어 36,628,988 B.
- 기본 예산(4,096 토큰)에서 `includeSourcePointer`를 끄면 고정 질의마다 결과가 최대 하나 늘었습니다([#114](https://github.com/KangWooJu/DocLens/pull/114)).
- 관리자 profile로 목록을 받아 보니 publication은 1, 2, 3뿐이고 빈 번호가 없었습니다.

같은 날 Skill smoke 실행: Claude Code `2.1.301`을 headless 모드(`claude -p "/spring-research <질문>"`)로 썼습니다. Skill은 `build.gradle.kts`에 Spring Boot `4.1.2`를 선언한 임시 프로젝트에 복사했고, 서버는 위 캐시의 복사본을 썼으며, Web 도구는 껐습니다. 개발용 질문 3개를 한 번씩 실행했습니다. 평가 결과도 기준선도 아닙니다.

| 질문 | DocLens 호출(상한 대상 / 전체) | 상한 대상 `estimatedTokens` | `get_document_section` | 인용 | 걸린 시간 |
|---|---|---|---|---|---|
| 내장 서버 포트와 바인드 주소 바꾸기 | 2 / 4 | 6,519 | 안 씀 | URL, heading path, 버전, `buildId`, `publicationSequence` | 20.9초 |
| HTTP로 `health`와 `info`만 노출 | 1 / 3 | 3,915 | 안 씀 | 같음 | 17.5초 |
| 환경 변수의 relaxed binding | 2 / 4 | 9,118 | 씀, 잎 절 결과의 `parentSectionId`로 | 같음 | 21.8초 |

- 모든 실행이 `build.gradle.kts`에서 버전을 읽고, `get_status`와 `list_versions`를 먼저 부르고, 상한 안에서 끝났고, `DocLens:` 줄로 마쳤습니다.
- 답마다 Pack에서 확인하지 못한 것을 밝혔습니다. 첫 실행은 검색 두 번으로 "Change the HTTP Port" how-to 절을 찾지 못해 `server.port=0`과 `-1`을 확인 안 됨으로 적었습니다.

## Phase 1 측정

2026-11-27(KST) 실제 실행 1회: Spring Boot `v4.1.2` reference 문서(commit `634e6fd`)를 collector가 GitHub에서 받고 pipeline jar가 Build했습니다. 값은 모두 이 한 번의 실행에서 나왔습니다.

| 항목 | 값 |
|---|---|
| 요청 수 / 수집 시간 | 956(문서 951, discovery 4, robots 1) / 45분 47초 |
| 받은 파일 수 / bytes | 951 / 1,451,750 B |
| ready run 크기 | 350,325 B |
| `INVALID_BODY` | 0 |
| 문서 수(DONE / HELD) | 89(89 / 0) |
| 섹션 수 | 714 |
| 청크 수 | 710 |
| Pack 크기 | 8,216,576 B(약 7.84 MiB) |
| Build 시간 | 13.3초, JVM 포함(Build 시작부터 내보내기까지 10.3초) |
| `pack_meta`와 Build 행 일치 | 같음 |
| 처리 설정 hash | `sha256:c1acd88a783105b173d11f0ee4d0c9e384f7e32d82dbedf9bcdd9654b1dcb6e6` |
| 발행 번호 / 최신 `buildId` | 1 / `7f889261-d773-4d86-9df6-76cf42b79010` |

Build 시간이 처리 요청 read timeout 120초보다 한참 짧아 timeout은 바꾸지 않았습니다.

## 라이선스와 고지

DocLens 코드는 [Apache License 2.0](LICENSE)을 따릅니다. `v0.4.0`까지의 릴리스는 MIT License로
배포했으며, 그 릴리스에 준 권리는 그대로 유지됩니다.

- [LICENSE](LICENSE): DocLens 코드의 Apache License 2.0 전문.
- [NOTICE](NOTICE): 필수 고지. Pack에 담긴 문서의 Spring Boot NOTICE를 포함합니다.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md): `mcp-server` jar에 묶인 라이브러리와 Java 런타임 압축 파일의 라이선스와 고지.
- [Disclaimer](docs/legal/DISCLAIMER.md): 목적, 비제휴, 상표 귀속.
- [Sources and collection policy](docs/legal/SOURCES_AND_COLLECTION_POLICY.md): Pack 내용의 출처와 수집 방식.
- [Model attribution](docs/legal/MODEL_ATTRIBUTION.md): 검색 모델, 그 라이선스, 받는 방식.

<details>
<summary>Pack 안의 문서</summary>

Pack에는 [spring-projects/spring-boot](https://github.com/spring-projects/spring-boot)의 Spring Boot
Reference 문서 본문과 예제 코드가 들어 있으며, Apache License 2.0을 따릅니다. DocLens는 AsciiDoc
원본을 변환해 섹션과 청크로 나눕니다. 모든 Pack에 이 출처 표기가 들어가고, 문서 URL마다 원본 커밋이
고정됩니다.

수집 원본은 GitHub뿐입니다. DocLens는 docs.spring.io에서 수집하지 않습니다. 인용 링크는 렌더링된
페이지를 읽을 수 있도록 그곳을 가리킬 수 있습니다. 자동 접근은 GitHub 이용약관과 속도 제한, 출처별로
고정한 호스트와 경로 허용 목록, 같은 호스트 요청 사이의 최소 간격을 지킵니다.

</details>

<details>
<summary>목적, 상표, 비제휴</summary>

DocLens는 비상업적으로 운영하는 개인 프로젝트입니다. AI Agent가 문서를 찾을 때 쓰는 호출 토큰을
줄이고 답변의 신뢰도를 높이는 것을 목적으로 합니다. 원본 문서의 권리는 원저작자(Spring 프로젝트
기여자, VMware, Broadcom)에게 있습니다. 이 문장은 프로젝트 성격을 설명할 뿐이며, 위 라이선스에 따른
누구의 이용도 제한하지 않습니다. DocLens는 Spring 프로젝트, VMware, Broadcom과 제휴하지 않았으며
이들의 보증을 받지 않았습니다. Spring is a trademark of Broadcom Inc. and/or its subsidiaries.

</details>

<details>
<summary>검색 모델</summary>

`hybrid` 검색 모드는 `intfloat/multilingual-e5-small`(모델 카드 기준 MIT)을 revision
`ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3`으로 고정해 씁니다. 모델은 어디에도 묶어 배포하지 않으며,
사용자 PC에서 Hugging Face로부터 받고 서버가 SHA-256을 확인합니다.

</details>
