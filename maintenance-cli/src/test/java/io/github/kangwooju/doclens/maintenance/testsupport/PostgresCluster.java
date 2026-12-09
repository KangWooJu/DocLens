package io.github.kangwooju.doclens.maintenance.testsupport;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * 실행마다 새로 띄우는 PostgreSQL 17 + pgvector 컨테이너
 * bootstrap.sql, ops-ro-grant.sql, ops-batch-grant.sql을 psql로 적용한 뒤 상태, 같은 컨테이너에서 bootstrap 재실행 불가
 */
public final class PostgresCluster implements AutoCloseable {

    /** compose.yaml postgres와 같은 이미지 */
    public static final String IMAGE = "pgvector/pgvector:0.8.7-pg17-trixie@sha256:89947206f52eac3a9df9b663df7e76987cbdc623be6576b3a524953d568700d7";

    /** bootstrap.sql이 만드는 운영 DB */
    public static final String DATABASE = "doclens";

    /** migrate 역할 */
    public static final String MIGRATOR = "doclens_migrator";

    /** 읽기 전용 운영 역할 */
    public static final String OPS_RO = "doclens_ops_ro";

    /** Spring Batch arm status 역할 */
    public static final String OPS_BATCH = "doclens_ops_batch";

    private static final String SUPERUSER = "postgres";

    private final PostgreSQLContainer container;

    private final String migratorPassword;

    private final String opsPassword;

    private final String batchPassword;

    // 시작한 컨테이너와 시험용 역할 암호
    private PostgresCluster(
            PostgreSQLContainer container,
            String migratorPassword,
            String opsPassword,
            String batchPassword
    ) {

        this.container = container;
        this.migratorPassword = migratorPassword;
        this.opsPassword = opsPassword;
        this.batchPassword = batchPassword;
    }

    /** 새 컨테이너 시작, bootstrap.sql, ops-ro-grant.sql, ops-batch-grant.sql 적용, 세 역할 시험 암호 설정 */
    public static PostgresCluster start() {

        PostgreSQLContainer container = new PostgreSQLContainer(DockerImageName
                .parse(IMAGE)
                .asCompatibleSubstituteFor("postgres"))
                .withUsername(SUPERUSER)
                .withDatabaseName(SUPERUSER);
        container
                .start();

        PostgresCluster cluster = new PostgresCluster(
                container,
                UUID
                        .randomUUID()
                        .toString(),
                UUID
                        .randomUUID()
                        .toString(),
                UUID
                        .randomUUID()
                        .toString()
        );
        cluster
                .psql(
                        SUPERUSER,
                        RepoFiles
                                .bootstrapSql()
                );
        cluster
                .psql(
                        DATABASE,
                        RepoFiles
                                .opsRoGrantSql()
                );
        cluster
                .psql(
                        DATABASE,
                        RepoFiles
                                .opsBatchGrantSql()
                );
        cluster
                .execute(
                        DATABASE,
                        "ALTER ROLE " + MIGRATOR + " PASSWORD '" + cluster.migratorPassword + "'",
                        "ALTER ROLE " + OPS_RO + " PASSWORD '" + cluster.opsPassword + "'",
                        "ALTER ROLE " + OPS_BATCH + " PASSWORD '" + cluster.batchPassword + "'"
                );

        return cluster;
    }

    /** DB 이름에 붙는 JDBC URL */
    public String jdbcUrl(String database) {

        return "jdbc:postgresql://" + container
                .getHost() + ":" + container
                        .getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + database;
    }

