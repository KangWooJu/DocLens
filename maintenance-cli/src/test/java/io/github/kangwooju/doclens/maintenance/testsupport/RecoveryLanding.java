package io.github.kangwooju.doclens.maintenance.testsupport;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Optional;

/**
 * 복구 측정 착지 harness, harness가 쥔 상태로 CLI를 멈추고 pg_blocking_pids로 확인
 * migrate는 K2 창(Flyway commit 뒤 REVOKE 전), drill compare는 drill DB pipeline.builds 읽기
 * 순서는 CLI kill, doclens-maint backend 종료와 사라짐 확인, harness 해제
 */
public final class RecoveryLanding implements AutoCloseable {

    /** CLI 연결의 application_name */
    public static final String APPLICATION_NAME = "doclens-maint";

    private static final long POLL_MILLIS = 5;

    private final Connection holder;

    private final int holderPid;

    // 잡은 harness 연결과 그 backend pid
    private RecoveryLanding(
            Connection holder,
            int holderPid
    ) {

        this.holder = holder;
        this.holderPid = holderPid;
    }

    /**
     * schema 이력 표가 생기자마자 커밋하지 않은 GRANT로 그 pg_class 행을 쥠, 기한 안에 표가 없으면 빈 값
     * Flyway 이력 INSERT는 행 DML이라 막히지 않고 CLI의 REVOKE만 막힘
     */
    public static Optional<RecoveryLanding> holdHistoryGrant(
            PostgresCluster cluster,
            String schema,
            Duration deadline
    ) throws SQLException {

        Connection connection = cluster
                .connect(PostgresCluster.DATABASE);
        long end = System
                .nanoTime() + deadline
                        .toNanos();

        try (PreparedStatement exists = connection
                .prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            exists
                    .setString(
                            1,
                            schema + ".flyway_schema_history"
                    );

            while (!present(exists)) {
                if (System
                        .nanoTime() > end) {
                    connection
                            .close();

                    return Optional
                            .empty();
                }

                pause();
            }
        }

        connection
                .setAutoCommit(false);

        try (Statement statement = connection
                .createStatement()) {
            statement
                    .execute("GRANT SELECT ON " + schema + ".flyway_schema_history TO " + PostgresCluster.OPS_RO);
        }

        return Optional
                .of(new RecoveryLanding(
                        connection,
                        backendPid(connection)
                ));
    }

    /** drill DB pipeline.builds에 ACCESS EXCLUSIVE, CLI 시작 전에 잡음 */
    public static RecoveryLanding holdBuildsLock(
            PostgresCluster cluster,
            String drillDatabase
    ) throws SQLException {

        Connection connection = cluster
                .connect(drillDatabase);
        connection
                .setAutoCommit(false);

        try (Statement statement = connection
                .createStatement()) {
            statement
                    .execute("LOCK TABLE pipeline.builds IN ACCESS EXCLUSIVE MODE");
        }

        return new RecoveryLanding(
                connection,
                backendPid(connection)
        );
    }

    /** harness backend pid */
    public int holderPid() {

        return holderPid;
    }

    /** harness backend에 막힌 doclens-maint backend pid, 기한 안에 없으면 빈 값 */
    public Optional<Integer> awaitBlockedCli(
            PostgresCluster cluster,
            String database,
            Duration deadline
    ) throws SQLException {

        long end = System
                .nanoTime() + deadline
                        .toNanos();

        try (Connection connection = cluster
                .connect(database);
                PreparedStatement statement = connection
                        .prepareStatement("""
                                SELECT pid
                                FROM pg_stat_activity
                                WHERE application_name = ?
                                  AND ? = ANY (pg_blocking_pids(pid))
                                ORDER BY pid
                                LIMIT 1
                                """)) {
            statement
                    .setString(
                            1,
                            APPLICATION_NAME
                    );
            statement
                    .setInt(
                            2,
                            holderPid
                    );

            while (System
                    .nanoTime() < end) {
                try (ResultSet rows = statement
                        .executeQuery()) {
                    if (rows
                            .next()) {
                        return Optional
                                .of(rows
                                        .getInt(1));
                    }
                }

                pause();
            }
        }

        return Optional
                .empty();
    }

    /** 모든 doclens-maint backend를 pg_terminate_backend(pid, 5000)로 끝내고 사라질 때까지 대기 */
    public static void terminateCliBackends(
            PostgresCluster cluster,
            Duration deadline
    ) throws SQLException {

        long end = System
                .nanoTime() + deadline
                        .toNanos();

        try (Connection connection = cluster
                .connect(PostgresCluster.DATABASE);
                PreparedStatement terminate = connection
                        .prepareStatement("SELECT pg_terminate_backend(pid, 5000) FROM pg_stat_activity WHERE application_name = ?");
                PreparedStatement remaining = connection
                        .prepareStatement("SELECT count(*) FROM pg_stat_activity WHERE application_name = ?")) {
            terminate
                    .setString(
                            1,
                            APPLICATION_NAME
                    );
            remaining
                    .setString(
                            1,
                            APPLICATION_NAME
                    );
            terminate
                    .executeQuery()
                    .close();

            while (true) {
                try (ResultSet rows = remaining
                        .executeQuery()) {
                    rows
                            .next();

                    if (rows
                            .getLong(1) == 0) {
                        return;
                    }
                }

                if (System
                        .nanoTime() > end) {
                    throw new IllegalStateException("doclens-maint backends still present after " + deadline);
                }

                pause();
            }
        }
    }

    /** harness 트랜잭션 rollback과 연결 종료 */
    @Override
    public void close() throws SQLException {

        try {
            holder
                    .rollback();
        } finally {
            holder
                    .close();
        }
    }

    // 존재 질의 결과
    private static boolean present(PreparedStatement exists) throws SQLException {

        try (ResultSet rows = exists
                .executeQuery()) {
            rows
                    .next();

            return rows
                    .getBoolean(1);
        }
    }

    // 연결의 backend pid
    private static int backendPid(Connection connection) throws SQLException {

        try (Statement statement = connection
                .createStatement();
                ResultSet rows = statement
                        .executeQuery("SELECT pg_backend_pid()")) {
            rows
                    .next();

            return rows
                    .getInt(1);
        }
    }

    // 짧은 polling 간격
    private static void pause() {

        try {
            Thread
                    .sleep(POLL_MILLIS);
        } catch (InterruptedException exception) {
            Thread
                    .currentThread()
                    .interrupt();
            throw new IllegalStateException(
                    "interrupted",
                    exception
            );
        }
    }
}
