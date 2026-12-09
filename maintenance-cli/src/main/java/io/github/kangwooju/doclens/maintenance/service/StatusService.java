package io.github.kangwooju.doclens.maintenance.service;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.maintenance.dto.StatusReport;
import io.github.kangwooju.doclens.maintenance.repository.StatusRepository;

/**
 * 운영 보고, 창 안 Build를 page 단위로 읽고 page마다 단계 영수증을 붙임
 */
public final class StatusService {

    private final StatusRepository statusRepository;

    /** 명령 연결 위 저장소 */
    public StatusService(StatusRepository statusRepository) {

        this.statusRepository = statusRepository;
    }

    /** [asOf - days, asOf) 창의 보고 */
    public StatusReport status(
            Instant asOf,
            int days,
            int pageSize
    ) throws SQLException {

        Instant from = asOf
                .minus(Duration
                        .ofDays(days));
        Map<String, Long> byStatus = statusRepository
                .countBuildsByStatus(
                        from,
                        asOf
                );
        List<StatusReport.BuildItem> builds = new ArrayList<>();
        List<StatusReport.BuildItem> page;

        do {
            page = statusRepository
                    .findBuilds(
                            from,
                            asOf,
                            pageSize,
                            builds
                                    .size()
                    );
            Map<String, List<StatusReport.StageItem>> stages = statusRepository
                    .findStages(page
                            .stream()
                            .map(StatusReport.BuildItem::buildId)
                            .toList());
            page
                    .forEach(build -> builds
                            .add(build
                                    .withStages(stages
                                            .getOrDefault(
                                                    build
                                                            .buildId(),
                                                    List
                                                            .of()
                                            ))));
        } while (page
                .size() == pageSize);

        List<StatusReport.RunItem> runs = new ArrayList<>();
        List<StatusReport.RunItem> runPage;

        do {
            runPage = statusRepository
                    .findRuns(
                            from,
                            asOf,
                            pageSize,
                            runs
                                    .size()
                    );
            runs
                    .addAll(runPage);
        } while (runPage
                .size() == pageSize);

        return new StatusReport(
                "status",
                asOf
                        .toString(),
                days,
                new StatusReport.Builds(
                        byStatus
                                .values()
                                .stream()
                                .mapToLong(Long::longValue)
                                .sum(),
                        byStatus,
                        builds
                ),
                statusRepository
                        .findPublications(),
                new StatusReport.Runs(
                        statusRepository
                                .countRuns(
                                        from,
                                        asOf
                                ),
                        runs
                )
        );
    }
}
