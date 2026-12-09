package io.github.kangwooju.doclens.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.maintenance.testsupport.CliProcess;
import io.github.kangwooju.doclens.maintenance.testsupport.CliResult;
import io.github.kangwooju.doclens.maintenance.testsupport.MaintenanceSetup;
import io.github.kangwooju.doclens.maintenance.testsupport.PostgresCluster;
import io.github.kangwooju.doclens.maintenance.testsupport.RecoveryLanding;
import io.github.kangwooju.doclens.maintenance.testsupport.RepoFiles;
import io.github.kangwooju.doclens.maintenance.testsupport.SyntheticFixture;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("복구 착지, kill 뒤 재실행")
class RecoveryLandingTests {

    // 이 정합성 시험의 착지 시도 상한, 측정의 20회 상한과 별개
    private static final int ATTEMPTS = 5;

    private static final Duration BLOCK_DEADLINE = Duration
            .ofSeconds(20);

    private static final Duration TERMINATE_DEADLINE = Duration
            .ofSeconds(10);

    private static final String DRILL = "doclens_drill";

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    @TempDir
    Path out;

    @Test
    @DisplayName("migrate K2 창: collector Flyway commit 뒤 REVOKE가 막힌 채 kill, 재실행이 REVOKE와 나머지 스키마를 마침")
    void migrateRecoversFromK2Window() throws Exception {

        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try (PostgresCluster cluster = PostgresCluster
                    .start()) {
                CompletableFuture<Optional<RecoveryLanding>> holding = CompletableFuture
                        .supplyAsync(() -> holdHistory(cluster));
                CliProcess cli = CliProcess
                        .start(
                                cluster
                                        .migratorEnv(),
                                "migrate",
                                "--release=" + RepoFiles
                                        .root()
                        );
                Optional<RecoveryLanding> held = holding
                        .get();

                if (held
                        .isEmpty()) {
                    cli
                            .kill();
                    continue;
                }

                try (RecoveryLanding landing = held
                        .get()) {
                    Optional<Integer> blocked = landing
                            .awaitBlockedCli(
                                    cluster,
                                    PostgresCluster.DATABASE,
                                    BLOCK_DEADLINE
                            );
                    boolean hit = blocked
                            .isPresent() && cluster
                                    .historyVersion("collector") == 2;
                    cli
                            .kill();
                    RecoveryLanding
                            .terminateCliBackends(
                                    cluster,
                                    TERMINATE_DEADLINE
                            );

                    if (!hit) {
                        continue;
                    }
                }

                // 창 확인: collector 이력은 목표 버전, REVOKE는 없음, scheduler는 시작 전
                assertEquals(
                        2,
                        cluster
                                .historyVersion("collector")
                );
                assertFalse(cluster
                        .historyRevoked("collector"));
                assertEquals(
                        "f",
                        cluster
                                .single(
                                        PostgresCluster.DATABASE,
                                        "SELECT to_regclass('scheduler.flyway_schema_history') IS NOT NULL"
                                )
                );

                CliResult rerun = CliProcess
                        .run(
                                cluster
                                        .migratorEnv(),
                                "migrate",
                                "--release=" + RepoFiles
                                        .root()
                        );

                assertEquals(
                        0,
                        rerun
                                .exitCode(),
                        rerun::describe
                );
                assertEquals(
                        JSON
                                .readTree("""
                                        {"command": "migrate",
                                         "schemas": [{"schema": "collector", "applied": 0, "version": 2},
                                                     {"schema": "scheduler", "applied": 1, "version": 1},
                                                     {"schema": "pipeline", "applied": 4, "version": 4},
                                                     {"schema": "batch", "applied": 2, "version": 901}]}
                                        """),
                        rerun
                                .json()
                );

                for (String schema : List
                        .of(
                                "collector",
                                "scheduler",
                                "pipeline"
                        )) {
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

                return;
            }
        }

        fail("migrate K2 window not landed in " + ATTEMPTS + " attempts");
    }

    @Test
    @DisplayName("drill compare: drill DB pipeline.builds에서 막힌 채 kill, 재실행은 새 실행 폴더를 끝까지 쓰고 옛 폴더는 미완료로 남음")
    void drillCompareRecoversWithNewRunDirectory() throws Exception {

        try (PostgresCluster cluster = MaintenanceSetup
                .migratedWithFixture(SyntheticFixture
                        .generate())) {
            cluster
                    .createDrill(DRILL);

            Path partial;

            try (RecoveryLanding landing = RecoveryLanding
                    .holdBuildsLock(
                            cluster,
                            DRILL
                    )) {
                CliProcess cli = CliProcess
                        .start(
                                cluster
                                        .drillEnv(DRILL),
                                "drill",
                                "compare",
                                "--mode=drill",
                                "--out=" + out
                        );
                Optional<Integer> blocked = landing
                        .awaitBlockedCli(
                                cluster,
                                PostgresCluster.DATABASE,
                                BLOCK_DEADLINE
                        );

                assertTrue(
                        blocked
                                .isPresent(),
                        cli::stderr
                );

                cli
                        .kill();
                RecoveryLanding
                        .terminateCliBackends(
                                cluster,
                                TERMINATE_DEADLINE
                        );
                partial = singleRunDirectory();
            }

            assertEquals(
                    List
                            .of(
                                    "collector.json",
                                    "scheduler.json"
                            ),
                    names(partial)
            );

            CliResult rerun = CliProcess
                    .run(
                            cluster
                                    .drillEnv(DRILL),
                            "drill",
                            "compare",
                            "--mode=drill",
                            "--out=" + out
                    );

            assertEquals(
                    0,
                    rerun
                            .exitCode(),
                    rerun::describe
            );

            Path complete = Path
                    .of(rerun
                            .json()
                            .get("runDir")
                            .asString());

            assertNotEquals(
                    partial
                            .toRealPath(),
                    complete
                            .toRealPath()
            );
            assertEquals(
                    List
                            .of(
                                    "collector.json",
                                    "pipeline.json",
                                    "result.json",
                                    "scheduler.json"
                            ),
                    names(complete)
            );
            assertEquals(
                    List
                            .of(
                                    "collector.json",
                                    "scheduler.json"
                            ),
                    names(partial)
            );
        }
    }

    // 이력 표 GRANT 착지, 기한은 migrate 한 번보다 넉넉히
    private static Optional<RecoveryLanding> holdHistory(PostgresCluster cluster) {

        try {
            return RecoveryLanding
                    .holdHistoryGrant(
                            cluster,
                            "collector",
                            Duration
                                    .ofSeconds(60)
                    );
        } catch (Exception exception) {
            throw new IllegalStateException(
                    "landing failed",
                    exception
            );
        }
    }

    // out 아래 유일한 실행 폴더
    private Path singleRunDirectory() throws Exception {

        try (Stream<Path> listing = Files
                .list(out)) {
            List<Path> directories = listing
                    .toList();
            assertEquals(
                    1,
                    directories
                            .size(),
                    directories::toString
            );

            return directories
                    .get(0);
        }
    }

    // 폴더 안 파일 이름, 정렬
    private static List<String> names(Path directory) throws Exception {

        try (Stream<Path> listing = Files
                .list(directory)) {
            return listing
                    .map(path -> path
                            .getFileName()
                            .toString())
                    .sorted()
                    .toList();
        }
    }
}
