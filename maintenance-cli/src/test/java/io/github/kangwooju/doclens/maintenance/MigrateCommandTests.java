package io.github.kangwooju.doclens.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import io.github.kangwooju.doclens.maintenance.testsupport.CliProcess;
import io.github.kangwooju.doclens.maintenance.testsupport.CliResult;
import io.github.kangwooju.doclens.maintenance.testsupport.PostgresCluster;
import io.github.kangwooju.doclens.maintenance.testsupport.RepoFiles;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("migrate 명령")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MigrateCommandTests {

    private static final List<String> SCHEMAS = List
            .of(
                    "collector",
                    "scheduler",
                    "pipeline"
            );

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private static PostgresCluster cluster;

    // 클래스가 함께 쓰는 새 클러스터
    @BeforeAll
    static void start() {

        cluster = PostgresCluster
                .start();
    }

    // 클러스터 종료
    @AfterAll
    static void stop() {

        cluster
                .close();
    }

    @Test
    @Order(1)
    @DisplayName("빈 DB에 collector, scheduler, pipeline을 순서대로 적용해 이력 표마다 REVOKE하고 마지막에 batch 스키마 적용")
    void appliesSchemasInOrderAndRevokes() {

        CliResult result = migrate();

        assertEquals(
                0,
                result
                        .exitCode(),
                result::describe
        );
        assertEquals(
                JSON
                        .readTree("""
                                {"command": "migrate",
                                 "schemas": [{"schema": "collector", "applied": 2, "version": 2},
                                             {"schema": "scheduler", "applied": 1, "version": 1},
                                             {"schema": "pipeline", "applied": 4, "version": 4},
                                             {"schema": "batch", "applied": 2, "version": 901}]}
                                """),
                result
                        .json()
        );
        assertTrue(
                result
                        .stderr()
                        .contains(CliProcess.READY_MARK + "migrate"),
                result::describe
        );

        for (String schema : SCHEMAS) {
            assertTrue(
                    cluster
                            .historyRevoked(schema),
                    schema
            );
        }
    }

    @Test
    @Order(2)
    @DisplayName("다시 실행하면 적용 0건, 같은 버전, REVOKE와 이력 행 유지")
    void rerunIsIdempotent() {

        CliResult result = migrate();

        assertEquals(
                0,
                result
                        .exitCode(),
                result::describe
        );
        assertEquals(
                JSON
                        .readTree("""
                                {"command": "migrate",
                                 "schemas": [{"schema": "collector", "applied": 0, "version": 2},
                                             {"schema": "scheduler", "applied": 0, "version": 1},
                                             {"schema": "pipeline", "applied": 0, "version": 4},
                                             {"schema": "batch", "applied": 0, "version": 901}]}
                                """),
                result
                        .json()
        );

        for (String schema : SCHEMAS) {
            assertTrue(
                    cluster
                            .historyRevoked(schema),
                    schema
            );
            assertEquals(
                    0,
                    cluster
                            .duplicateHistoryRows(schema),
                    schema
            );
        }
    }

    @Test
    @Order(3)
    @DisplayName("--release가 없거나 migration 폴더가 없으면 사용법 오류 2, stdout 비어 있음")
    void rejectsMissingRelease() {

        CliResult missing = CliProcess
                .run(
                        cluster
                                .migratorEnv(),
                        "migrate"
                );
        CliResult noFolder = CliProcess
                .run(
                        cluster
                                .migratorEnv(),
                        "migrate",
                        "--release=" + RepoFiles
                                .root()
                                .resolve("maintenance-cli")
                );

        for (CliResult result : List
                .of(
                        missing,
                        noFolder
                )) {
            assertEquals(
                    2,
                    result
                            .exitCode(),
                    result::describe
            );
            assertTrue(
                    result
                            .stdout()
                            .isBlank(),
                    result::describe
            );
        }
    }

    @Test
    @Order(4)
    @DisplayName("알 수 없는 명령, 옵션, 중복 옵션, 잘못된 값은 사용법 오류 2")
    void rejectsUnknownCommandsAndOptions() {

        List<List<String>> invocations = List
                .of(
                        List
                                .of(),
                        List
                                .of("frobnicate"),
                        List
                                .of(
                                        "migrate",
                                        "--release=" + RepoFiles
                                                .root(),
                                        "--bogus=1"
                                ),
                        List
                                .of(
                                        "migrate",
                                        "--release=" + RepoFiles
                                                .root(),
                                        "--release=" + RepoFiles
                                                .root()
                                ),
                        List
                                .of(
                                        "status",
                                        "--days=0"
                                ),
                        List
                                .of(
                                        "status",
                                        "--page-size=abc"
                                ),
                        List
                                .of(
                                        "status",
                                        "--as-of=yesterday"
                                ),
                        List
                                .of("drill"),
                        List
                                .of(
                                        "drill",
                                        "compare",
                                        "--mode=tape",
                                        "--out=/tmp"
                                ),
                        List
                                .of(
                                        "drill",
                                        "compare",
                                        "--mode=drill"
                                ),
                        List
                                .of(
                                        "check",
                                        "acl",
                                        "--days=1"
                                )
                );

        for (List<String> invocation : invocations) {
            CliResult result = CliProcess
                    .run(
                            cluster
                                    .opsEnv(),
                            invocation
                                    .toArray(String[]::new)
                    );

            assertEquals(
                    2,
                    result
                            .exitCode(),
                    () -> invocation + "\n" + result
                            .describe()
            );
        }
    }

    // 저장소 루트를 release로 한 migrate
    private static CliResult migrate() {

        return CliProcess
                .run(
                        cluster
                                .migratorEnv(),
                        "migrate",
                        "--release=" + RepoFiles
                                .root()
                );
    }
}
