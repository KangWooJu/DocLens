<p align="center">
  <img src="docs/assets/doclens-banner.png" alt="DocLens" width="760">
</p>

<p align="center">
  <em>프로젝트가 쓰는 바로 그 버전의 Spring 공식 문서를, AI 에이전트가 로컬에서 검색합니다.</em>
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
  <a href="#왜-필요한가">왜 필요한가</a> ·
  <a href="#동작-방식">동작 방식</a> ·
  <a href="#agent-skill-사용">Agent Skill</a> ·
  <a href="#mcp-서버-사용">MCP 서버</a> ·
  <a href="#개발과-운영">개발과 운영</a> ·
  <a href="#라이선스와-고지">라이선스</a>
</p>

<p align="center">
  <sub><a href="README.md">English</a> · 한국어</sub>
</p>

---

코딩 에이전트에게 Spring Boot를 물으면 웹을 검색하고, 페이지를 열고, 그만큼 토큰을 씁니다. 어느 페이지가 `build.gradle`의 버전과 맞는지도 에이전트가 스스로 가려내야 합니다.

DocLens는 프로젝트가 쓰는 바로 그 버전의 공식 Reference 문서를 로컬 파일로 에이전트에게 건네고, 모든 결과에 출처 링크를 붙입니다.

| 같은 질문, 같은 모델 | 웹 조사 | DocLens | 차이 |
|---|---:|---:|---:|
| 답변당 시간 | 29.5초 | **21.1초** | −29% |
| 답변당 입력 토큰 | 110,630 | **75,011** | −32% |
| 답변당 API 환산 비용 | **$0.083** | $0.112 | +35% |
| 답변 점수(0~1) | 0.978 | 0.983 | +0.005 |

<sub>질문 16개를 양쪽에서 5번씩 실행한 평균. DocLens v1.4.0, Claude Code와 Claude Sonnet 5.5, Spring Boot 4.1.2, 2026-12-27 측정.</sub>

<details>
<summary><b>측정 방법과 이 결과로 알 수 없는 것</b></summary>

- **구성.** 웹 조사는 `WebSearch`와 `WebFetch`를 썼습니다. DocLens는 Agent Skill을 썼고, 이 Skill은 질문당 웹 검색 1회와 공식 웹 페이지 2회까지 쓸 수 있습니다. 실행 순서는 무작위입니다. 입력 토큰에는 `WebFetch`가 다른 모델에 넘기는 페이지도 들어갑니다.
- **채점.** LLM 채점자(Claude Opus 5.5, 2회)가 어느 쪽 답인지 모르는 상태에서 정해 둔 항목으로 채점했습니다.
- **95% 신뢰구간**(질문 단위 bootstrap): 시간 −10.6~−6.3초, 입력 토큰 −49,520~−21,003, 비용 +$0.023~+$0.035, 점수 −0.025~0.039.
- **더 빠르지만 더 싸지는 않습니다.** 줄어든 토큰은 `WebFetch`가 더 저렴한 다른 모델에 넘기는 페이지입니다. 답변하는 모델이 직접 읽은 입력은 DocLens가 답변당 69,395토큰으로 웹 조사의 50,763토큰보다 많습니다.
- **답이 더 좋아진 것은 아닙니다.** 평균 점수는 비슷했고, 심각한 오류가 표시된 답변은 양쪽 모두 없었습니다. DocLens는 질문 16개 중 2개에서 점수가 더 높았고 1개에서 더 낮았습니다(0.725, 웹 조사 0.875). 확인되지 않은 것으로 표시된 문장은 DocLens가 답변당 1.5개로 웹 조사의 3.6개보다 적었습니다.
- **처음 보는 질문으로 잰 것이 아닙니다.** 같은 질문 16개를 먼저 돌려 찾은 문제를 이 버전에서 고쳤으므로, 다른 질문에서는 결과가 더 나쁠 수 있습니다. v1.3.0에서는 DocLens 답변 80개 중 4개에 심각한 오류가 있었고, 시간은 28%, 입력 토큰은 10% 적었습니다.
- **이전보다 절감 폭이 줄었습니다.** 2026-12-08에 BM25 검색과 이전 Claude Code로 같은 비교를 했을 때는 시간이 40%, 입력 토큰이 46% 적었고 비용은 같았습니다. 그 뒤 웹 조사가 질문당 여는 페이지가 5.5개에서 2.1개로 줄었고 시간도 절반 이하가 됐습니다. 원인은 확인하지 못했습니다.
- **범위가 좁습니다.** 에이전트 하나, 모델 하나, 버전 하나입니다. 측정 도구는 [`eval/`](eval/README.md)에 있고, 최종 질문과 실행 원자료는 공개하지 않았습니다.

