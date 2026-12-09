package io.github.kangwooju.doclens.maintenance.config;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.zaxxer.hikari.HikariDataSource;

/**
 * drill 모드에서만 여는 drill DB 연결, 운영 DB pool과 같은 사용자와 연결 속성
 */
@Component
public class DrillDataSources {

    private final HikariDataSource production;

    private final String drillUrl;

    /** 운영 pool과 DOCLENS_DRILL_DB_URL */
    public DrillDataSources(
            DataSource production,
            @Value("${DOCLENS_DRILL_DB_URL:}") String drillUrl
    ) {

        this.production = (HikariDataSource) production;
        this.drillUrl = drillUrl;
    }

    /** 새 drill pool, 호출한 쪽이 닫음, URL이 없으면 IllegalStateException */
    public HikariDataSource open() {

        if (drillUrl
                .isBlank()) {
            throw new IllegalStateException("DOCLENS_DRILL_DB_URL is required for --mode=drill");
        }

        HikariDataSource drill = new HikariDataSource();
        drill
                .setJdbcUrl(drillUrl);
        drill
                .setUsername(production
                        .getUsername());
        drill
                .setPassword(production
                        .getPassword());
        drill
                .setMaximumPoolSize(production
                        .getMaximumPoolSize());
        drill
                .setDataSourceProperties(production
                        .getDataSourceProperties());

        return drill;
    }
}
