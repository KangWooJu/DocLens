package io.github.kangwooju.doclens.maintenance.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.maintenance.dto.StatusReport;
import io.github.kangwooju.doclens.maintenance.repository.StatusRepository;
import lombok.RequiredArgsConstructor;

/**
 * 운영 보고, 창 안 Build를 page 단위로 읽고 page마다 단계 영수증을 붙임
 */
@Service
@RequiredArgsConstructor
public class StatusService {

    private final StatusRepository statusRepository;

    /** [asOf - days, asOf) 창의 보고 */
    public StatusReport status(
            Instant asOf,
            int days,
            int pageSize
    ) {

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
