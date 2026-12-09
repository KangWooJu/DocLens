package io.github.kangwooju.doclens.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.maintenance.testsupport.CliProcess;
import io.github.kangwooju.doclens.maintenance.testsupport.CliResult;
import io.github.kangwooju.doclens.maintenance.testsupport.MaintenanceSetup;
import io.github.kangwooju.doclens.maintenance.testsupport.PostgresCluster;
import io.github.kangwooju.doclens.maintenance.testsupport.S3MockServer;
import io.github.kangwooju.doclens.maintenance.testsupport.SyntheticFixture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

@DisplayName("drill compare 명령")
class DrillCompareCommandTests {

    private static final SyntheticFixture FIXTURE = SyntheticFixture
            .generate();

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private static final String DRILL = "doclens_drill";

    private static final String CHANGED = "doclens_drill_changed";

    private static final String CHANGED_PACK = "spring-boot-4.1.2";

    private static PostgresCluster cluster;

    private static S3MockServer s3;

    @TempDir
    static Path credentials;

    @TempDir
    Path out;

    // migrate, fixture, 같은 drill DB, 바뀐 drill DB, Pack별 최신 발행 객체
    @BeforeAll
    static void start() {

        cluster = MaintenanceSetup
                .migratedWithFixture(FIXTURE);
        cluster
                .createDrill(DRILL);
        cluster
                .createDrill(CHANGED);
        cluster
                .execute(
                        CHANGED,
                        "INSERT INTO scheduler.runs (run_id, schedule_key, slot_key, collection_request, created_at, updated_at, next_attempt_at) "
                                + "VALUES ('00000000-0000-0000-0000-000000000001', 'daily', 'manual:extra', '{}', "
                                + "'2026-11-30T00:00:00Z', '2026-11-30T00:00:00Z', '2026-11-30T00:00:00Z')",
                        "DELETE FROM pipeline.flyway_schema_history WHERE version::int = 4",
                        "SET session_replication_role = replica",
                        "UPDATE pipeline.builds SET publication_sequence = NULL, published_at = NULL WHERE build_id = '" + FIXTURE
                                .latestPublished()
                                .get(CHANGED_PACK)
                                .buildId() + "'"
                );
        s3 = S3MockServer
                .start();
        FIXTURE
                .latestPublished()
                .forEach((packId, build) -> s3
                        .putPublication(
                                packId,
                                build
                                        .publicationSequence(),
                                build
                                        .buildId()
                                        .toString()
                        ));
    }

    // 컨테이너 종료
    @AfterAll
    static void stop() {

        s3
                .close();
        cluster
                .close();
    }

    @Test
    @DisplayName("같은 drill DB면 종료 0, 세 스키마 표 행 수, Flyway 버전, 발행 번호가 모두 같음")
    void drillMatches() throws Exception {

        CliResult result = drill(DRILL);

        assertEquals(
                0,
                result
                        .exitCode(),
                result::describe
        );

        JsonNode json = result
                .json();
        assertTrue(json
                .get("match")
                .asBoolean());
        assertEquals(
                0,
                json
                        .get("mismatches")
                        .size()
        );
        assertEquals(
                List
                        .of(
                                "collector",
                                "scheduler",
                                "pipeline"
                        ),
                json
                        .get("schemas")
                        .valueStream()
                        .map(schema -> schema
                                .get("schema")
                                .asString())
                        .toList()
        );
        assertEquals(
                JSON
                        .readTree("{\"table\": \"builds\", \"production\": 5000, \"drill\": 5000}"),
                table(
                        json,
                        "pipeline",
                        "builds"
                )
        );
        assertEquals(
                JSON
                        .readTree("{\"table\": \"verified_stage_results\", \"production\": 20000, \"drill\": 20000}"),
                table(
                        json,
                        "pipeline",
                        "verified_stage_results"
                )
        );
        assertEquals(
                JSON
                        .readTree("{\"production\": 2, \"drill\": 2}"),
                json
                        .get("schemas")
                        .get(0)
                        .get("flywayVersion")
        );
        assertEquals(
                SyntheticFixture.VERSIONS
                        .size(),
                json
                        .get("publications")
                        .size()
        );
        assertRunDirectory(
                result,
                List
                        .of(
                                "collector.json",
                                "pipeline.json",
                                "result.json",
                                "scheduler.json"
                        )
        );
    }

