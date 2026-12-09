package io.github.kangwooju.doclens.maintenance.testsupport;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 고정 seed 합성 fixture, 모든 ID와 시각을 명시해 열 기본값(무작위 UUID, clock_timestamp)에 기대지 않음
 * 크기는 설계 고정값, builds 5,000(발행 2,500), verified_stage_results 20,000, collector job과 run 2,000, scheduler run 1,800
 */
public final class SyntheticFixture {

    /** 고정 seed */
    public static final long SEED = 20261209L;

    /** 시험 기준 시각, 모든 행은 이보다 앞섬 */
    public static final Instant AS_OF = Instant
            .parse("2026-12-01T00:00:00Z");

    /** Build 수 */
    public static final int BUILDS = 5_000;

    /** collector run 수 */
    public static final int COLLECTOR_RUNS = 2_000;

    /** Pack 정확 버전 목록, pack_id는 spring-boot-버전 */
    public static final List<String> VERSIONS = List
            .of(
                    "4.0.0",
                    "4.0.1",
                    "4.1.0",
                    "4.1.1",
                    "4.1.2"
            );

    private static final String PROJECT = "spring-boot";

    private static final String CONFIG_JSON = "{\"kind\":\"processing-config-v1\"}";

    private static final Map<String, List<String>> STAGES_BY_STATUS = Map
            .of(
                    "SUCCEEDED",
                    List
                            .of(
                                    "PARSE",
                                    "CHUNK",
                                    "EMBED",
                                    "EXPORT",
                                    "VERIFY"
                            ),
                    "SEALED",
                    List
                            .of(
                                    "PARSE",
                                    "CHUNK",
                                    "EMBED",
                                    "EXPORT"
                            ),
                    "NEEDS_REVIEW",
                    List
                            .of(
                                    "PARSE",
                                    "CHUNK",
                                    "EMBED"
                            ),
                    "RUNNING",
                    List
                            .of(),
                    "FAILED",
                    List
                            .of()
            );

    private static final Map<String, Integer> STATUS_COUNTS = Map
            .of(
                    "SUCCEEDED",
                    2_500,
                    "SEALED",
                    1_500,
                    "NEEDS_REVIEW",
                    500,
                    "RUNNING",
                    250,
                    "FAILED",
                    250
            );

    private static final List<String> JOB_STATES = List
            .of(
                    "SUCCEEDED",
                    "SUCCEEDED",
                    "SUCCEEDED",
                    "SUCCEEDED",
                    "SUCCEEDED",
                    "SUCCEEDED",
                    "SUCCEEDED",
                    "FAILED_FINAL",
                    "NEEDS_REVIEW",
                    "CANCELLED"
            );

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private final List<Build> builds;

    private final List<Stage> stages;

    private final List<Run> runs;

    /** Build 한 행에서 시험이 보는 값 */
    public record Build(
            UUID buildId,
            String exactVersion,
            String status,
            Instant createdAt,
            Long publicationSequence,
            Instant publishedAt,
            int documentCount
    ) {

        /** project-정확 버전 */
        public String packId() {

            return PROJECT + "-" + exactVersion;
        }
    }

    /** verified_stage_results 한 행 */
    public record Stage(
            UUID buildId,
            String stage,
            int itemCount,
            long byteCount,
            Instant createdAt
    ) {
    }

    /** collector job, collection run, scheduler run 한 묶음, scheduler run이 없으면 그 ID는 null */
    public record Run(
            UUID runId,
            UUID jobId,
            String jobState,
            String discoveryState,
            Instant startedAt,
            Long readinessSequence,
            UUID readyRunId,
            UUID schedulerRunId,
            String schedulerState
    ) {
    }

    // 생성한 세 목록
    private SyntheticFixture(
            List<Build> builds,
            List<Stage> stages,
            List<Run> runs
    ) {

        this.builds = builds;
        this.stages = stages;
        this.runs = runs;
    }

    /** 고정 seed로 만든 fixture */
    public static SyntheticFixture generate() {

        Random random = new Random(SEED);
        List<Build> builds = builds(random);
        List<Stage> stages = new ArrayList<>();

        for (Build build : builds) {
            int order = 0;

            for (String stage : STAGES_BY_STATUS
                    .get(build
                            .status())) {
                order++;
                stages
                        .add(new Stage(
                                build
                                        .buildId(),
                                stage,
                                1 + random
                                        .nextInt(5_000),
                                1_000L + random
                                        .nextInt(1_000_000),
                                build
                                        .createdAt()
                                        .plusSeconds(10L * order)
                        ));
            }
        }

        return new SyntheticFixture(
                builds,
                stages,
                runs(random)
        );
    }

