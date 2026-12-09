package io.github.kangwooju.doclens.maintenance.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

import io.github.kangwooju.doclens.maintenance.dto.LatestPublication;
import io.github.kangwooju.doclens.maintenance.entity.Build;

/**
 * Build 조회, 이름 붙은 질의는 META-INF/orm.xml의 Build.메서드
 */
public interface BuildRepository extends Repository<Build, UUID> {

    /** 창 안 Build 한 page, 정렬은 pageable */
    List<Build> findByCreatedAtGreaterThanEqualAndCreatedAtLessThan(
            Instant from,
            Instant to,
            Pageable pageable
    );

    /** 창 안 상태별 Build 수 */
    List<StatusCount> findStatusCounts(
            Instant from,
            Instant to
    );

    /** Pack별 최고 발행 번호와 발행 Build 수, 전체 Build 기준 */
    List<PackPublications> findPublications();

    /** 발행이 있는 Pack별 최고 발행 Build */
    List<LatestPublication> findLatestPublications();

    /**
     * 상태 하나의 Build 수
     */
    interface StatusCount {

        /** 상태 이름 */
        String getStatus();

        /** Build 수 */
        long getBuilds();
    }

    /**
     * Pack 하나의 발행 요약
     */
    interface PackPublications {

        /** Pack ID */
        String getPackId();

        /** 최고 발행 번호, 발행이 없으면 null */
        Long getLatestSequence();

        /** 발행 번호가 있는 Build 수 */
        long getPublishedCount();
    }
}
