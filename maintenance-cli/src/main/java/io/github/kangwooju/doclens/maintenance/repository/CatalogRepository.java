package io.github.kangwooju.doclens.maintenance.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.maintenance.dto.LatestPublication;
import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;

/** drill compare 질의, 운영 DB와 drill DB에 각각 하나씩 만듦 */
public final class CatalogRepository {

    private static final String TABLES = SqlFiles
            .read("drill-tables");

    private static final String FLYWAY = SqlFiles
            .read("drill-flyway");

    private static final String PUBLICATIONS = SqlFiles
            .read("publications");

    private static final String LATEST = SqlFiles
            .read("latest-publications");

    private final Connection connection;

    /** 한 DB 연결 */
    public CatalogRepository(Connection connection) {

        this.connection = connection;
    }

    /** 스키마 표별 행 수, 표 이름 순서 */
    public Map<String, Long> countRows(String schema) throws SQLException {

        Map<String, Long> counts = new LinkedHashMap<>();

        try (PreparedStatement statement = connection
                .prepareStatement(TABLES)) {
            statement
                    .setString(
                            1,
                            schema
                    );

            try (ResultSet rows = statement
                    .executeQuery()) {
                while (rows
                        .next()) {
                    counts
                            .put(
                                    rows
                                            .getString("table_name"),
                                    rows
                                            .getLong("row_count")
                            );
                }
            }
        }

        return counts;
    }

    /** 스키마의 성공한 최고 Flyway 버전, 이력 행이 없으면 null */
    public Long flywayVersion(String schema) throws SQLException {

        try (PreparedStatement statement = connection
                .prepareStatement(FLYWAY)) {
            statement
                    .setString(
                            1,
                            schema
                    );

            try (ResultSet rows = statement
                    .executeQuery()) {
                rows
                        .next();

                return rows
                        .getObject(
                                1,
                                Long.class
                        );
            }
        }
    }

    /** Pack별 최고 발행 번호, 발행이 없으면 null */
    public Map<String, Long> latestSequences() throws SQLException {

        Map<String, Long> latest = new LinkedHashMap<>();

        try (PreparedStatement statement = connection
                .prepareStatement(PUBLICATIONS);
                ResultSet rows = statement
                        .executeQuery()) {
            while (rows
                    .next()) {
                latest
                        .put(
                                rows
                                        .getString("pack_id"),
                                rows
                                        .getObject(
                                                "latest_sequence",
                                                Long.class
                                        )
                        );
            }
        }

        return latest;
    }

    /** 발행이 있는 Pack별 최고 발행 Build */
    public List<LatestPublication> findLatestPublications() throws SQLException {

        List<LatestPublication> latest = new ArrayList<>();

        try (PreparedStatement statement = connection
                .prepareStatement(LATEST);
                ResultSet rows = statement
                        .executeQuery()) {
            while (rows
                    .next()) {
                latest
                        .add(new LatestPublication(
                                rows
                                        .getString("pack_id"),
                                rows
                                        .getLong("publication_sequence"),
                                rows
                                        .getString("build_id")
                        ));
            }
        }

        return latest;
    }
}
