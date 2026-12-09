package io.github.kangwooju.doclens.maintenance.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.maintenance.config.DrillSessions;
import io.github.kangwooju.doclens.maintenance.dto.DrillReport;
import io.github.kangwooju.doclens.maintenance.dto.LatestPublication;
import io.github.kangwooju.doclens.maintenance.dto.S3Report;
import io.github.kangwooju.doclens.maintenance.helper.RunDirectories;
import io.github.kangwooju.doclens.maintenance.dto.PackSequence;
import io.github.kangwooju.doclens.maintenance.dto.TableRows;
import io.github.kangwooju.doclens.maintenance.mapper.CatalogMapper;
import io.github.kangwooju.doclens.maintenance.store.PublicationStore;
import lombok.RequiredArgsConstructor;

/**
 * 복원 뒤 비교, drill은 운영 DB와 drill DB(R11), s3는 DB와 S3 발행 객체(R14)
 * 실행마다 새 폴더에 스키마별 파일을 쓰고 result.json을 마지막에 씀
 */
@Service
@RequiredArgsConstructor
public class DrillCompareService {

    // runbook 순서
    private static final List<String> SCHEMAS = List
            .of(
                    "collector",
                    "scheduler",
                    "pipeline"
            );

    private final CatalogMapper catalogMapper;

    private final DrillSessions drillSessions;

    private final PublicationStore publicationStore;

    private final RunDirectories runDirectories;

    /** 스키마마다 운영 먼저, drill 다음으로 표 행 수와 Flyway 버전, 끝으로 Pack별 발행 번호 비교 */
    public DrillReport drill(Path out) {

        Path runDir = runDirectories
                .create(out);

        try (DrillSessions.DrillSession session = drillSessions
                .open()) {
            CatalogMapper drill = session
                    .catalog();
            List<DrillReport.SchemaCompare> schemas = new ArrayList<>();
            List<DrillReport.Mismatch> mismatches = new ArrayList<>();

            for (String schema : SCHEMAS) {
                Map<String, Long> productionRows = rows(catalogMapper
                        .countRows(schema));
                Long productionVersion = catalogMapper
                        .flywayVersion(schema);
                Map<String, Long> drillRows = rows(drill
                        .countRows(schema));
                Long drillVersion = drill
                        .flywayVersion(schema);

                if (!Objects
                        .equals(
                                productionVersion,
                                drillVersion
                        )) {
                    mismatches
                            .add(new DrillReport.Mismatch(
                                    "flyway",
                                    schema,
                                    productionVersion,
                                    drillVersion
                            ));
                }

                List<DrillReport.TableCompare> tables = new ArrayList<>();

                for (String table : union(
                        productionRows
                                .keySet(),
                        drillRows
                                .keySet()
                )) {
                    Long production = productionRows
                            .get(table);
                    Long restored = drillRows
                            .get(table);
                    tables
                            .add(new DrillReport.TableCompare(
                                    table,
                                    production,
                                    restored
                            ));

                    if (!Objects
                            .equals(
                                    production,
                                    restored
                            )) {
                        mismatches
                                .add(new DrillReport.Mismatch(
                                        "rows",
                                        schema + "." + table,
                                        production,
                                        restored
                                ));
                    }
                }

                DrillReport.SchemaCompare entry = new DrillReport.SchemaCompare(
                        schema,
                        new DrillReport.Pair(
                                productionVersion,
                                drillVersion
                        ),
                        tables
                );
                schemas
                        .add(entry);
                runDirectories
                        .write(
                                runDir,
                                schema + ".json",
                                entry
                        );
            }

            Map<String, Long> productionLatest = sequences(catalogMapper
                    .latestSequences());
            Map<String, Long> drillLatest = sequences(drill
                    .latestSequences());
            List<DrillReport.PublicationCompare> publications = new ArrayList<>();

            for (String packId : union(
                    productionLatest
                            .keySet(),
                    drillLatest
                            .keySet()
            )) {
                Long production = productionLatest
                        .get(packId);
                Long restored = drillLatest
                        .get(packId);
                publications
                        .add(new DrillReport.PublicationCompare(
                                packId,
                                production,
                                restored
                        ));

                if (!Objects
                        .equals(
                                production,
                                restored
                        )) {
                    mismatches
                            .add(new DrillReport.Mismatch(
                                    "publication",
                                    packId,
                                    production,
                                    restored
                            ));
                }
            }

            DrillReport report = new DrillReport(
                    "drill compare",
                    "drill",
                    runDir
                            .toString(),
                    mismatches
                            .isEmpty(),
                    schemas,
                    publications,
                    mismatches
            );
            runDirectories
                    .write(
                            runDir,
                            "result.json",
                            report
                    );

            return report;
        }
    }

    /** 발행이 있는 Pack마다 DB 최고 번호부터 404가 날 때까지 S3 GET */
    public S3Report s3(Path out) {

        Path runDir = runDirectories
                .create(out);
        List<S3Report.PackProbe> packs = new ArrayList<>();

        for (LatestPublication latest : catalogMapper
                .findLatestPublications()) {
            Optional<String> s3BuildId = publicationStore
                    .buildId(
                            latest
                                    .packId(),
                            latest
                                    .sequence()
                    );
            Long s3 = null;

            if (s3BuildId
                    .isPresent()) {
                s3 = latest
                        .sequence();

                while (publicationStore
                        .buildId(
                                latest
                                        .packId(),
                                s3 + 1
                        )
                        .isPresent()) {
                    s3++;
                }
            }

            packs
                    .add(new S3Report.PackProbe(
                            latest
                                    .packId(),
                            latest
                                    .sequence(),
                            s3,
                            latest
                                    .buildId(),
                            s3BuildId
                                    .orElse(null),
                            s3 != null && s3 == latest
                                    .sequence() && latest
                                            .buildId()
                                            .equals(s3BuildId
                                                    .get())
                    ));
        }

        runDirectories
                .write(
                        runDir,
                        "s3.json",
                        packs
                );
        S3Report report = new S3Report(
                "drill compare",
                "s3",
                runDir
                        .toString(),
                packs
                        .stream()
                        .allMatch(S3Report.PackProbe::match),
                packs
        );
        runDirectories
                .write(
                        runDir,
                        "result.json",
                        report
                );

        return report;
    }

    // 두 이름 집합의 합, 바이트 순서
    private static Set<String> union(
            Set<String> left,
            Set<String> right
    ) {

        Set<String> names = new TreeSet<>(left);
        names
                .addAll(right);

        return names;
    }

    // 표 이름별 행 수, 질의 순서 유지
    private static Map<String, Long> rows(List<TableRows> tables) {

        Map<String, Long> counts = new LinkedHashMap<>();
        tables
                .forEach(table -> counts
                        .put(
                                table
                                        .tableName(),
                                table
                                        .rowCount()
                        ));

        return counts;
    }

    // Pack별 최고 발행 번호, null 유지
    private static Map<String, Long> sequences(List<PackSequence> packs) {

        Map<String, Long> latest = new LinkedHashMap<>();
        packs
                .forEach(pack -> latest
                        .put(
                                pack
                                        .packId(),
                                pack
                                        .latestSequence()
                        ));

        return latest;
    }
}
