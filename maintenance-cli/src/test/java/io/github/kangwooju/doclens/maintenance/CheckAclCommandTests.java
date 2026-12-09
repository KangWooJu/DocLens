package io.github.kangwooju.doclens.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.maintenance.testsupport.CliProcess;
import io.github.kangwooju.doclens.maintenance.testsupport.CliResult;
import io.github.kangwooju.doclens.maintenance.testsupport.MaintenanceSetup;
import io.github.kangwooju.doclens.maintenance.testsupport.PostgresCluster;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("check acl 명령")
class CheckAclCommandTests {

    private static final int ROLES = 5;

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private static PostgresCluster cluster;

    // bootstrap, ops-ro-grant, migrate까지 마친 클러스터
    @BeforeAll
    static void start() {

        cluster = PostgresCluster
                .start();
        MaintenanceSetup
                .migrate(cluster);
    }

    // 클러스터 종료
    @AfterAll
    static void stop() {

        cluster
                .close();
    }

    @Test
    @DisplayName("배포 순서대로 만든 권한은 기대 행렬과 같고 종료 0, 검사 수는 역할마다 DB 3, 스키마 8, 표 5, 시퀀스 3")
    void deployedPrivilegesMatch() {

        CliResult result = checkAcl();

        assertEquals(
                0,
                result
                        .exitCode(),
                result::describe
        );
        assertTrue(
                result
                        .stderr()
                        .contains(CliProcess.READY_MARK + "check acl"),
                result::describe
        );

        int tables = Integer
                .parseInt(cluster
                        .single(
                                PostgresCluster.DATABASE,
                                "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                                        + "WHERE n.nspname IN ('collector', 'scheduler', 'pipeline') AND c.relkind IN ('r', 'p')"
                        ));
        int sequences = Integer
                .parseInt(cluster
                        .single(
                                PostgresCluster.DATABASE,
                                "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                                        + "WHERE n.nspname IN ('collector', 'scheduler', 'pipeline') AND c.relkind = 'S'"
                        ));

        assertEquals(
                JSON
                        .readTree("""
                                {"command": "check acl", "match": true, "checked": %d, "mismatches": []}
                                """
                                .formatted(ROLES * (3 + 8 + 5 * tables + 3 * sequences))),
                result
                        .json()
        );
    }

    @Test
    @DisplayName("이력 표 쓰기 권한이 돌아오거나 읽기 역할에 CREATE가 생기면 종료 1, 그 두 칸만 역할 순서로 보고")
    void driftIsReported() {

        cluster
                .execute(
                        PostgresCluster.DATABASE,
                        "GRANT INSERT ON collector.flyway_schema_history TO collector_app",
                        "GRANT CREATE ON SCHEMA pipeline TO doclens_ops_ro"
                );

        try {
            CliResult result = checkAcl();

            assertEquals(
                    1,
                    result
                            .exitCode(),
                    result::describe
            );
            assertEquals(
                    JSON
                            .readTree("""
                                    [{"role": "collector_app", "objectType": "table", "object": "collector.flyway_schema_history",
                                      "privilege": "INSERT", "expected": false, "actual": true},
                                     {"role": "doclens_ops_ro", "objectType": "schema", "object": "pipeline",
                                      "privilege": "CREATE", "expected": false, "actual": true}]
                                    """),
                    result
                            .json()
                            .get("mismatches")
            );
        } finally {
            cluster
                    .execute(
                            PostgresCluster.DATABASE,
                            "REVOKE INSERT ON collector.flyway_schema_history FROM collector_app",
                            "REVOKE CREATE ON SCHEMA pipeline FROM doclens_ops_ro"
                    );
        }
    }

    // 읽기 전용 역할로 check acl 실행
    private static CliResult checkAcl() {

        return CliProcess
                .run(
                        cluster
                                .opsEnv(),
                        "check",
                        "acl"
                );
    }
}