</details>

> [!NOTE]
> 지금 지원하는 Reference 문서는 **Spring Boot** 2.7, 3.5, 4.0, 4.1, 4.2와 **Spring Framework** 5.3, 6.2, 7.0, 7.1입니다. [정확한 버전](#pack-고르기)을 확인하세요. Spring Security, Spring Data 등 다른 프로젝트는 아직 없습니다. 필요하면 [Pack을 요청](https://github.com/KangWooJu/DocLens/issues/new?template=pack-request-issue-template.md)할 수 있습니다.

## Quick Start

macOS(Apple silicon)와 Linux(x64, arm64, glibc)에서 실행됩니다. [다른 플랫폼](#지원-플랫폼)

**1. 설치합니다.** Claude Code 안에서 실행합니다. 키도 Java 설치도 필요 없습니다.

```text
/plugin marketplace add KangWooJu/DocLens
/plugin install doclens@doclens
```

**2. 받기를 기다립니다.** `/clear`를 실행하면 뒤에서 받기 시작합니다. 합계 약 630 MB이고 그중 487 MB가 검색 모델입니다. 서버가 준비되면 다음 메시지에서 Claude가 알려 줍니다. [모델을 받지 않으면](#설치-자세히-보기) 검색은 BM25를 씁니다. 설치하거나 버전을 올릴 때만 거치는 과정입니다.

**3. 연결합니다.** `/mcp`에서 `plugin:doclens:doclens`를 골라 다시 연결합니다.

**4. 질문합니다.**

```text
/doclens:research HTTP로 health 엔드포인트만 노출하려면 어떻게 하나요?
```

Skill이 프로젝트의 Spring 버전을 읽고, 그 버전의 공식 문서에서 찾아 출처와 함께 답합니다. 연결되지 않으면 [DocLens Tool이 보이지 않을 때](#doclens-tool이-보이지-않을-때)를 봅니다.

### 설치 자세히 보기

<details>
<summary><b>터미널 설치, 받는 파일, 모델 건너뛰기, 업데이트</b></summary>

- 터미널에서 설치: `claude plugin marketplace add KangWooJu/DocLens`, `claude plugin install doclens@doclens`
- 받는 위치: `~/.claude/plugins/data/doclens-doclens/`. 파일마다 [`plugin/scripts/assets.lock`](plugin/scripts/assets.lock)에 고정한 바이트 크기와 SHA-256으로 확인합니다.
- Pack: 서버가 이 저장소의 공개 GitHub Release에서 설치합니다. 플러그인은 [다른 Pack을 고르지](#pack-고르기) 않으면 Spring Boot 4.1.2 Pack을 설치합니다.
- 검색 모델(`intfloat/multilingual-e5-small`, 487,351,240 바이트)을 받지 않으려면 셸이나 Claude Code 설정의 `env`에 `DOCLENS_SKIP_MODEL=1`을 넣습니다. 그러면 검색은 BM25를 씁니다.
- 업데이트: `/plugin marketplace update doclens`. 실행 중인 세션은 시작할 때의 버전을 그대로 씁니다.

</details>

### Pack 고르기

Pack 하나에는 프로젝트 한 버전의 문서가 들어 있습니다. 따로 고르지 않으면 `spring-boot-4.1.2`를 설치합니다. 바꾸려면 `/plugin configure doclens@doclens`를 실행해 **Knowledge Packs**에 원하는 packId를 쉼표로 나눠 적고 새 세션을 시작합니다.

<details>
<summary><b>공개 Pack 19개 전체 보기</b></summary>

| 프로젝트 | 공개 packId |
|---|---|
| Spring Boot | `spring-boot-2.7.18`, `spring-boot-3.5.13`, `spring-boot-3.5.14`, `spring-boot-3.5.15`, `spring-boot-3.5.16`, `spring-boot-4.0.9`, `spring-boot-4.0.10`, `spring-boot-4.0.11`, `spring-boot-4.1.2`(기본값), `spring-boot-4.1.3`, `spring-boot-4.1.4`, `spring-boot-4.2.0`, `spring-boot-4.2.1` |
| Spring Framework | `spring-framework-5.3.39`, `spring-framework-6.2.19`, `spring-framework-7.0.11`, `spring-framework-7.0.12`, `spring-framework-7.1.0`, `spring-framework-7.1.1` |

</details>

<details>
<summary><b>터미널 명령, 필요한 버전, 제한</b></summary>

- Claude Code 안: `/plugin configure doclens@doclens`를 실행합니다.
- 터미널(Claude Code 2.1.285 이상):

  ```bash
  echo '{"packs":"spring-boot-4.2.0,spring-framework-7.1.0"}' | claude plugin configure doclens@doclens --values-stdin
  ```

그다음 새 세션을 시작합니다. 서버가 시작할 때 없는 Pack(하나에 9~25 MB)을 받습니다.

- 이 설정은 플러그인 1.2.0 이상과 Claude Code 2.1.119 이상이 필요합니다.
- 적은 목록이 기본값을 대신합니다. `spring-boot-4.1.2`도 계속 쓰려면 함께 적습니다. 목록에서 뺀 Pack은 설치된 채로 남아 검색되지만 더는 갱신되지 않습니다.
- packId는 표에 있는 그대로 적습니다. 없는 packId가 있으면 DocLens가 `UPDATE_FAILED`를 알리고, 답변마다 최신 여부를 확인하지 못했다고 말합니다. 이유는 `~/.claude/plugins/data/doclens-doclens/cache/logs/server.log`에 있습니다.
- 한 번 시작할 때 최대 60초 동안 받습니다. 아직 없는 Pack이 있으면 세션을 다시 시작하거나, Claude Code 설정의 `env`에 `DOCLENS_UPDATE_TIMEOUT=5m`을 넣습니다.
- 플러그인 없이 쓰면 [직접 등록한 서버](#mcp-서버-사용)의 `DOCLENS_PACKS`에 packId를 적습니다.

</details>

### 지원 플랫폼

Apple silicon macOS와 glibc 기반 Linux를 지원합니다. Windows x64는 시험 중입니다. Intel Mac과 Alpine Linux는 지원하지 않습니다.

<details>
<summary><b>플랫폼 표</b></summary>

| 플랫폼 | 상태 | Java |
|---|---|---|
| Apple silicon(arm64) macOS | 지원 | plugin이 받음(jlink 런타임) |
| glibc 기반 Linux x64, arm64 | 지원 | plugin이 받음(jlink 런타임) |
| Windows x64 | 시험 중 | 본인의 Java 21 이상(`JAVA_HOME` 또는 `PATH`의 `java`)을 plugin 데이터 디렉터리로 복사해 씀. Git for Windows 필요 |
| Intel Mac(osx-x64) | **지원하지 않음** | ONNX Runtime 1.32.0에 osx-x64 네이티브 라이브러리가 없음 |
| musl libc Linux(Alpine 등) | 지원하지 않음 | |

</details>

### DocLens Tool이 보이지 않을 때

설치 뒤 첫 세션이라면 정상입니다. 서버를 아직 받는 중입니다. Claude의 알림을 기다린 다음 `/mcp`에서 `plugin:doclens:doclens`를 골라 다시 연결합니다.

<details>
<summary><b>그래도 보이지 않을 때: 로그, 15분 규칙, 처음부터 다시 하기</b></summary>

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

</details>

<details>
<summary><b><code>claude -p</code>만 쓰는 경우, 프록시, 사내 CA</b></summary>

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

</details>

## 왜 필요한가

DocLens는 문서 찾기에서 반복되는 일을 모델 밖으로 옮깁니다.

| 코드가 하는 일 | 에이전트에 남는 일 |
|---|---|
| 공식 문서를 미리 수집·정제·색인 | 질문의 의도 이해 |
| 프로젝트 버전과 설치된 Pack의 일치 확인 | 출처가 실제로 답을 뒷받침하는지 판단 |
| 인용한 출처의 존재 확인 | 여러 출처를 이어 설명 |
| 관련 절만 컨텍스트 예산 안에서 반환 | 문서로 확인되지 않은 내용을 그대로 밝히기 |

출처가 존재한다는 것과 그 출처가 주장을 뒷받침한다는 것은 다릅니다. DocLens는 앞의 것을 확인하고, 뒤의 판단은 여전히 에이전트의 몫입니다.

**잘 맞는 경우:** Spring 프로젝트에서 Claude Code나 다른 MCP 클라이언트를 쓰고, 정확한 버전에 근거한 답이 필요하고, 문서 검색을 PC 안에서 하고 싶을 때. 문서로 확인되지 않은 내용은 Skill이 공식 웹 페이지에서 확인할 수 있습니다.

**맞지 않는 경우:** 튜토리얼, 블로그 글, Stack Overflow 답변이 필요하거나, Pack이 없는 프로젝트나 버전을 쓸 때.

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

관리자가 문서 버전마다 Pack 하나를 만들고, 사용자 PC는 그 Pack을 받아 로컬에서 검색합니다. 원격 검색 서비스도, 별도 LLM API도 없고, 프로젝트 파일을 고치지 않습니다.

<details>
<summary><b>Pack, 서버, Skill, 검색 결과 예시</b></summary>

- **원본.** Pack은 문서 사이트를 긁어 오지 않고, 프로젝트의 공식 GitHub 저장소에 있는 문서 원본(Apache-2.0)으로 만듭니다. 모든 결과에는 URL, 제목 경로, 버전이 붙습니다.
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

</details>

## Agent Skill 사용

`/doclens:research <질문>`으로 실행합니다. 에이전트가 버전을 확인하고, 예산 안에서 검색하고, 주장마다 출처를 적고, 문서로 확인되지 않은 내용을 따로 밝힙니다.

<details>
<summary><b>Skill이 에이전트에게 지시하는 내용과 상한</b></summary>

Skill 본문은 [`plugin/skills/research/SKILL.md`](plugin/skills/research/SKILL.md)이며, 에이전트에게 다음을 지시합니다.

- **버전 확인.** 질문 내용에 따라 Spring Boot와 Spring Framework 중 하나를 고르고, Gradle이나 Maven 빌드에서 그 프로젝트의 버전을 읽어 그 정확한 버전만 검색합니다. 설치돼 있지 않으면 그렇다고 알립니다. 다른 버전으로 바꾸지 않습니다.
- **검색.** 질문을 확인할 점으로 나눠 `search_docs`로 한꺼번에 찾고 `get_document_section`으로 넓혀 읽습니다. 질문 하나에 두 Tool을 합쳐 6회, 추정 토큰 합 24,000에서 멈춥니다.
- **인용.** 주장마다 URL, 제목 경로, 버전을 적습니다.
- **확인되지 않은 내용.** 답에 필요 없으면 빼고, 결론이 기대거나 직접 물어본 내용이면 공식 출처에서만 웹으로 확인합니다(질문당 `WebSearch` 1회, `WebFetch` 2회). 그래도 남으면 답 끝의 "Further lookups" 목록에 적습니다.
- **사용량.** 답의 마지막 두 줄에 DocLens와 웹 호출 수를 적습니다.

이 상한은 프롬프트의 지시입니다. 강제하려면 Claude Code hook을 따로 둡니다.

</details>

<details>
<summary><b>plugin 없이 Skill만 설치하기</b></summary>

직접 등록한 MCP 서버와 함께 쓸 때 설치하고, `/research <질문>`으로 실행합니다.

```bash
mkdir -p ~/.claude/skills/research
curl -fL -o ~/.claude/skills/research/SKILL.md \
  https://raw.githubusercontent.com/KangWooJu/DocLens/v1.4.0/plugin/skills/research/SKILL.md
```

</details>

## MCP 서버 사용

plugin으로 설치했다면 따로 설정할 것이 없습니다. 서버가 제공하는 Tool은 다음과 같습니다.

| Tool | 하는 일 |
|---|---|
| `get_status` | 서버 준비 상태, 설치된 Build, 검색 방식 |
| `list_projects` | 설치된 프로젝트 목록 |
| `list_versions` | 프로젝트의 설치된 버전 목록 |
| `search_docs` | 정확한 버전(`exactVersion`) 안에서 검색 |
| `get_document_section` | 검색 결과의 절과 하위 절 전체 읽기 |

<details>
<summary><b>응답 형식과 선택 인자</b></summary>

- `get_document_section`은 절과 그 하위 절 전체를 문서 순서로 돌려주고, 예산을 넘으면 뒤에서부터 절 단위로 빼고 `nextFromOrdinal`을 줍니다. 이 값을 `fromOrdinal`로 넘기면 이어 읽습니다. `search_docs` 결과마다 `parentSectionId`(최상위 절이면 null)가 있어, 하위 절이 없는 절에서 찾은 결과를 부모 절 트리로 넓힐 수 있습니다.
- 두 Tool 모두 `includeSourcePointer`(boolean, 기본 `false`)를 받습니다. `true`가 아니면 `citation.sourcePointer`(블록별 DOM 경로와 문자 위치)는 빈 목록입니다.
- 두 Tool 모두 `includeProvenance`(boolean, 기본 `false`)도 받습니다. `true`가 아니면 결과마다 `citation.sourceUrl`, `originalUrl`, `finalUrl`, `blockIds`, `packId`, `buildId`, `checksum` 필드를 뺍니다(null이 아니라 필드 없음). `search_docs` 결과는 `attributes.chunkId`(결과 `id`와 같음), `lexicalScore`, `vectorScore`, `rrfScore`, `retrievalMode`도 빼고, `get_document_section` 청크는 `chunkId`를 뺍니다. 최상위 `resolved`에는 Pack, Build, checksum이 그대로 있습니다.
- `search_docs`의 `topK` 결과에 같은 절의 하위 절이 둘 이상 있고 그 절 자신은 없으면, 그 절의 첫 청크를 뒤에 덧붙입니다. 그래서 응답이 `topK`개를 넘을 수 있습니다. `includeProvenance`를 켜면 이런 결과의 `retrievalMode`는 `PARENT_INTRO`이고 점수는 없습니다. 다른 결과를 담고 남은 예산에 들어갈 때만 붙습니다.
- `budget.estimatedTokens`와 `truncated`는 인용을 포함한 JSON-RPC 응답 한 줄 전체 기준입니다. `search_docs`의 `truncated: true`는 결과 일부가 예산에 들어가지 않았다는 뜻입니다.
- Pack은 시작할 때 한 번 읽으므로 새 발행을 쓰려면 서버를 다시 시작합니다.

</details>

<details>
<summary><b>plugin 없이 서버 직접 실행하기 (S3, 공개 채널, 환경 변수, 검색 모델)</b></summary>

본인 배포의 S3 버킷이나 직접 설치한 Pack을 쓸 때, 또는 plugin 밖에서 공개 Pack 채널을 쓸 때 봅니다. 모든 플랫폼에 JDK 21이 필요합니다. [지원 플랫폼](#지원-플랫폼)도 확인합니다.

공개 Pack은 이 저장소의 GitHub Release로 배포합니다(아래 공개 채널, 자격 증명 없음). 서버는 시작할 때 본인 배포의 S3 버킷에서 Pack을 설치할 수도 있고, 직접 설치해도 됩니다. 서버 jar는 [최신 릴리스](https://github.com/KangWooJu/DocLens/releases/latest)에서 받아 확인하거나, `./gradlew :mcp-server:bootJar`로 빌드합니다(`mcp-server/build/libs/mcp-server-<version>.jar`).

```bash
version=1.4.0
curl -fLO "https://github.com/KangWooJu/DocLens/releases/download/v$version/mcp-server-$version.jar"
curl -fLO "https://github.com/KangWooJu/DocLens/releases/download/v$version/SHA256SUMS"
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

   검색 방식. 기본값은 `hybrid`입니다. 정확한 식별자 일치를 먼저 두고, BM25와 벡터 결과를 reciprocal rank fusion(k = 60)으로 합칩니다. 모델은 jar나 Pack에 넣지 않습니다. Hugging Face의 `intfloat/multilingual-e5-small`(MIT) revision `ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3`을 `DOCLENS_MODEL_DIR`에 내려받습니다.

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

   서버는 시작할 때 두 hash를 확인합니다. 모델이 없거나 파일이 다르거나 벡터 없이 만든 Pack이면 그 Pack은 BM25로 답하고 서버는 그대로 `READY`가 됩니다. `get_status`는 `search.modeRequested`와 Build별 `modeEffective`, `reason`(`MODEL_NOT_INSTALLED`, `MODEL_MISMATCH`, `MODEL_UNAVAILABLE`, `PACK_HAS_NO_VECTORS`)을 보여 주고, 요청과 다르게 답한 `search_docs` 응답에는 같은 사유의 `retrieval`이 붙습니다. BM25만 쓰려면 `DOCLENS_SEARCH_MODE=bm25`를 지정합니다. 서버는 ONNX Runtime을 올리기 전에 `ORT_DISABLE_TELEMETRY=1`을 스스로 설정합니다. 벡터가 있는 `spring-boot` `4.1.2` Pack에서(macOS, 2026-12-09 측정) `hybrid`는 상주 메모리를 약 680 MiB 늘렸고 `READY`를 1.9초에서 4.2초로 늦췄습니다.

   이 설정은 서버의 환경 변수에서만 읽습니다. 에이전트가 서버를 띄우는 디렉터리의 `application.*`, `config/`, `.env` 파일은 읽지 않습니다. 서버는 `initialize`에 바로 응답합니다. 갱신이 끝날 때까지 `get_status`는 `CHECKING`, `DOWNLOADING`, `VERIFYING`을 보여 주고, 나머지 Tool은 최대 30초까지 응답을 미루다가 그래도 준비되지 않으면 `NOT_READY`를 돌려줍니다. 설치된 번호부터 위로 불변 publication manifest를 처음 없는 번호까지 읽고, 가장 새 Pack 하나만 `<cache>/tmp`로 받아 크기, sha256, 내용을 확인한 뒤 `packs/<packId>/<buildId>/`로 옮기고 마지막에 `publication.json`을 씁니다. 그러면 `get_status`가 `READY`, `CURRENT`가 됩니다. 시작할 때 packId가 다른 설치 Pack은 병렬로 확인합니다. 전체 확인을 통과한 Pack 옆에는 출시 빌드가 `validated.json`(파일 sha256과 서버 버전)을 씁니다. 같은 출시 버전의 다음 시작은 sha256과 파일 이름 대조는 그대로 하고, 기록이 맞으면 내용 확인을 건너뜁니다. 새 출시 버전, 바뀐 파일, 없거나 깨진 기록이면 다시 전체 확인을 합니다.

   실패하면(망, 권한, 잘못된 manifest나 Pack, 시간 상한) 설치된 것을 바꾸지 않고 있는 Pack으로 시작합니다. 결과는 `READY_STALE`과 `UPDATE_FAILED`, 캐시가 비어 있으면 `NOT_READY`와 `UPDATE_FAILED`입니다. 이유는 `<cache>/update-state.json`(`errorCode`)과 `<cache>/logs/server.log`에 있습니다. 다른 서버 프로세스가 상한을 넘겨 `<cache>/install.lock`을 쥐고 있으면 이번 시작은 갱신을 건너뜁니다(`STALE_SOURCE`). 옛 Build는 디스크에 남습니다.

   공개 채널. [공개 Pack](#pack-고르기)마다 Release `pack-<packId>`가 있고, 각각 벡터가 든 발행 1이 들어 있습니다(`DOCLENS_CHANNEL_URL=https://github.com/KangWooJu/DocLens/releases/download`). `DOCLENS_CHANNEL_URL`을 주면 서버는 같은 manifest와 Pack을 그 저장소의 Release `pack-<packId>`에서 읽습니다. `packs/<packId>/publications/<n>.json`은 자산 `publication-<n>.json`, `packs/<packId>/<buildId>/<sha256>.pack`은 `<buildId>.<sha256>.pack`입니다. JDK의 `HttpURLConnection`으로 https만 쓰고, 리다이렉트는 `release-assets.githubusercontent.com`이나 `objects.githubusercontent.com`으로 가는 한 번만 따릅니다. 그 밖의 리다이렉트는 `REDIRECT_REFUSED`로 실패합니다. 크기, sha256, 내용 확인은 S3와 같습니다. 이때 `packs/`, `tmp/`, `install.lock`, `update-state.json`은 `<cache>/channels/<URL SHA-256 앞 16진수 12자>/` 아래에 둡니다. 그래서 채널과 S3를 오가도 각자 설치한 Pack이 남고 `MANIFEST_CHANGED`가 나지 않습니다. 모델과 로그는 `<cache>` 아래 그대로입니다. S3 버킷끼리 바꿀 때는 지금처럼 `DOCLENS_CACHE`도 바꿉니다.

   프록시와 사내 CA. [DocLens Tool이 보이지 않을 때](#doclens-tool이-보이지-않을-때)의 Java 속성을 서버 등록에 넣습니다. 예: `claude mcp add doclens -e JAVA_TOOL_OPTIONS="-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>" …`. JVM은 `Picked up JAVA_TOOL_OPTIONS`를 stderr에 쓰고 프로토콜 stdout에는 쓰지 않습니다.

2. 직접 설치(갱신 끔, `DOCLENS_S3_BUCKET` 없음). 서버는 `DOCLENS_CACHE` 아래 `packs/<packId>/<buildId>/<sha256>.pack`을 읽고, 시작할 때 파일마다 sha256을 확인합니다.

   ```bash
   export DOCLENS_CACHE="$HOME/Library/Caches/doclens"
   key=$(curl -sf http://127.0.0.1:9090/doclens/packs/<packId>/publications/<sequence>.json | python3 -c "import json,sys;print(json.load(sys.stdin)['objectKey'])")
   mkdir -p "$DOCLENS_CACHE/$(dirname "$key")" && curl -sf -o "$DOCLENS_CACHE/$key" "http://127.0.0.1:9090/doclens/$key"
   claude mcp add doclens -e DOCLENS_CACHE="$DOCLENS_CACHE" -- java -jar /absolute/path/to/mcp-server-<version>.jar
   ```

</details>

## 개발과 운영

DocLens를 쓰기만 한다면 필요 없는 내용입니다. 제목을 누르면 펼쳐집니다.

<details>
<summary><b>저장소 구성</b></summary>

| 경로 | 내용 |
|---|---|
| `knowledge-core/` | Pack 형식: canonical JSON, Pack Writer·Reader. `pipeline`과 `mcp-server`가 함께 사용 |
| `embedding-onnx/` | 검색 모델 실행(ONNX Runtime). `pipeline`과 `mcp-server`가 함께 사용 |
| `mcp-server/` | 로컬 STDIO MCP 서버 |
| `pipeline/` | 파싱, 청킹, 저장, Pack 내보내기 |
| `scheduler-server/` | 수집·가공 일정 관리 |
| `collector/` | GitHub 문서 원본 Python 수집기 |
| `contracts/` | 언어 간 공유 JSON Schema, 예시, golden 값 |
| `tools/` | 계약 검사와 릴리스 스크립트 |
| [`eval/`](eval/README.md) | Agent 평가 도구 |
| [`bench/`](bench/) | pipeline과 검색 측정 도구 |
| [`deploy/aws/`](deploy/aws/README.md) | AWS 배포 runbook |
| `plugin/` | Claude Code plugin: Agent Skill, MCP 서버 정의, 첫 실행 받기 스크립트 |
| `.claude-plugin/` | plugin을 등록한 마켓플레이스 파일 |
| [`maintenance-cli/`](maintenance-cli/README.md) | 운영 도구 |

</details>

<details>
<summary><b>소스에서 빌드</b></summary>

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

</details>

<details>
<summary><b>로컬 스택 실행</b></summary>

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

</details>

로컬이나 AWS에서 직접 운영할 때 필요한 자원(S3 버킷, VM, 계정과 키)은 사용하는 사람이 직접 준비합니다. 실제 값은 git이 무시하는 로컬 파일에만 두며, 저장소에는 `${NAME}` 자리표시자만 있습니다.

## 기여하기

버그 신고, Pack 요청, PR 모두 환영합니다. 빌드와 시험 방법은 [CONTRIBUTING.md](CONTRIBUTING.md)에 있습니다. 질문은 [Discussions](https://github.com/KangWooJu/DocLens/discussions)에 남겨 주세요. 보안 문제는 [SECURITY.md](SECURITY.md)의 방법대로 비공개로 알려 주세요.

## 라이선스와 고지

DocLens 코드는 [Apache License 2.0](LICENSE)을 따릅니다. `v0.4.0`까지의 릴리스는 MIT License로
배포했으며, 그 릴리스에 준 권리는 그대로 유지됩니다.

- [LICENSE](LICENSE): DocLens 코드의 Apache License 2.0 전문.
- [NOTICE](NOTICE): 필수 고지. Pack에 담긴 문서의 Spring Boot와 Spring Framework NOTICE를 포함합니다.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md): `mcp-server` jar에 묶인 라이브러리와 Java 런타임 압축 파일의 라이선스와 고지.
- [Disclaimer](docs/legal/DISCLAIMER.md): 목적, 비제휴, 상표 귀속.
- [Sources and collection policy](docs/legal/SOURCES_AND_COLLECTION_POLICY.md): Pack 내용의 출처와 수집 방식.
- [Model attribution](docs/legal/MODEL_ATTRIBUTION.md): 검색 모델, 그 라이선스, 받는 방식.

<details>
<summary>Pack 안의 문서</summary>

Pack에는 [spring-projects/spring-boot](https://github.com/spring-projects/spring-boot)의 Spring Boot
Reference와 [spring-projects/spring-framework](https://github.com/spring-projects/spring-framework)의
Spring Framework Reference 문서 본문과 예제 코드가 들어 있으며, Apache License 2.0을 따릅니다. DocLens는 AsciiDoc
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