    /** Build 목록, created_at 내림차순 */
    public List<Build> builds() {

        return builds;
    }

    /** 단계 영수증 목록 */
    public List<Stage> stages() {

        return stages;
    }

    /** collector run 목록, started_at 내림차순 */
    public List<Run> runs() {

        return runs;
    }

    /** Pack별 가장 높은 발행 번호의 Build */
    public Map<String, Build> latestPublished() {

        Map<String, Build> latest = new TreeMap<>();

        for (Build build : builds) {
            if (build
                    .publicationSequence() != null) {
                latest
                        .merge(
                                build
                                        .packId(),
                                build,
                                (left, right) -> left
                                        .publicationSequence() >= right
                                                .publicationSequence() ? left : right
                        );
            }
        }

        return latest;
    }

    /** superuser 연결에 모든 행 적재, trigger는 session_replication_role로 끔 */
    public void load(Connection connection) throws SQLException {

        connection
                .setAutoCommit(false);

        try (Statement statement = connection
                .createStatement()) {
            statement
                    .execute("SET LOCAL session_replication_role = replica");
        }

        insertBuilds(connection);
        insertStages(connection);
        insertRuns(connection);
        connection
                .commit();
        connection
                .setAutoCommit(true);
    }

    /** status 명세대로 계산한 기대 stdout JSON */
    public JsonNode expectedStatus(
            Instant asOf,
            int days
    ) {

        Instant from = asOf
                .minusSeconds(86_400L * days);
        Map<UUID, List<Stage>> stagesByBuild = new HashMap<>();

        for (Stage stage : stages) {
            stagesByBuild
                    .computeIfAbsent(
                            stage
                                    .buildId(),
                            key -> new ArrayList<>()
                    )
                    .add(stage);
        }

        List<Build> window = builds
                .stream()
                .filter(build -> !build
                        .createdAt()
                        .isBefore(from)
                        && build
                                .createdAt()
                                .isBefore(asOf))
                .sorted(Comparator
                        .comparing(Build::createdAt)
                        .reversed()
                        .thenComparing(build -> build
                                .buildId()
                                .toString()))
                .toList();

        ObjectNode root = JSON
                .createObjectNode();
        root
                .put(
                        "command",
                        "status"
                );
        root
                .put(
                        "asOf",
                        asOf
                                .toString()
                );
        root
                .put(
                        "days",
                        days
                );

        ObjectNode buildSection = root
                .putObject("builds");
        buildSection
                .put(
                        "total",
                        window
                                .size()
                );
        ObjectNode byStatus = buildSection
                .putObject("byStatus");
        Map<String, Integer> counts = new TreeMap<>();
        window
                .forEach(build -> counts
                        .merge(
                                build
                                        .status(),
                                1,
                                Integer::sum
                        ));
        counts
                .forEach(byStatus::put);
        ArrayNode items = buildSection
                .putArray("items");

        for (Build build : window) {
            ObjectNode item = items
                    .addObject();
            item
                    .put(
                            "buildId",
                            build
                                    .buildId()
                                    .toString()
                    );
            item
                    .put(
                            "packId",
                            build
                                    .packId()
                    );
            item
                    .put(
                            "status",
                            build
                                    .status()
                    );
            item
                    .put(
                            "createdAt",
                            build
                                    .createdAt()
                                    .toString()
                    );
            item
                    .put(
                            "publicationSequence",
                            build
                                    .publicationSequence()
                    );
            item
                    .put(
                            "publishedAt",
                            build
                                    .publishedAt() == null ? null : build
                                            .publishedAt()
                                            .toString()
                    );
            ArrayNode stageItems = item
                    .putArray("stages");
            stagesByBuild
                    .getOrDefault(
                            build
                                    .buildId(),
                            List
                                    .of()
                    )
                    .stream()
                    .sorted(Comparator
                            .comparing(Stage::stage))
                    .forEach(stage -> stageItems
                            .addObject()
                            .put(
                                    "stage",
                                    stage
                                            .stage()
                            )
                            .put(
                                    "itemCount",
                                    stage
                                            .itemCount()
                            ));
        }

        ArrayNode publications = root
                .putArray("publications");

        for (String version : VERSIONS) {
            String packId = PROJECT + "-" + version;
            List<Build> published = builds
                    .stream()
                    .filter(build -> build
                            .packId()
                            .equals(packId)
                            && build
                                    .publicationSequence() != null)
                    .toList();
            publications
                    .addObject()
                    .put(
                            "packId",
                            packId
                    )
                    .put(
                            "latestSequence",
                            published
                                    .stream()
                                    .map(Build::publicationSequence)
                                    .max(Long::compare)
                                    .orElse(null)
                    )
                    .put(
                            "publishedCount",
                            published
                                    .size()
                    );
        }

        List<Run> runWindow = runs
                .stream()
                .filter(run -> !run
                        .startedAt()
                        .isBefore(from)
                        && run
                                .startedAt()
                                .isBefore(asOf))
                .sorted(Comparator
                        .comparing(Run::startedAt)
                        .reversed()
                        .thenComparing(run -> run
                                .runId()
                                .toString()))
                .toList();
        ObjectNode runSection = root
                .putObject("collectorRuns");
        runSection
                .put(
                        "total",
                        runWindow
                                .size()
                );
        ArrayNode runItems = runSection
                .putArray("items");

        for (Run run : runWindow) {
            runItems
                    .addObject()
                    .put(
                            "runId",
                            run
                                    .runId()
                                    .toString()
                    )
                    .put(
                            "jobId",
                            run
                                    .jobId()
                                    .toString()
                    )
                    .put(
                            "jobState",
                            run
                                    .jobState()
                    )
                    .put(
                            "discoveryState",
                            run
                                    .discoveryState()
                    )
                    .put(
                            "startedAt",
                            run
                                    .startedAt()
                                    .toString()
                    )
                    .put(
                            "readinessSequence",
                            run
                                    .readinessSequence()
                    )
                    .put(
                            "schedulerState",
                            run
                                    .schedulerState()
                    );
        }

        // 숫자 노드 종류를 파싱 결과와 맞추려 한 번 직렬화 후 다시 읽음
        return JSON
                .readTree(JSON
                        .writeValueAsString(root));
    }

