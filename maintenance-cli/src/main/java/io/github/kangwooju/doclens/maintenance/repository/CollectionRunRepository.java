package io.github.kangwooju.doclens.maintenance.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

import io.github.kangwooju.doclens.maintenance.entity.CollectionRun;

/**
 * collector run 조회, 이름 붙은 질의는 META-INF/orm.xml의 CollectionRun.메서드
 */
public interface CollectionRunRepository extends Repository<CollectionRun, UUID> {

    /** 창 안 collector run 수 */
    long countByStartedAtGreaterThanEqualAndStartedAtLessThan(
            Instant from,
            Instant to
    );

    /** 창 안 collector run 한 page와 job 상태, 그 job을 보낸 scheduler run 상태 */
    List<RunView> findRuns(
            Instant from,
            Instant to,
            Pageable pageable
    );

    /**
     * collector run 한 줄
     */
    interface RunView {

        /** run ID */
        UUID getRunId();

        /** job ID */
        UUID getJobId();

        /** job 상태 */
        String getJobState();

        /** 발견 단계 상태 */
        String getDiscoveryState();

        /** 시작 시각 */
        Instant getStartedAt();

        /** readiness 번호, 없으면 null */
        Long getReadinessSequence();

        /** scheduler run 상태, 없으면 null */
        String getSchedulerState();
    }
}
