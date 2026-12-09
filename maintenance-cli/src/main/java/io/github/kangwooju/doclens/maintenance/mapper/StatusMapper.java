package io.github.kangwooju.doclens.maintenance.mapper;

import java.time.Instant;
import java.util.List;

import org.apache.ibatis.annotations.Mapper;

import io.github.kangwooju.doclens.maintenance.dto.BuildRow;
import io.github.kangwooju.doclens.maintenance.dto.RunRow;
import io.github.kangwooju.doclens.maintenance.dto.StageRow;
import io.github.kangwooju.doclens.maintenance.dto.StatusCount;
import io.github.kangwooju.doclens.maintenance.dto.StatusReport;

/**
 * status 질의, SQL은 같은 경로의 StatusMapper.xml, 창은 [from, to)
 */
@Mapper
public interface StatusMapper {

    /** 창 안 상태별 Build 수, 상태 이름 순서 */
    List<StatusCount> countBuildsByStatus(
            Instant from,
            Instant to
    );

    /** 창 안 Build 한 page */
    List<BuildRow> findBuilds(
            Instant from,
            Instant to,
            int limit,
            int offset
    );

    /** Build 목록의 단계 영수증, Build와 단계 이름 순서 */
    List<StageRow> findStages(List<String> buildIds);

    /** Pack별 최고 발행 번호와 발행 Build 수 */
    List<StatusReport.Publication> findPublications();

    /** 창 안 collector run 수 */
    long countRuns(
            Instant from,
            Instant to
    );

    /** 창 안 collector run 한 page */
    List<RunRow> findRuns(
            Instant from,
            Instant to,
            int limit,
            int offset
    );
}
