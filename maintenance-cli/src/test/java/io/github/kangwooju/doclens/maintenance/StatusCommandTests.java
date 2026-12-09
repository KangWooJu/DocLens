package io.github.kangwooju.doclens.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.maintenance.testsupport.CliProcess;
import io.github.kangwooju.doclens.maintenance.testsupport.CliResult;
import io.github.kangwooju.doclens.maintenance.testsupport.MaintenanceSetup;
import io.github.kangwooju.doclens.maintenance.testsupport.PostgresCluster;
import io.github.kangwooju.doclens.maintenance.testsupport.SyntheticFixture;

@DisplayName("status 명령")
class StatusCommandTests {

    private static final SyntheticFixture FIXTURE = SyntheticFixture
            .generate();

    private static PostgresCluster cluster;

    // migrate와 fixture 적재까지 마친 클러스터
    @BeforeAll
    static void start() {

        cluster = MaintenanceSetup
                .migratedWithFixture(FIXTURE);
    }

    // 클러스터 종료
    @AfterAll
    static void stop() {

        cluster
                .close();
    }

    @Test
    @DisplayName("30일 창의 Build, 단계 영수증, 발행, collector run이 명세 계산과 같음")
    void reportsThirtyDayWindow() {

        assertStatus(
                SyntheticFixture.AS_OF,
                30,
                null
        );
    }

    @Test
    @DisplayName("전체 창은 page 크기 7과 10000에서 같은 출력, 5,000 Build와 2,000 run 전부")
    void pageSizeDoesNotChangeOutput() {

        CliResult small = assertStatus(
                SyntheticFixture.AS_OF,
                3650,
                7
        );
        assertStatus(
                SyntheticFixture.AS_OF,
                3650,
                10_000
        );

        assertEquals(
                SyntheticFixture.BUILDS,
                small
                        .json()
                        .get("builds")
                        .get("total")
                        .asInt()
        );
        assertEquals(
                SyntheticFixture.COLLECTOR_RUNS,
                small
                        .json()
                        .get("collectorRuns")
                        .get("total")
                        .asInt()
        );
    }

    @Test
    @DisplayName("창 끝 시각의 행은 빠지고 창 시작 시각의 행은 들어감")
    void windowIsHalfOpen() {

        Instant endEdge = FIXTURE
                .builds()
                .get(100)
                .createdAt();
        Instant startEdge = FIXTURE
                .builds()
                .get(200)
                .createdAt()
                .plusSeconds(86_400);

        assertStatus(
                endEdge,
                1,
                null
        );
        assertStatus(
                startEdge,
                1,
                null
        );
    }

    // 실행 결과가 기대 JSON과 같은지 확인, page 크기가 null이면 기본값
    private static CliResult assertStatus(
            Instant asOf,
            int days,
            Integer pageSize
    ) {

        CliResult result = pageSize == null ? CliProcess
                .run(
                        cluster
                                .opsEnv(),
                        "status",
                        "--as-of=" + asOf,
                        "--days=" + days
                ) : CliProcess
                        .run(
                                cluster
                                        .opsEnv(),
                                "status",
                                "--as-of=" + asOf,
                                "--days=" + days,
                                "--page-size=" + pageSize
                        );

        assertEquals(
                0,
                result
                        .exitCode(),
                result::describe
        );
        assertTrue(
                result
                        .stderr()
                        .contains(CliProcess.READY_MARK + "status"),
                result::describe
        );
        assertEquals(
                FIXTURE
                        .expectedStatus(
                                asOf,
                                days
                        ),
                result
                        .json()
        );

        return result;
    }
}
