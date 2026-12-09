package io.github.kangwooju.doclens.maintenance.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;
import lombok.RequiredArgsConstructor;

/** Flyway 이력 표 권한 회수, 스키마 이름은 식별자라 bind 불가 */
@Repository
@RequiredArgsConstructor
public class HistoryRepository {

    private static final String REVOKE = SqlFiles
            .read("revoke-history");

    private final JdbcClient jdbcClient;

    /** 고정 목록의 스키마 이력 표 쓰기 권한을 그 app 역할에서 회수 */
    public void revoke(String schema) {

        jdbcClient
                .sql(REVOKE
                        .replace(
                                "{schema}",
                                schema
                        ))
                .update();
    }
}
