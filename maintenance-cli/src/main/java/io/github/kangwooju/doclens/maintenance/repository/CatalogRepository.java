package io.github.kangwooju.doclens.maintenance.repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.maintenance.dto.LatestPublication;
import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;

/** drill compare 질의, 운영 DB와 drill DB 양쪽에 쓰므로 연결을 인자로 받음 */
@Repository
public class CatalogRepository {

    private static final String TABLES = SqlFiles
            .read("drill-tables");

    private static final String FLYWAY = SqlFiles
            .read("drill-flyway");

    private static final String PUBLICATIONS = SqlFiles
            .read("publications");

    private static final String LATEST = SqlFiles
            .read("latest-publications");

    /** 스키마 표별 행 수, 표 이름 순서 */
    public Map<String, Long> countRows(
            JdbcClient client,
            String schema
    ) {

        Map<String, Long> counts = new LinkedHashMap<>();
        client
                .sql(TABLES)
                .param(
                        "schema",
                        schema
                )
                .query((rows, number) -> counts
                        .put(
                                rows
                                        .getString("table_name"),
                                rows
                                        .getLong("row_count")
                        ))
                .list();

        return counts;
    }

    /** 스키마의 성공한 최고 Flyway 버전, 이력 행이 없으면 null */
    public Long flywayVersion(
            JdbcClient client,
            String schema
    ) {

        return client
                .sql(FLYWAY)
                .param(
                        "schema",
                        schema
                )
                .query((rows, number) -> rows
                        .getObject(
                                1,
                                Long.class
                        ))
                .list()
                .get(0);
    }

    /** Pack별 최고 발행 번호, 발행이 없으면 null */
    public Map<String, Long> latestSequences(JdbcClient client) {

        Map<String, Long> latest = new LinkedHashMap<>();
        client
                .sql(PUBLICATIONS)
                .query((rows, number) -> latest
                        .put(
                                rows
                                        .getString("pack_id"),
                                rows
                                        .getObject(
                                                "latest_sequence",
                                                Long.class
                                        )
                        ))
                .list();

        return latest;
    }

    /** 발행이 있는 Pack별 최고 발행 Build */
    public List<LatestPublication> findLatestPublications(JdbcClient client) {

        return client
                .sql(LATEST)
                .query((rows, number) -> new LatestPublication(
                        rows
                                .getString("pack_id"),
                        rows
                                .getLong("publication_sequence"),
                        rows
                                .getString("build_id")
                ))
                .list();
    }
}
