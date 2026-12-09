package io.github.kangwooju.doclens.maintenance.config;

import javax.sql.DataSource;

import org.postgresql.ds.PGSimpleDataSource;

/**
 * pool 없는 PostgreSQL DataSource, 모든 연결에 application_name과 lock_timeout
 */
public final class DataSources {

    // 인스턴스 없음
    private DataSources() {
    }

    /** URL이 비어 있으면 IllegalStateException */
    public static DataSource create(
            String url,
            String user,
            String password
    ) {

        if (url
                .isBlank()) {
            throw new IllegalStateException("database URL is not set (DOCLENS_DB_URL or DOCLENS_DRILL_DB_URL)");
        }

        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource
                .setUrl(url);
        dataSource
                .setUser(user);
        dataSource
                .setPassword(password);
        dataSource
                .setApplicationName("doclens-maint");
        dataSource
                .setOptions("-c lock_timeout=30s");

        return dataSource;
    }
}
