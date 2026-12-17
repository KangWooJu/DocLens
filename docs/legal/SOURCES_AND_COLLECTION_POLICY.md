# Sources and collection policy

## Where Pack content comes from

- DocLens collects documentation only from the source repositories on GitHub, at a pinned
  commit (for Spring Boot 4.1.2: spring-projects/spring-boot at
  634e6fd6bc2e475d745c0bdceb8e775864f7f2ec, for 4.0.9: 27b9287f50b807b900e43f4c26c3335a1eb18d4d,
  for 3.5.16: 0566f6933049aca6bc5ffc6d559fffade9cd2e0c, for 4.0.10:
  11f15d886f9c4547ad9771675532d66640328bce, for 4.1.3: fb007e4f4f6f29ff9738eb4440b6ca3f14ced1e8,
  for 4.2.0: 3a36e91f4d92d2e5986092baf8fa1e4848098f01, through raw.githubusercontent.com).
  Every document URL in a Pack pins that commit.
- DocLens does not collect from docs.spring.io. Its terms of use do not fit automated
  collection for this project, so citation links may point there only for people to read
  the rendered page.
- When a Pack cannot confirm an answer, the Agent Skill lets the user's own agent read the
  Spring Boot source on GitHub at the same version and then the docs.spring.io page of that
  version (at most two fetches per question). That is a read for one user question, made by the
  user's agent; it is not collection by DocLens and nothing from it goes into a Pack.

## Automated access

Automated access follows the GitHub Terms of Service and rate limits, a fixed allow-list of
hosts and paths per source, and a minimum interval between requests to the same host
(2 seconds by default, longer when the host's robots.txt crawl delay or a `Retry-After`
response asks for it).

## Never altered

DocLens never edits, shortens, translates or reformats copyright, license, patent, trademark or
attribution text from a source. The upstream LICENSE and NOTICE files are kept as byte-exact
copies of the files at the pinned commit; CI compares each copy with the upstream file at that
commit whenever it changes. Every Build checks the Pack's notices against these pinned copies
and against the source files it collected before a Pack can be published.

Status: the pinned copies (pipeline/src/main/resources/legal/), the CI comparison with upstream,
the per-source records in every Pack (`sources`, `licenses`, `legalDigest`, `modifications` and
`disclaimer` in `pack_meta`) and the per-Build check are in place. Pinned copies exist for
Spring Boot 4.2.0, 4.1.3, 4.1.2, 4.0.10, 4.0.9 and 3.5.16. A Pack's `legalDigest` covers the
pinned copies of its own source version only, so adding another version's copies does not
change the check of Packs
built for other versions; a Pack built before this rule stored the digest of all pinned copies
and fails a later recheck once. The per-Build check runs after
the Pack is written and before it is uploaded, re-reads every source file and every resolved
include of the Build, and writes a `.legal-report.json` next to the Pack. It blocks publication:
if it finds a violation, or cannot complete the check, the Build ends as failed with the reason
recorded, and its Pack is not uploaded and gets no publication number and no publication manifest.

- The upstream LICENSE and NOTICE template of every source version are kept byte for byte in
  this repository (pipeline/src/main/resources/legal/), pinned by commit and SHA-256. CI
  compares each copy with the upstream file at the pinned commit whenever the copy changes.
- Copyright, license, patent, trademark and attribution text from a source is never altered.
  Every Build checks the Pack's notices against the pinned copies and against the collected
  source files.
- Every Pack records every source version it contains: project, version, repository, tag,
  commit, license, license file hash, upstream NOTICE, retained notices and snapshot ids.

## Adding another documentation source

Add its pinned LICENSE and NOTICE copies, add a section to [NOTICE](../../NOTICE) and to this
file, and keep the existing entries unchanged.
