package io.github.kangwooju.doclens.maintenance.repository;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;

/** Flyway 이력 표 권한 회수, 스키마 이름은 식별자라 bind 불가 */
public final class HistoryRepository {

    private static final String REVOKE = SqlFiles
            .read("revoke-history");

    private final DataSource dataSource;

    /** migrate 역할 DataSource */
    public HistoryRepository(DataSource dataSource) {

        this.dataSource = dataSource;
    }

    /** 고정 목록의 스키마 이력 표 쓰기 권한을 그 app 역할에서 회수 */
    public void revoke(String schema) throws SQLException {

        try (Connection connection = dataSource
                .getConnection();
                Statement statement = connection
                        .createStatement()) {
            statement
                    .execute(REVOKE
                            .replace(
                                    "{schema}",
                                    schema
                            ));
        }
    }
}
