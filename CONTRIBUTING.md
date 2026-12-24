# Contributing to DocLens

Thank you for helping. DocLens is a personal project, so replies can take some days.

## Before you start

| You want to | Do this |
|---|---|
| Ask a question | [Discussions, Q&A](https://github.com/KangWooJu/DocLens/discussions/categories/q-a) |
| Report a bug | [Bug report](https://github.com/KangWooJu/DocLens/issues/new?template=bug-report-issue-template.md) |
| Ask for docs of another project or version | [Pack request](https://github.com/KangWooJu/DocLens/issues/new?template=pack-request-issue-template.md) |
| Report a security problem | Privately, see [SECURITY.md](SECURITY.md) |
| Change code | Open an issue first, unless it is a typo or a small fix |

## Build and test

You need JDK 21 and [uv](https://docs.astral.sh/uv/). The Java and collector tests start containers, so Docker must be running.

```bash
./gradlew build
java tools/JavaCommentCheck.java
(cd collector && uv sync --locked && uv run ruff check && uv run pytest)
uv run --no-project --python 3.13 --with jsonschema==4.26.0 python tools/check_contracts.py
```

Run the checks for the parts you changed. CI runs all of them on the pull request. The [README](README.md#development-and-operations) describes the repository layout and the local stack.

## Pull requests

- Branch from `dev` and open the pull request into `dev`. `main` holds releases only.
- Commit titles follow Conventional Commits: `type: summary` in English, lower case, no period, 50 characters or fewer. Types: `feat`, `fix`, `chore`, `docs`, `refactor`, `style`, `test`, `hotfix`, `perf`.
- Title the pull request `#<issue> type: summary` and fill in the template. Say which checks you ran and which you did not.
- Add or update a test when behavior changes.
- If you change `README.md`, change `README.ko.md` too. If you do not write Korean, say so in the pull request.
- Comments in Java code are short Korean noun phrases, checked by `tools/JavaCommentCheck.java`. If you do not write Korean, say so, and the maintainer will write them.

## Rules that keep Packs safe to share

- Collect documentation sources from the project's official GitHub repository only. Do not add code that crawls `docs.spring.io`.
- A new documentation source needs a license that allows redistribution, and pinned copies of its license and notice files.
- Lines in `pipeline/src/test/resources/golden/processing-outputs.jsonl` may be added, never changed or removed.
- Never commit credentials, tokens or a filled-in `.env`.

## License

DocLens code is under the [Apache License 2.0](LICENSE). By sending a contribution you agree that it is published under the same license.
