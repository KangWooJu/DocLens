package io.github.kangwooju.doclens.maintenance.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.output.MigrateResult;

import io.github.kangwooju.doclens.maintenance.dto.MigrateReport;
import io.github.kangwooju.doclens.maintenance.exception.UsageException;
import io.github.kangwooju.doclens.maintenance.repository.HistoryRepository;

/**
 * 스키마마다 Flyway 적용, 버전 확인, 이력 표 REVOKE를 runbook 순서로 실행
 * 한 스키마의 REVOKE가 끝나야 다음 스키마 시작, 재실행은 남은 단계만 다시 함
 */
public final class MigrateService {

    // runbook 순서
    private static final List<String> SCHEMAS = List
            .of(
                    "collector",
                    "scheduler",
                    "pipeline"
            );

    // release 안 스키마별 migration 폴더
    private static final Map<String, String> FOLDERS = Map
            .of(
                    "collector",
                    "collector/db/migration",
                    "scheduler",
                    "scheduler-server/src/main/resources/db/migration",
                    "pipeline",
                    "pipeline/src/main/resources/db/migration"
            );

    private final DataSource dataSource;

    private final HistoryRepository historyRepository;

    /** migrate 역할 DataSource */
    public MigrateService(DataSource dataSource) {

        this.dataSource = dataSource;
        this.historyRepository = new HistoryRepository(dataSource);
    }

    /** release 폴더, 세 migration 폴더 중 하나라도 없으면 UsageException */
    public static Path release(String value) {

        Path release = Path
                .of(value)
                .toAbsolutePath();

        for (String folder : FOLDERS
                .values()) {
            if (!Files
                    .isDirectory(release
                            .resolve(folder))) {
                throw new UsageException("--release has no " + folder);
            }
        }

        return release;
    }

    /** 세 스키마 적용 결과, 적용 버전이 최고 해석 버전과 다르면 IllegalStateException */
    public MigrateReport migrate(Path release) throws SQLException {

        List<MigrateReport.SchemaResult> results = new ArrayList<>();

        for (String schema : SCHEMAS) {
            Flyway flyway = Flyway
                    .configure()
                    .dataSource(dataSource)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("filesystem:" + release
                            .resolve(FOLDERS
                                    .get(schema)))
                    .createSchemas(false)
                    .validateMigrationNaming(true)
                    .load();
            MigrateResult result = flyway
                    .migrate();
            MigrationInfoService info = flyway
                    .info();
            int version = version(info
                    .current());
            int target = Arrays
                    .stream(info
                            .all())
                    .mapToInt(MigrateService::version)
                    .max()
                    .orElse(0);

            if (version != target) {
                throw new IllegalStateException("migrate " + schema + ": want version " + target + ", got " + version);
            }

            historyRepository
                    .revoke(schema);
            results
                    .add(new MigrateReport.SchemaResult(
                            schema,
                            result.migrationsExecuted,
                            version
                    ));
        }

        return new MigrateReport(
                "migrate",
                results
        );
    }

    // 정수 버전, 없으면 0
    private static int version(MigrationInfo migration) {

        if (migration == null || migration
                .getVersion() == null) {
            return 0;
        }

        return Integer
                .parseInt(migration
                        .getVersion()
                        .getVersion());
    }
}