    // Build 목록과 Pack별 발행 번호
    private static List<Build> builds(Random random) {

        List<String> statuses = new ArrayList<>();
        STATUS_COUNTS
                .entrySet()
                .stream()
                .sorted(Map.Entry
                        .comparingByKey())
                .forEach(entry -> statuses
                        .addAll(Collections
                                .nCopies(
                                        entry
                                                .getValue(),
                                        entry
                                                .getKey()
                                )));
        Collections
                .shuffle(
                        statuses,
                        random
                );

        List<UUID> ids = new ArrayList<>();
        List<String> versions = new ArrayList<>();
        List<Instant> created = new ArrayList<>();
        List<Integer> documents = new ArrayList<>();

        for (int index = 0; index < BUILDS; index++) {
            ids
                    .add(new UUID(
                            random
                                    .nextLong(),
                            random
                                    .nextLong()
                    ));
            versions
                    .add(VERSIONS
                            .get(random
                                    .nextInt(VERSIONS
                                            .size())));
            created
                    .add(AS_OF
                            .minusSeconds(2_000L * index + 1_000L + random
                                    .nextInt(1_000)));
            documents
                    .add(1 + random
                            .nextInt(2_000));
        }

        Map<String, Long> sequences = new HashMap<>();
        Long[] publication = new Long[BUILDS];
        Instant[] publishedAt = new Instant[BUILDS];

        for (int index = BUILDS - 1; index >= 0; index--) {
            if (statuses
                    .get(index)
                    .equals("SUCCEEDED")) {
                publication[index] = sequences
                        .merge(
                                versions
                                        .get(index),
                                1L,
                                Long::sum
                        );
                publishedAt[index] = created
                        .get(index)
                        .plusSeconds(60L + random
                                .nextInt(540));
            }
        }

        List<Build> builds = new ArrayList<>();

        for (int index = 0; index < BUILDS; index++) {
            builds
                    .add(new Build(
                            ids
                                    .get(index),
                            versions
                                    .get(index),
                            statuses
                                    .get(index),
                            created
                                    .get(index),
                            publication[index],
                            publishedAt[index],
                            documents
                                    .get(index)
                    ));
        }

        return List
                .copyOf(builds);
    }

