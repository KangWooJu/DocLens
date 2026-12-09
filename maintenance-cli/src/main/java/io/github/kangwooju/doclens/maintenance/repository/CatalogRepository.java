package io.github.kangwooju.doclens.maintenance.repository;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.maintenance.dto.LatestPublication;
import jakarta.persistence.EntityManager;

/**
 * drill compare 질의, 운영과 drill 두 영속성 단위에 같은 이름 붙은 질의를 씀
 */
public final class CatalogRepository {

    private final EntityManager entityManager;

    /** 질의를 실행할 EntityManager */
    public CatalogRepository(EntityManager entityManager) {

        this.entityManager = entityManager;
    }

    /** 스키마 표별 행 수, 표 이름 순서 */
    public Map<String, Long> countRows(String schema) {

        Map<String, Long> counts = new LinkedHashMap<>();
        List<Object[]> rows = entityManager
                .createNamedQuery(
                        "Catalog.countRows",
                        Object[].class
                )
                .setParameter(
                        "schema",
                        schema
                )
                .getResultList();
        rows
                .forEach(row -> counts
                        .put(
                                (String) row[0],
                                ((Number) row[1])
                                        .longValue()
                        ));

        return counts;
    }

    /** 스키마의 성공한 최고 Flyway 버전, 이력 행이 없으면 null */
    public Long flywayVersion(String schema) {

        Object version = entityManager
                .createNamedQuery("Catalog.flywayVersion")
                .setParameter(
                        "schema",
                        schema
                )
                .getResultList()
                .get(0);

        return version == null ? null : ((Number) version)
                .longValue();
    }

    /** Pack별 최고 발행 번호, 발행이 없으면 null, Pack ID 순서 */
    public Map<String, Long> latestSequences() {

        Map<String, Long> latest = new LinkedHashMap<>();
        entityManager
                .createNamedQuery(
                        "Build.findPublications",
                        Object[].class
                )
                .getResultList()
                .stream()
                .sorted(Comparator
                        .comparing(row -> (String) row[0]))
                .forEach(row -> latest
                        .put(
                                (String) row[0],
                                (Long) row[1]
                        ));

        return latest;
    }

    /** 발행이 있는 Pack별 최고 발행 Build, Pack ID 순서 */
    public List<LatestPublication> findLatestPublications() {

        return entityManager
                .createNamedQuery(
                        "Build.findLatestPublications",
                        LatestPublication.class
                )
                .getResultList()
                .stream()
                .sorted(Comparator
                        .comparing(LatestPublication::packId))
                .toList();
    }
}
