package io.github.kangwooju.doclens.maintenance.config;

import javax.sql.DataSource;

import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.zaxxer.hikari.HikariDataSource;

import io.github.kangwooju.doclens.maintenance.mapper.CatalogMapper;

/**
 * drill 모드에서만 여는 drill DB MyBatis 세션, 운영 pool과 같은 사용자와 연결 속성, 운영 세션과 같은 매핑 설정
 */
@Component
public class DrillSessions {

    private final HikariDataSource production;

    private final Configuration productionConfiguration;

    private final String drillUrl;

    /** 운영 pool, 운영 MyBatis 설정, DOCLENS_DRILL_DB_URL */
    public DrillSessions(
            DataSource production,
            SqlSessionFactory productionSessions,
            @Value("${DOCLENS_DRILL_DB_URL:}") String drillUrl
    ) {

        this.production = (HikariDataSource) production;
        this.productionConfiguration = productionSessions
                .getConfiguration();
        this.drillUrl = drillUrl;
    }

    /** drill pool과 autocommit 세션, 닫으면 둘 다 닫힘, URL이 없으면 IllegalStateException */
    public DrillSession open() {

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

        Configuration configuration = new Configuration(new Environment(
                "drill",
                new JdbcTransactionFactory(),
                drill
        ));
        configuration
                .setMapUnderscoreToCamelCase(productionConfiguration
                        .isMapUnderscoreToCamelCase());
        configuration
                .setArgNameBasedConstructorAutoMapping(productionConfiguration
                        .isArgNameBasedConstructorAutoMapping());
        configuration
                .addMapper(CatalogMapper.class);

        return new DrillSession(
                drill,
                new SqlSessionFactoryBuilder()
                        .build(configuration)
                        .openSession(true)
        );
    }

    /** drill pool과 세션 한 쌍 */
    public record DrillSession(
            HikariDataSource dataSource,
            SqlSession session
    ) implements AutoCloseable {

        /** drill DB CatalogMapper */
        public CatalogMapper catalog() {

            return session
                    .getMapper(CatalogMapper.class);
        }

        /** 세션과 pool 닫기 */
        @Override
        public void close() {

            session
                    .close();
            dataSource
                    .close();
        }
    }
}