    @Test
    @DisplayName("바뀐 drill DB면 종료 1, flyway, rows, publication 불일치를 명세 순서대로 보고")
    void drillReportsMismatches() {

        CliResult result = drill(CHANGED);

        assertEquals(
                1,
                result
                        .exitCode(),
                result::describe
        );

        long latest = FIXTURE
                .latestPublished()
                .get(CHANGED_PACK)
                .publicationSequence();
        long schedulerRuns = Long
                .parseLong(cluster
                        .single(
                                PostgresCluster.DATABASE,
                                "SELECT count(*) FROM scheduler.runs"
                        ));

        assertFalse(result
                .json()
                .get("match")
                .asBoolean());
        assertEquals(
                JSON
                        .readTree("""
                                [{"kind": "rows", "object": "scheduler.runs", "production": %d, "drill": %d},
                                 {"kind": "flyway", "object": "pipeline", "production": 4, "drill": 3},
                                 {"kind": "rows", "object": "pipeline.flyway_schema_history", "production": 4, "drill": 3},
                                 {"kind": "publication", "object": "%s", "production": %d, "drill": %d}]
                                """
                                .formatted(
                                        schedulerRuns,
                                        schedulerRuns + 1,
                                        CHANGED_PACK,
                                        latest,
                                        latest - 1
                                )),
                result
                        .json()
                        .get("mismatches")
        );
    }

    @Test
    @DisplayName("s3 모드는 DB 최신 발행 번호부터 404까지 GET, 모두 같으면 종료 0")
    void s3Matches() throws Exception {

        CliResult result = s3Compare();

        assertEquals(
                0,
                result
                        .exitCode(),
                result::describe
        );

        ArrayNode packs = (ArrayNode) result
                .json()
                .get("packs");
        assertEquals(
                SyntheticFixture.VERSIONS
                        .size(),
                packs
                        .size()
        );

        for (JsonNode pack : packs) {
            SyntheticFixture.Build latest = FIXTURE
                    .latestPublished()
                    .get(pack
                            .get("packId")
                            .asString());
            assertEquals(
                    JSON
                            .readTree("""
                                    {"packId": "%s", "database": %d, "s3": %d, "databaseBuildId": "%s", "s3BuildId": "%s", "match": true}
                                    """
                                    .formatted(
                                            latest
                                                    .packId(),
                                            latest
                                                    .publicationSequence(),
                                            latest
                                                    .publicationSequence(),
                                            latest
                                                    .buildId(),
                                            latest
                                                    .buildId()
                                    )),
                    pack
            );
        }

        assertRunDirectory(
                result,
                List
                        .of(
                                "result.json",
                                "s3.json"
                        )
        );
    }

