package io.github.kangwooju.doclens.maintenance.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.output.MigrateResult;
import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.maintenance.dto.MigrateReport;
import io.github.kangwooju.doclens.maintenance.exception.UsageException;
import io.github.kangwooju.doclens.maintenance.repository.HistoryRepository;
import lombok.RequiredArgsConstructor;

/**
 * 스키마마다 Flyway 적용, 버전 확인, 이력 표 REVOKE를 runbook 순서로 실행
 * 한 스키마의 REVOKE가 끝나야 다음 스키마 시작, 재실행은 남은 단계만 다시 함
 * 마지막 batch 스키마는 jar 안 Batch JobRepository migration, app 역할이 없어 REVOKE 없음
 */
@Service
@RequiredArgsConstructor
public class MigrateService {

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

    // Spring Batch JobRepository 스키마와 jar 안 위치
    private static final String BATCH = "batch";

    private static final String BATCH_LOCATION = "classpath:db/batch-migration";

    private final DataSource dataSource;

    private final HistoryRepository historyRepository;

    /** release 폴더, 세 migration 폴더 중 하나라도 없으면 UsageException */
    public Path release(String value) {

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

    /** 네 스키마 적용 결과, 적용 버전이 최고 해석 버전과 다르면 IllegalStateException */
    public MigrateReport migrate(Path release) {

        List<MigrateReport.SchemaResult> results = new ArrayList<>();

        for (String schema : SCHEMAS) {
            results
                    .add(apply(
                            schema,
                            "filesystem:" + release
                                    .resolve(FOLDERS
                                            .get(schema))
                    ));
            historyRepository
                    .revoke(schema);
        }

        results
                .add(apply(
                        BATCH,
                        BATCH_LOCATION
                ));

        return new MigrateReport(
                "migrate",
                results
        );
    }

    // 스키마 하나의 Flyway 적용과 최고 버전 확인
    private MigrateReport.SchemaResult apply(
            String schema,
            String location
    ) {

        Flyway flyway = Flyway
                .configure()
                .dataSource(dataSource)
                .schemas(schema)
                .defaultSchema(schema)
                .locations(location)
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

        return new MigrateReport.SchemaResult(
                schema,
                result.migrationsExecuted,
                version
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
