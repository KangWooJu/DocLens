# Sources and collection policy

## Where Pack content comes from

- DocLens collects documentation only from the source repositories on GitHub, at a pinned
  commit (spring-projects/spring-boot and spring-projects/spring-framework, through
  raw.githubusercontent.com). The commit of each version is in
  `pipeline/src/main/resources/legal/<project>-<version>/source.json`. Every document URL in a Pack pins that commit.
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
`disclaimer` in `pack_meta`) and the per-Build check are in place. Every
registered version (`collector/registry/`) has pinned copies. A Pack's `legalDigest` covers the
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