    // collector run 목록과 준비 번호
    private static List<Run> runs(Random random) {

        List<UUID[]> ids = new ArrayList<>();
        List<String> states = new ArrayList<>();
        List<Instant> started = new ArrayList<>();
        List<Boolean> ready = new ArrayList<>();

        for (int index = 0; index < COLLECTOR_RUNS; index++) {
            ids
                    .add(new UUID[] {
                            new UUID(
                                    random
                                            .nextLong(),
                                    random
                                            .nextLong()
                            ),
                            new UUID(
                                    random
                                            .nextLong(),
                                    random
                                            .nextLong()
                            ),
                            new UUID(
                                    random
                                            .nextLong(),
                                    random
                                            .nextLong()
                            ),
                            new UUID(
                                    random
                                            .nextLong(),
                                    random
                                            .nextLong()
                            )
                    });
            states
                    .add(JOB_STATES
                            .get(random
                                    .nextInt(JOB_STATES
                                            .size())));
            started
                    .add(AS_OF
                            .minusSeconds(5_000L * index + 2_000L + random
                                    .nextInt(1_000)));
            ready
                    .add(random
                            .nextBoolean());
        }

        long readiness = 0;
        Long[] readinessSequence = new Long[COLLECTOR_RUNS];

        for (int index = COLLECTOR_RUNS - 1; index >= 0; index--) {
            if (states
                    .get(index)
                    .equals("SUCCEEDED")
                    && ready
                            .get(index)) {
                readiness++;
                readinessSequence[index] = readiness;
            }
        }

        List<Run> runs = new ArrayList<>();

        for (int index = 0; index < COLLECTOR_RUNS; index++) {
            String state = states
                    .get(index);
            boolean scheduled = index % 10 != 3;
            UUID[] runIds = ids
                    .get(index);
            runs
                    .add(new Run(
                            runIds[0],
                            runIds[1],
                            state,
                            switch (state) {
                                case "SUCCEEDED" -> "SEALED";
                                case "CANCELLED" -> "DISCOVERING";
                                default -> "CLOSED";
                            },
                            started
                                    .get(index),
                            readinessSequence[index],
                            readinessSequence[index] == null ? null : runIds[2],
                            scheduled ? runIds[3] : null,
                            scheduled ? (state
                                    .equals("SUCCEEDED") ? "DONE" : "FAILED") : null
                    ));
        }

        return List
                .copyOf(runs);
    }

    // pipeline.builds 적재, 해시 열은 행 번호로 정한 값
    private void insertBuilds(Connection connection) throws SQLException {

        String configHash = "sha256:" + sha256(CONFIG_JSON);

        try (PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO pipeline.builds (
                            build_id, job_key, pack_id, source_attribution, created_by, project, exact_version,
                            applicability, run_input_snapshot_hash, input_scope_key, input_snapshot_hash,
                            processing_config_hash, processing_config_json, parser_policy_version,
                            chunker_policy_version, source_digest, document_count, status, failure_reason,
                            pack_object_key, pack_checksum, pack_size_bytes, pack_logical_sha256, created_at,
                            publication_sequence, published_at)
                        VALUES (?, ?, ?, 'synthetic', 'synthetic', ?, ?, 'EXACT_RELEASE', ?, ?, ?, ?, ?, 'p1', 'c1',
                            ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)) {
            int index = 0;

            for (Build build : builds) {
                boolean succeeded = build
                        .status()
                        .equals("SUCCEEDED");
                String id = build
                        .buildId()
                        .toString();
                int column = 1;
                statement
                        .setObject(
                                column++,
                                build
                                        .buildId()
                        );
                statement
                        .setString(
                                column++,
                                hash(
                                        "job",
                                        index
                                )
                        );
                statement
                        .setString(
                                column++,
                                build
                                        .packId()
                        );
                statement
                        .setString(
                                column++,
                                PROJECT
                        );
                statement
                        .setString(
                                column++,
                                build
                                        .exactVersion()
                        );
                statement
                        .setString(
                                column++,
                                hash(
                                        "run-input",
                                        index
                                )
                        );
                statement
                        .setString(
                                column++,
                                hash(
                                        "scope",
                                        index
                                )
                        );
                statement
                        .setString(
                                column++,
                                hash(
                                        "snapshot",
                                        index
                                )
                        );
                statement
                        .setString(
                                column++,
                                configHash
                        );
                statement
                        .setString(
                                column++,
                                CONFIG_JSON
                        );
                statement
                        .setString(
                                column++,
                                hash(
                                        "source",
                                        index
                                )
                        );
                statement
                        .setInt(
                                column++,
                                build
                                        .documentCount()
                        );
                statement
                        .setString(
                                column++,
                                build
                                        .status()
                        );
                statement
                        .setString(
                                column++,
                                build
                                        .status()
                                        .equals("FAILED") ? "synthetic failure" : null
                        );
                statement
                        .setString(
                                column++,
                                succeeded ? "packs/" + build
                                        .packId() + "/" + id + "/" + sha256(id) + ".pack" : null
                        );
                statement
                        .setString(
                                column++,
                                succeeded ? hash(
                                        "pack",
                                        index
                                ) : null
                        );
                statement
                        .setObject(
                                column++,
                                succeeded ? 1_000_000L + index : null
                        );
                statement
                        .setString(
                                column++,
                                succeeded ? hash(
                                        "logical",
                                        index
                                ) : null
                        );
                statement
                        .setObject(
                                column++,
                                time(build
                                        .createdAt())
                        );
                statement
                        .setObject(
                                column++,
                                build
                                        .publicationSequence()
                        );
                statement
                        .setObject(
                                column,
                                time(build
                                        .publishedAt())
                        );
                statement
                        .addBatch();
                index++;
            }

            statement
                    .executeBatch();
        }
    }

