package io.github.kangwooju.doclens.maintenance.testsupport;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 읽기 명령 시험의 공통 준비, 새 클러스터에 CLI migrate 후 합성 fixture 적재
 */
public final class MaintenanceSetup {

    // 인스턴스 없음
    private MaintenanceSetup() {
    }

    /** CLI migrate가 0으로 끝나지 않으면 IllegalStateException */
    public static void migrate(PostgresCluster cluster) {

        CliResult result = CliProcess
                .run(
                        cluster
                                .migratorEnv(),
                        "migrate",
                        "--release=" + RepoFiles
                                .root()
                );

        if (result
                .exitCode() != 0) {
            throw new IllegalStateException("migrate failed: " + result
                    .describe());
        }
    }

    /** 새 클러스터, migrate, fixture 적재까지 마친 상태 */
    public static PostgresCluster migratedWithFixture(SyntheticFixture fixture) {

        PostgresCluster cluster = PostgresCluster
                .start();
        migrate(cluster);

        try (Connection connection = cluster
                .connect(PostgresCluster.DATABASE)) {
            fixture
                    .load(connection);
        } catch (SQLException exception) {
            cluster
                    .close();
            throw new IllegalStateException(
                    "fixture load failed",
                    exception
            );
        }

        return cluster;
    }
}
