package io.github.kangwooju.doclens.maintenance.config;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jpa.EntityManagerFactoryBuilder;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.stereotype.Component;

import com.zaxxer.hikari.HikariDataSource;

import jakarta.persistence.EntityManager;

/**
 * drill 모드에서만 여는 drill DB 영속성 단위, 운영과 같은 엔티티, 매핑 파일, JPA 속성, 연결 사용자
 */
@Component
public class DrillEntityManagers {

    private final HikariDataSource production;

    private final EntityManagerFactoryBuilder builder;

    private final PersistenceManagedTypes managedTypes;

    private final String drillUrl;

    /** 운영 pool, Boot의 EntityManagerFactoryBuilder, 스캔한 엔티티, DOCLENS_DRILL_DB_URL */
    public DrillEntityManagers(
            DataSource production,
            EntityManagerFactoryBuilder builder,
            PersistenceManagedTypes managedTypes,
            @Value("${DOCLENS_DRILL_DB_URL:}") String drillUrl
    ) {

        this.production = (HikariDataSource) production;
        this.builder = builder;
        this.managedTypes = managedTypes;
        this.drillUrl = drillUrl;
    }

    /** drill pool, 영속성 단위, EntityManager 묶음, URL이 없으면 IllegalStateException */
    public DrillUnit open() {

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

        LocalContainerEntityManagerFactoryBean factory = builder
                .dataSource(drill)
                .managedTypes(managedTypes)
                .mappingResources("META-INF/orm.xml")
                .persistenceUnit("drill")
                .build();
        factory
                .afterPropertiesSet();

        return new DrillUnit(
                drill,
                factory,
                factory
                        .getNativeEntityManagerFactory()
                        .createEntityManager()
        );
    }

    /** drill pool, 영속성 단위, EntityManager 하나 */
    public record DrillUnit(
            HikariDataSource dataSource,
            LocalContainerEntityManagerFactoryBean factory,
            EntityManager entityManager
    ) implements AutoCloseable {

        /** EntityManager, 영속성 단위, pool 순서로 닫기 */
        @Override
        public void close() {

            entityManager
                    .close();
            factory
                    .destroy();
            dataSource
                    .close();
        }
    }
}