    // pipeline.verified_stage_results 적재
    private void insertStages(Connection connection) throws SQLException {

        try (PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO pipeline.verified_stage_results (build_id, stage, output_digest, item_count, byte_count, created_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)) {
            int index = 0;

            for (Stage stage : stages) {
                statement
                        .setObject(
                                1,
                                stage
                                        .buildId()
                        );
                statement
                        .setString(
                                2,
                                stage
                                        .stage()
                        );
                statement
                        .setString(
                                3,
                                hash(
                                        "digest",
                                        index
                                )
                        );
                statement
                        .setInt(
                                4,
                                stage
                                        .itemCount()
                        );
                statement
                        .setLong(
                                5,
                                stage
                                        .byteCount()
                        );
                statement
                        .setObject(
                                6,
                                time(stage
                                        .createdAt())
                        );
                statement
                        .addBatch();
                index++;
            }

            statement
                    .executeBatch();
        }
    }

    // collector.jobs, collector.collection_runs, scheduler.runs 적재
    private void insertRuns(Connection connection) throws SQLException {

        try (PreparedStatement jobs = connection
                .prepareStatement("""
                        INSERT INTO collector.jobs (
                            job_id, request_id, request_hash, request_body, state, attempt_count, last_error_code,
                            result_key, result_hash, result_size, created_at, updated_at)
                        VALUES (?, ?, ?, '{"synthetic":true}'::jsonb, ?, 1, ?, ?, ?, ?, ?, ?)
                        """);
                PreparedStatement collectionRuns = connection
                        .prepareStatement("""
                                INSERT INTO collector.collection_runs (
                                    run_id, job_id, snapshot_id, scope_hash, source_registry_hash, observation_sequence,
                                    started_at, discovery_state, sealed_at, targets_key, targets_hash, targets_size,
                                    discovery_key, discovery_hash, discovery_size, ready_run_id, readiness_sequence,
                                    ready_created_at)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                """);
                PreparedStatement schedulerRuns = connection
                        .prepareStatement("""
                                INSERT INTO scheduler.runs (
                                    run_id, schedule_key, slot_key, state, delivery_state, failed_stage, failure_kind,
                                    collection_request, collector_job_id, result, attempt_count, next_attempt_at,
                                    created_at, updated_at)
                                VALUES (?, 'daily', ?, ?, 'SENT', ?, ?, '{}', ?, ?::jsonb, 1, ?, ?, ?)
                                """)) {
            int index = 0;

            for (Run run : runs) {
                boolean succeeded = run
                        .jobState()
                        .equals("SUCCEEDED");
                boolean errored = run
                        .jobState()
                        .equals("FAILED_FINAL")
                        || run
                                .jobState()
                                .equals("NEEDS_REVIEW");
                boolean sealed = !run
                        .discoveryState()
                        .equals("DISCOVERING");
                boolean discovered = run
                        .discoveryState()
                        .equals("SEALED");
                OffsetDateTime started = time(run
                        .startedAt());
                String key = "runs/" + run
                        .runId();

                jobs
                        .setObject(
                                1,
                                run
                                        .jobId()
                        );
                jobs
                        .setObject(
                                2,
                                run
                                        .jobId()
                        );
                jobs
                        .setString(
                                3,
                                hash(
                                        "request",
                                        index
                                )
                        );
                jobs
                        .setString(
                                4,
                                run
                                        .jobState()
                        );
                jobs
                        .setString(
                                5,
                                errored ? "SYNTHETIC" : null
                        );
                jobs
                        .setString(
                                6,
                                succeeded ? "manifests/" + run
                                        .runId() + ".json" : null
                        );
                jobs
                        .setString(
                                7,
                                succeeded ? hash(
                                        "result",
                                        index
                                ) : null
                        );
                jobs
                        .setObject(
                                8,
                                succeeded ? 4_096L : null
                        );
                jobs
                        .setObject(
                                9,
                                started
                                        .minusSeconds(5)
                        );
                jobs
                        .setObject(
                                10,
                                started
                                        .plusSeconds(900)
                        );
                jobs
                        .addBatch();

                collectionRuns
                        .setObject(
                                1,
                                run
                                        .runId()
                        );
                collectionRuns
                        .setObject(
                                2,
                                run
                                        .jobId()
                        );
                collectionRuns
                        .setObject(
                                3,
                                run
                                        .runId()
                        );
                collectionRuns
                        .setString(
                                4,
                                hash(
                                        "run-scope",
                                        index
                                )
                        );
                collectionRuns
                        .setString(
                                5,
                                hash(
                                        "registry",
                                        index
                                )
                        );
                collectionRuns
                        .setLong(
                                6,
                                COLLECTOR_RUNS - index
                        );
                collectionRuns
                        .setObject(
                                7,
                                started
                        );
                collectionRuns
                        .setString(
                                8,
                                run
                                        .discoveryState()
                        );
                collectionRuns
                        .setObject(
                                9,
                                sealed ? started
                                        .plusSeconds(600) : null
                        );
                collectionRuns
                        .setString(
                                10,
                                sealed ? key + "/targets.jsonl" : null
                        );
                collectionRuns
                        .setString(
                                11,
                                sealed ? hash(
                                        "targets",
                                        index
                                ) : null
                        );
                collectionRuns
                        .setObject(
                                12,
                                sealed ? 2_048L : null
                        );
                collectionRuns
                        .setString(
                                13,
                                discovered ? key + "/discovery.json" : null
                        );
                collectionRuns
                        .setString(
                                14,
                                discovered ? hash(
                                        "discovery",
                                        index
                                ) : null
                        );
                collectionRuns
                        .setObject(
                                15,
                                discovered ? 1_024L : null
                        );
                collectionRuns
                        .setObject(
                                16,
                                run
                                        .readyRunId()
                        );
                collectionRuns
                        .setObject(
                                17,
                                run
                                        .readinessSequence()
                        );
                collectionRuns
                        .setObject(
                                18,
                                run
                                        .readinessSequence() == null ? null : started
                                                .plusSeconds(700)
                        );
                collectionRuns
                        .addBatch();

                if (run
                        .schedulerRunId() != null) {
                    boolean done = run
                            .schedulerState()
                            .equals("DONE");
                    schedulerRuns
                            .setObject(
                                    1,
                                    run
                                            .schedulerRunId()
                            );
                    schedulerRuns
                            .setString(
                                    2,
                                    "manual:s" + index
                            );
                    schedulerRuns
                            .setString(
                                    3,
                                    run
                                            .schedulerState()
                            );
                    schedulerRuns
                            .setString(
                                    4,
                                    done ? null : "COLLECTING"
                            );
                    schedulerRuns
                            .setString(
                                    5,
                                    done ? null : "REJECTED"
                            );
                    schedulerRuns
                            .setObject(
                                    6,
                                    run
                                            .jobId()
                            );
                    schedulerRuns
                            .setString(
                                    7,
                                    done ? "{}" : null
                            );
                    schedulerRuns
                            .setObject(
                                    8,
                                    started
                            );
                    schedulerRuns
                            .setObject(
                                    9,
                                    started
                                            .minusSeconds(10)
                            );
                    schedulerRuns
                            .setObject(
                                    10,
                                    started
                                            .plusSeconds(1_000)
                            );
                    schedulerRuns
                            .addBatch();
                }

                index++;
            }

            jobs
                    .executeBatch();
            collectionRuns
                    .executeBatch();
            schedulerRuns
                    .executeBatch();
        }
    }

    // 라벨과 행 번호로 정한 sha256:hex 값
    private static String hash(
            String label,
            int index
    ) {

        return "sha256:" + sha256(label + ":" + index);
    }

    // UTF-8 문자열의 sha256 hex
    private static String sha256(String text) {

        try {
            return HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(text
                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // timestamptz 값, null 유지
    private static OffsetDateTime time(Instant instant) {

        return instant == null ? null : OffsetDateTime
                .ofInstant(
                        instant,
                        ZoneOffset.UTC
                );
    }
}
