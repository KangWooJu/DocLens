# maintenance-cli command spec (experiment)

Operator CLI for the runbook steps that are prose today: migrate with the history-table REVOKE, a status report, the post-restore comparisons (R11, R14) and the role check. This branch family is an experiment (issue #194): the four candidates M1 (plain Java + JDBC + Flyway, no Spring), M2 (Spring Boot + `JdbcClient`), M3 (Spring Boot + MyBatis) and M4 (Spring Boot + JPA) implement this spec, and the black-box suite in `src/test` checks each jar. Nothing here is deployed before the user decides U-P5-2.

## Invocation

```bash
java -Duser.timezone=UTC -Duser.language=en -Duser.country=US -jar maintenance-cli.jar <command> [--option=value ...]
```

- Commands: `migrate`, `status`, `drill compare`, `check acl`. Options are `--name=value` only; an unknown command, an unknown or repeated option, or an invalid value is a usage error.
- stdout carries exactly one JSON document (the result); logs go to stderr. The suite compares parsed JSON trees, not bytes.
- Each command logs one stderr line containing `ready command=<command>` right before its work starts (after framework start-up and argument checks). Start-up time is process start to that line; work time is that line to exit.
- Exit codes: `0` success (or match), `1` mismatch (`drill compare`, `check acl`), `2` usage error (stdout empty), `3` failure (stdout empty, message on stderr).
- Every ordering of text in output is bytewise (`COLLATE "C"`); UUIDs order as their text.
- Timestamps in output are UTC ISO-8601 instants as `Instant.toString()` writes them (`2026-11-30T12:00:00Z`).

## Environment

| Variable | Used by | Meaning |
|---|---|---|
| `DOCLENS_DB_URL` | all | JDBC URL of the database (`jdbc:postgresql://host:5432/doclens`) |
| `DOCLENS_DB_USER`, `DOCLENS_DB_PASSWORD` | all | `doclens_migrator` for `migrate`, `doclens_ops_ro` for the others |
| `DOCLENS_DRILL_DB_URL` | `drill compare --mode=drill` | JDBC URL of the restored drill database, same user and password |
| `DOCLENS_S3_BUCKET`, `DOCLENS_S3_REGION`, `DOCLENS_S3_PROFILE` | `drill compare --mode=s3` | Bucket, signing region, credentials profile (only `GetObject` is needed), as in the MCP server |
| `DOCLENS_S3_ENDPOINT` | `drill compare --mode=s3` | Optional path-style endpoint (S3Mock); unset means `https://s3.<region>.amazonaws.com` |

Every database connection sets `application_name=doclens-maint` and `lock_timeout=30s`. Flyway is never run by framework auto-configuration (Spring candidates set `spring.flyway.enabled=false`); commands call it after `ready`. Queries live in `src/main/resources`.

## `migrate --release=<dir>`

- `<dir>` is a release folder (the repository layout) holding `collector/db/migration`, `scheduler-server/src/main/resources/db/migration` and `pipeline/src/main/resources/db/migration`. A missing option or folder is a usage error.
- For each schema in the frozen order collector, scheduler, pipeline: Flyway with `schemas` and `defaultSchema` set to the schema, location `filesystem:<folder>`, `createSchemas=false`, `validateMigrationNaming=true`; then the applied version must equal the highest resolved version (else failure); then `REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON <schema>.flyway_schema_history FROM <schema>_app`. The REVOKE of a schema runs before the next schema starts.
- A rerun is idempotent: nothing pending, same version check, same REVOKE.

```json
{"command": "migrate",
 "schemas": [{"schema": "collector", "applied": 2, "version": 2},
             {"schema": "scheduler", "applied": 1, "version": 1},
             {"schema": "pipeline", "applied": 4, "version": 4}]}
```

`applied` is the number of migrations this run executed, `version` the highest applied version as an integer.

## `status --as-of=<instant> --days=<n> --page-size=<n>`

- `--as-of` defaults to now, `--days` (1 to 3650) to 7, `--page-size` (1 to 10000) to 500. The window is `[asOf - days * 24 h, asOf)`.
- Builds in the window by `created_at`, ordered by `created_at` descending, then `build_id` ascending. They are read page by page (`page-size` rows per query), each page with its stage receipts (`pipeline.verified_stage_results`, ordered by `stage`). The output does not depend on the page size.
- `byStatus` counts the window's Builds per status (only statuses that occur).
- `publications`: every `pack_id` in `pipeline.builds` (not only the window), ordered by `pack_id`, with the highest `publication_sequence` (null if none) and the number of published Builds.
- Collector runs in the window by `collector.collection_runs.started_at`, ordered by `started_at` descending, then `run_id` ascending, paged the same way, with the job state (`collector.jobs`) and the state of the scheduler run that sent the job (`scheduler.runs.collector_job_id`, null if none).

```json
{"command": "status", "asOf": "2026-12-01T00:00:00Z", "days": 7,
 "builds": {"total": 1, "byStatus": {"SUCCEEDED": 1},
            "items": [{"buildId": "…", "packId": "spring-boot-4.1.2", "status": "SUCCEEDED",
                       "createdAt": "2026-11-30T12:00:00Z", "publicationSequence": 3,
                       "publishedAt": "2026-11-30T12:05:00Z",
                       "stages": [{"stage": "CHUNK", "itemCount": 40}, {"stage": "PARSE", "itemCount": 12}]}]},
 "publications": [{"packId": "spring-boot-4.1.2", "latestSequence": 3, "publishedCount": 3}],
 "collectorRuns": {"total": 1,
                   "items": [{"runId": "…", "jobId": "…", "jobState": "SUCCEEDED", "discoveryState": "SEALED",
                              "startedAt": "2026-11-30T03:00:00Z", "readinessSequence": 7, "schedulerState": "DONE"}]}}
```

## `status --report-date=<yyyy-MM-dd> --window-days=<n> --out=<dir>` (file mode, experiment)

- Spring Batch sub-experiment of #194 only (`design-batch.md` in the planning folder). `--out` selects file mode; `--as-of`, `--days` and `--page-size` are then refused, and `--report-date`, `--window-days` (1 to 36500) are required.
- Window on `pipeline.builds.created_at`: `[to - windowDays * 24 h, to)` with `to` = the day after `reportDate` at 00:00Z.
- One line per `pipeline.verified_stage_results` row of the window's Builds, ordered by `build_id`, then `stage`, read by keyset pages of 1,000. TAB-separated fields: `build_id`, `stage`, `item_count`, `byte_count`, `output_digest`, receipt `created_at`, `pack_id`, `status`, `publication_sequence` (`-` if null), `published_at` (`-` if null). Times are UTC with 6 fraction digits. Every line ends with LF.
- The file is written to `<out>/status-<reportDate>-<windowDays>.part` and renamed to `.tsv` when complete. An existing `.tsv` is reused (exit 0). stdout is `{"command":"status","file":"<absolute .tsv path>"}`.
- Batch arm (`194-exp-maint-batch`): the same mode runs as Spring Batch job `statusReport` (role `doclens_ops_batch`, JobRepository in schema `batch` from `ops-batch-grant.sql`, V900 and V901; `migrate` adds a fourth entry `batch`). The repository is checked first: a run left running by a kill is recovered and restarted from the last committed chunk; a different `--out` for an existing run is a usage error.

## `drill compare --mode=drill|s3 --out=<dir>`

- Each run creates its own directory `<out>/drill-<yyyyMMdd'T'HHmmssSSS'Z'>` (UTC; an existing directory is a failure) and never reads an older one. `result.json` is written last and holds the stdout document; a directory without it is an interrupted run.
- `--mode=drill` (R11): production (`DOCLENS_DB_URL`) against the drill database (`DOCLENS_DRILL_DB_URL`). For each schema in the frozen order collector, scheduler, pipeline: production first, then drill, the row count of every table (`pg_tables`, ordered by name) and the highest successful Flyway version; then `<schema>.json` with that schema's entry is written. Then the highest `publication_sequence` per `pack_id` on both sides. Any difference is a mismatch.
- `--mode=s3` (R14): per `pack_id` with a publication (ordered by `pack_id`), `database` is the highest `publication_sequence`. The CLI gets `packs/<packId>/publications/<database>.json` and then `<database + 1>.json`, `<database + 2>.json` … until a 404 (GET only, like the MCP server). `s3` is the highest sequence found (null if the first GET is a 404), `s3BuildId` the `buildId` of the object at `database`. A pack matches when `s3 = database` and `s3BuildId` equals the database Build. `s3.json` is written before `result.json`.

```json
{"command": "drill compare", "mode": "drill", "runDir": "/abs/drill-20261209T031500123Z", "match": false,
 "schemas": [{"schema": "collector", "flywayVersion": {"production": 2, "drill": 2},
              "tables": [{"table": "collection_batches", "production": 0, "drill": 0}]}],
 "publications": [{"packId": "spring-boot-4.1.2", "production": 3, "drill": 3}],
 "mismatches": [{"kind": "rows", "object": "scheduler.runs", "production": 2000, "drill": 2001}]}
```

Mismatch kinds: `flyway` (object `<schema>`), `rows` (object `<schema>.<table>`, a table missing on one side counts as null), `publication` (object `<packId>`). Order: per schema in the frozen order its `flyway` mismatch, then its `rows` mismatches by table name; then `publication` by `pack_id`.

```json
{"command": "drill compare", "mode": "s3", "runDir": "/abs/drill-20261209T031500456Z", "match": true,
 "packs": [{"packId": "spring-boot-4.1.2", "database": 3, "s3": 3,
            "databaseBuildId": "…", "s3BuildId": "…", "match": true}]}
```

## `check acl`

Compares, with `has_database_privilege`, `has_schema_privilege`, `has_table_privilege` and `has_sequence_privilege`, the roles `doclens_migrator`, `collector_app`, `scheduler_app`, `pipeline_app` and `doclens_ops_ro` against the matrix that `bootstrap.sql`, `ops-ro-grant.sql` and the migrate REVOKE produce:

- Database: `CONNECT` for every role; `CREATE` and `TEMPORARY` for none.
- Schemas `collector`, `scheduler`, `pipeline`: `doclens_migrator` `USAGE` and `CREATE`; `<schema>_app` and `doclens_ops_ro` `USAGE` on their schemas only (`doclens_ops_ro` on all three), no `CREATE`. Schema `public`: `USAGE` for all, `CREATE` for none.
- Tables of the three schemas: `doclens_migrator` everything; `<schema>_app` `SELECT`, `INSERT`, `UPDATE`, `DELETE` on its own schema, only `SELECT` on `flyway_schema_history`, nothing elsewhere, never `TRUNCATE`; `doclens_ops_ro` only `SELECT`, everywhere.
- Sequences of the three schemas: `doclens_migrator` `USAGE`, `SELECT`, `UPDATE`; `<schema>_app` `USAGE` and `SELECT` on its own; `doclens_ops_ro` nothing.

```json
{"command": "check acl", "match": false, "checked": 812,
 "mismatches": [{"role": "collector_app", "objectType": "table", "object": "collector.flyway_schema_history",
                 "privilege": "INSERT", "expected": false, "actual": true}]}
```

Objects are named `doclens` (database), `<schema>`, `<schema>.<table>` and `<schema>.<sequence>`; privileges are upper case. Mismatches are ordered by role, object type, object and privilege.

## Suite

`./gradlew :maintenance-cli:test` builds the candidate's `bootJar` and runs it as a child process against `pgvector/pgvector:0.8.7-pg17-trixie` (fresh container per test class, `bootstrap.sql` then `ops-ro-grant.sql` through `psql`) and S3Mock 5.2.3. Fixtures are synthetic, from one generator with a fixed seed and explicit ids and timestamps: 5,000 `pipeline.builds` (2,500 published), 20,000 `pipeline.verified_stage_results`, 2,000 collector jobs and runs, 2,000 scheduler runs. The recovery tests land the `migrate` K2 window (an uncommitted harness `GRANT` on `collector.flyway_schema_history` holds its `pg_class` row, so the CLI's REVOKE blocks) and a blocked `drill compare` (harness `ACCESS EXCLUSIVE` on `pipeline.builds` in the drill database), check the hit with `pg_blocking_pids`, kill the CLI, terminate its backends, release, and rerun.