    @Test
    @DisplayName("S3가 DB보다 앞서거나 DB 최신 객체가 없으면 종료 1, 그 Pack만 불일치")
    void s3ReportsStaleDatabaseAndMissingObject() {

        SyntheticFixture.Build ahead = FIXTURE
                .latestPublished()
                .get("spring-boot-4.0.0");
        SyntheticFixture.Build missing = FIXTURE
                .latestPublished()
                .get("spring-boot-4.0.1");
        s3
                .putPublication(
                        ahead
                                .packId(),
                        ahead
                                .publicationSequence() + 1,
                        "00000000-0000-0000-0000-000000000002"
                );
        s3
                .deletePublication(
                        missing
                                .packId(),
                        missing
                                .publicationSequence()
                );

        try {
            CliResult result = s3Compare();

            assertEquals(
                    1,
                    result
                            .exitCode(),
                    result::describe
            );

            Map<String, JsonNode> packs = new HashMap<>();
            result
                    .json()
                    .get("packs")
                    .forEach(pack -> packs
                            .put(
                                    pack
                                            .get("packId")
                                            .asString(),
                                    pack
                            ));

            assertEquals(
                    JSON
                            .readTree("""
                                    {"packId": "%s", "database": %d, "s3": %d, "databaseBuildId": "%s", "s3BuildId": "%s", "match": false}
                                    """
                                    .formatted(
                                            ahead
                                                    .packId(),
                                            ahead
                                                    .publicationSequence(),
                                            ahead
                                                    .publicationSequence() + 1,
                                            ahead
                                                    .buildId(),
                                            ahead
                                                    .buildId()
                                    )),
                    packs
                            .get(ahead
                                    .packId())
            );
            assertEquals(
                    JSON
                            .readTree("""
                                    {"packId": "%s", "database": %d, "s3": null, "databaseBuildId": "%s", "s3BuildId": null, "match": false}
                                    """
                                    .formatted(
                                            missing
                                                    .packId(),
                                            missing
                                                    .publicationSequence(),
                                            missing
                                                    .buildId()
                                    )),
                    packs
                            .get(missing
                                    .packId())
            );
            assertEquals(
                    3,
                    packs
                            .values()
                            .stream()
                            .filter(pack -> pack
                                    .get("match")
                                    .asBoolean())
                            .count()
            );
        } finally {
            s3
                    .deletePublication(
                            ahead
                                    .packId(),
                            ahead
                                    .publicationSequence() + 1
                    );
            s3
                    .putPublication(
                            missing
                                    .packId(),
                            missing
                                    .publicationSequence(),
                            missing
                                    .buildId()
                                    .toString()
                    );
        }
    }

    // drill 모드 실행
    private CliResult drill(String drillDatabase) {

        return CliProcess
                .run(
                        cluster
                                .drillEnv(drillDatabase),
                        "drill",
                        "compare",
                        "--mode=drill",
                        "--out=" + out
                );
    }

    // s3 모드 실행
    private CliResult s3Compare() {

        Map<String, String> env = new HashMap<>(cluster
                .opsEnv());
        env
                .putAll(s3
                        .env(credentials));

        return CliProcess
                .run(
                        env,
                        "drill",
                        "compare",
                        "--mode=s3",
                        "--out=" + out
                );
    }

    // schema 항목의 표 하나
    private static JsonNode table(
            JsonNode json,
            String schema,
            String table
    ) {

        return json
                .get("schemas")
                .valueStream()
                .filter(entry -> entry
                        .get("schema")
                        .asString()
                        .equals(schema))
                .flatMap(entry -> entry
                        .get("tables")
                        .valueStream())
                .filter(entry -> entry
                        .get("table")
                        .asString()
                        .equals(table))
                .findFirst()
                .orElseThrow();
    }

    // out 아래 실행 폴더 하나, 파일 목록과 result.json이 stdout과 같은지 확인
    private void assertRunDirectory(
            CliResult result,
            List<String> files
    ) throws Exception {

        Path runDir = Path
                .of(result
                        .json()
                        .get("runDir")
                        .asString());

        assertEquals(
                out
                        .toRealPath(),
                runDir
                        .getParent()
                        .toRealPath()
        );
        assertTrue(runDir
                .getFileName()
                .toString()
                .matches("drill-\\d{8}T\\d{9}Z"));

        try (var listing = Files
                .list(runDir)) {
            assertEquals(
                    files,
                    listing
                            .map(path -> path
                                    .getFileName()
                                    .toString())
                            .sorted()
                            .toList()
            );
        }

        assertEquals(
                result
                        .json(),
                JSON
                        .readTree(runDir
                                .resolve("result.json")
                                .toFile())
        );
    }
}
