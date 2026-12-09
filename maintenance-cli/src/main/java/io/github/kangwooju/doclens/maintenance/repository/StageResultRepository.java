package io.github.kangwooju.doclens.maintenance.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.repository.Repository;

import io.github.kangwooju.doclens.maintenance.entity.StageResult;

/**
 * 단계 영수증 조회
 */
public interface StageResultRepository extends Repository<StageResult, StageResult.Key> {

    /** Build 목록의 단계 영수증, 순서 없음 */
    List<StageResult> findByBuildIdIn(Collection<UUID> buildIds);
}
