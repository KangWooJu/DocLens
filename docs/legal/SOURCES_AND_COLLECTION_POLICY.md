# Sources and collection policy

## Where Pack content comes from

- DocLens collects documentation only from the source repositories on GitHub, at a pinned
  commit (for Spring Boot 4.1.2: spring-projects/spring-boot at
  634e6fd6bc2e475d745c0bdceb8e775864f7f2ec, for 4.0.9: 27b9287f50b807b900e43f4c26c3335a1eb18d4d,
  for 3.5.16: 0566f6933049aca6bc5ffc6d559fffade9cd2e0c, for 4.0.10:
  11f15d886f9c4547ad9771675532d66640328bce, for 4.1.3: fb007e4f4f6f29ff9738eb4440b6ca3f14ced1e8,
  for 4.2.0: 3a36e91f4d92d2e5986092baf8fa1e4848098f01, for 4.2.1:
  7d86639408f0a37eeb3fddb484b2dc393626a5c9, for 4.1.4: bbb0892ca8fe15747afd57ed9f2d7355fb475f55,
  for 4.0.11: f82d519597fecc5fe1338865a5c0643061fdfcca, for 3.5.15:
  c069bce9fb096f7e146695459d69bf653dece1e6, for 3.5.14: 7d7b3ac12735161f9c096ce6cb415bdd9fc4a0f4,
  for 2.7.18: 0c8b382d42db22b92efcf47000d0ff9ef4971629;
  for Spring Framework 7.1.0:
  spring-projects/spring-framework at f2e4863de60e6a20e827a0aa3c524ffb3ae96ad4, for 7.0.11:
  2670e4282413a8eade2d90aa5c01c6e3b3544b68, for 7.1.1: e800fef560027f0508e7c82af2115d7efa446e13,
  for 7.0.12: e4aca3d0178eb21ff27e0da08635dd033872ba3e, for 6.2.19: 6214eae8bd02c2ed7ab382bb8d16a9cc6de49522,
  for 5.3.39: f1b128b88d734670b4e1842e9ecf41f5252c778d;
  through raw.githubusercontent.com). Every document URL in a Pack pins that commit.
- Spring Framework Packs from 6.2.19 on leave out seven pages that the parser cannot convert yet. Four have no
  content of their own (`core/appendix.adoc`, `languages.adoc`, `testing/appendix.adoc` and the
  `page-layout.adoc` docinfo file). Three have content that is therefore not in the Pack:
  `core/aop/ataspectj/pointcuts.adoc`, `core/validation/beanvalidation.adoc` and
  `testing/annotations/integration-spring/annotation-dirtiescontext.adoc`.
- For Spring Framework 5.3.39 DocLens collects all ten chapters. `rsocket.adoc` is read as a part of
  the chapter that includes it, not as a page of its own.
- For Spring Boot 2.7.18 DocLens collects nine pages: the chapters using, features, web, data, io,
  messaging, container-images and actuator, and the legal page with the copyright notice. Other chapters
  (for example howto, deployment and the appendices) are not in the Pack. Of the example code, only the
  files these pages include are collected.
- DocLens does not collect from docs.spring.io. Its terms of use do not fit automated
  collection for this project, so citation links may point there only for people to read
  the rendered page.
- When a Pack cannot confirm an answer, the Agent Skill lets the user's own agent read the
  Spring Boot or Spring Framework source on GitHub at the same version and then the
  docs.spring.io page of that version, or of its version line for Spring Framework 6 and later (at most two
  fetches per question). That is a read for one user question, made by the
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
Spring Boot 4.2.1, 4.2.0, 4.1.4, 4.1.3, 4.1.2, 4.0.11, 4.0.10, 4.0.9, 3.5.16, 3.5.15, 3.5.14 and 2.7.18
and for Spring Framework 7.1.1, 7.1.0, 7.0.12, 7.0.11, 6.2.19 and 5.3.39. A Pack's `legalDigest` covers the
pinned copies of its own source version only, so adding another version's copies does not
change the check of Packs
built for other versions; a Pack built before this rule stored the digest of all pinned copies
and fails a later recheck once. The per-Build check runs after
the Pack is written and before it is uploaded, re-reads every source file and every resolved
include of the Build, and writes a `.legal-report.json` next to the Pack. It blocks publication:
if it finds a violation, or cannot complete the check, the Build ends as failed with the reason
recorded, and its Pack is not uploaded and gets no publication number and no publication manifest.

- The upstream LICENSE and NOTICE (a template or a fixed file) of every source version are kept
  byte for byte in this repository (pipeline/src/main/resources/legal/), pinned by commit and
  SHA-256. CI compares each copy with the upstream file at the pinned commit whenever the copy
  changes.
- Copyright, license, patent, trademark and attribution text from a source is never altered.
  Every Build checks the Pack's notices against the pinned copies and against the collected
  source files.
- Every Pack records every source version it contains: project, version, repository, tag,
  commit, license, license file hash, upstream NOTICE, retained notices and snapshot ids.
- From 4.2.1, 4.1.4 and 4.0.11 on, Spring Boot has one fixed NOTICE at the top of its repository
  instead of a template. DocLens pins that whole file unchanged, including its list of third-party
  components of the Spring Boot jars and command line tool, which are not part of the documentation.
- From 7.1.1 and 7.0.12 on, Spring Framework also has one fixed NOTICE at the top of its repository.
  DocLens pins it the same way, including its list of third-party components of the Spring Framework
  jars, which are not part of the documentation.
- Up to 7.1.0 and 7.0.11, the Spring Framework NOTICE template has a `${copyright}` year that the
  Spring Framework build fills with the year of the build. DocLens fills it with the year of the
  tag's GitHub release (`copyrightYear` in `source.json`), so the same version always gives the
  same text.
- The Spring Framework reference documentation ends with terms for copies of the document
  ("Copies of this document may be made ..."). DocLens keeps that paragraph byte for byte as
  `COPY-TERMS.txt` next to the pinned copies, records it in every Pack
  (`sources[].documentCopyTerms`) and in the release NOTICE. Whenever the pinned copy changes,
  CI checks that the upstream file at the pinned commit has the recorded SHA-256 and contains
  the paragraph unchanged. In the searchable text the paragraph is one line, because the
  AsciiDoc conversion joins its lines. The per-Build check accepts that line only when it
  equals the pinned paragraph with each line break read as one space.
  DocLens Packs are free of charge.

## Adding another documentation source

Add its pinned LICENSE and NOTICE copies, add a section to [NOTICE](../../NOTICE) and to this
file, and keep the existing entries unchanged.
