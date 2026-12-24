# Security Policy

## Supported versions

Security fixes go into a new release. Only the [latest release](https://github.com/KangWooJu/DocLens/releases/latest) is supported, so please update before you report.

## Report a vulnerability

Do not open a public issue. Use [private vulnerability reporting](https://github.com/KangWooJu/DocLens/security/advisories/new) on GitHub; only you and the maintainer can read the report.

Please include:

- the DocLens version and your operating system
- what an attacker can do, and what they need to do it
- steps or a small example that shows the problem

Remove tokens, keys and private paths from logs before you attach them.

DocLens is a personal project with one maintainer. There is no fixed response time and no bug bounty. You will get an answer in the report, and credit in the advisory if you want it.

## In scope

- The MCP server, including how it downloads, checks and opens Packs
- The Claude Code plugin and its download script
- The collector, pipeline, scheduler and maintenance CLI in this repository
- The files published in this repository's Releases

## Out of scope

- Errors in the documentation text itself: report those to the project that wrote it
- Vulnerabilities in a dependency that do not affect DocLens: report those to the dependency
- Servers that other people run from this code