    /** superuser 연결, 시험 준비와 harness 전용 */
    public Connection connect(String database) {

        try {
            return DriverManager
                    .getConnection(
                            jdbcUrl(database),
                            SUPERUSER,
                            container
                                    .getPassword()
                    );
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "cannot connect to " + database,
                    exception
            );
        }
    }

    /** superuser로 문장을 차례로 autocommit 실행 */
    public void execute(
            String database,
            String... statements
    ) {

        try (Connection connection = connect(database);
                Statement statement = connection
                        .createStatement()) {
            for (String sql : statements) {
                statement
                        .execute(sql);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "statement failed",
                    exception
            );
        }
    }

    /** superuser로 한 값을 돌려주는 질의, harness 상태 확인용 */
    public String single(
            String database,
            String sql
    ) {

        try (Connection connection = connect(database);
                Statement statement = connection
                        .createStatement();
                ResultSet rows = statement
                        .executeQuery(sql)) {
            if (!rows
                    .next()) {
                throw new IllegalStateException("no row: " + sql);
            }

            return rows
                    .getString(1);
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "query failed: " + sql,
                    exception
            );
        }
    }

    /** schema Flyway 이력의 성공한 최고 버전, 이력이 없으면 0 */
    public int historyVersion(String schema) {

        return Integer
                .parseInt(single(
                        DATABASE,
                        "SELECT coalesce(max(version::int), 0) FROM " + schema + ".flyway_schema_history WHERE success AND version IS NOT NULL"
                ));
    }

    /** schema 이력 표 REVOKE 적용 여부, app 역할의 INSERT 권한이 없으면 참 */
    public boolean historyRevoked(String schema) {

        return single(
                DATABASE,
                "SELECT NOT has_table_privilege('" + schema + "_app', '" + schema + ".flyway_schema_history', 'INSERT')"
        )
                .equals("t");
    }

    /** schema 이력의 중복 버전 행 수 */
    public int duplicateHistoryRows(String schema) {

        return Integer
                .parseInt(single(
                        DATABASE,
                        "SELECT count(*) - count(DISTINCT version) FROM " + schema + ".flyway_schema_history WHERE version IS NOT NULL"
                ));
    }

    /** migrate 명령 환경 변수, doclens_migrator */
    public Map<String, String> migratorEnv() {

        return Map
                .of(
                        "DOCLENS_DB_URL",
                        jdbcUrl(DATABASE),
                        "DOCLENS_DB_USER",
                        MIGRATOR,
                        "DOCLENS_DB_PASSWORD",
                        migratorPassword
                );
    }

    /** 읽기 명령 환경 변수, doclens_ops_ro */
    public Map<String, String> opsEnv() {

        return Map
                .of(
                        "DOCLENS_DB_URL",
                        jdbcUrl(DATABASE),
                        "DOCLENS_DB_USER",
                        OPS_RO,
                        "DOCLENS_DB_PASSWORD",
                        opsPassword
                );
    }

    /** status 파일 모드 환경 변수, doclens_ops_batch */
    public Map<String, String> batchEnv() {

        return Map
                .of(
                        "DOCLENS_DB_URL",
                        jdbcUrl(DATABASE),
                        "DOCLENS_DB_USER",
                        OPS_BATCH,
                        "DOCLENS_DB_PASSWORD",
                        batchPassword
                );
    }

    /** drill 모드 환경 변수, 읽기 전용 역할로 운영 DB와 drill DB를 읽음 */
    public Map<String, String> drillEnv(String drillDatabase) {

        Map<String, String> env = new HashMap<>(opsEnv());
        env
                .put(
                        "DOCLENS_DRILL_DB_URL",
                        jdbcUrl(drillDatabase)
                );

        return env;
    }

    /** 운영 DB를 template으로 복사한 drill DB와 그 DB의 ops-ro-grant.sql 적용, doclens 연결이 없어야 함 */
    public void createDrill(String name) {

        execute(
                SUPERUSER,
                "CREATE DATABASE " + name + " TEMPLATE " + DATABASE
        );
        psql(
                name,
                RepoFiles
                        .opsRoGrantSql()
        );
    }

    /** 저장소 SQL 파일을 컨테이너에 복사해 psql -f 실행, 실패하면 IllegalStateException */
    public void psql(
            String database,
            Path file
    ) {

        String target = "/tmp/" + file
                .getFileName();
        container
                .copyFileToContainer(
                        MountableFile
                                .forHostPath(file),
                        target
                );

        try {
            ExecResult result = container
                    .execInContainer(
                            "psql",
                            "-X",
                            "-q",
                            "-v",
                            "ON_ERROR_STOP=1",
                            "-U",
                            SUPERUSER,
                            "-d",
                            database,
                            "-f",
                            target
                    );

            if (result
                    .getExitCode() != 0) {
                throw new IllegalStateException("psql " + file + " failed: " + result
                        .getStderr());
            }
        } catch (InterruptedException exception) {
            Thread
                    .currentThread()
                    .interrupt();
            throw new IllegalStateException(
                    "psql interrupted",
                    exception
            );
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "psql failed",
                    exception
            );
        }
    }

    /** 컨테이너 종료 */
    @Override
    public void close() {

        container
                .stop();
    }
}
