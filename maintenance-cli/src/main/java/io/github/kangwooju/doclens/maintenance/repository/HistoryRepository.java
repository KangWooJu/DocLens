package io.github.kangwooju.doclens.maintenance.repository;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Flyway 이력 표 권한 회수, 스키마 이름은 식별자라 문자열 치환
 */
@Repository
public class HistoryRepository {

    private static final String REVOKE = SqlFiles
            .read("revoke-history");

    @PersistenceContext
    private EntityManager entityManager;

    /** 고정 목록의 스키마 이력 표 쓰기 권한을 그 app 역할에서 회수 */
    @Transactional
    public void revoke(String schema) {

        entityManager
                .createNativeQuery(REVOKE
                        .replace(
                                "{schema}",
                                schema
                        ))
                .executeUpdate();
    }
}
