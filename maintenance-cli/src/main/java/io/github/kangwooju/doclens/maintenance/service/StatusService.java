package io.github.kangwooju.doclens.maintenance.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.maintenance.dto.BuildRow;
import io.github.kangwooju.doclens.maintenance.dto.RunRow;
import io.github.kangwooju.doclens.maintenance.dto.StageRow;
import io.github.kangwooju.doclens.maintenance.dto.StatusReport;
import io.github.kangwooju.doclens.maintenance.mapper.StatusMapper;
import lombok.RequiredArgsConstructor;

/**
 * 운영 보고, 창 안 Build를 page 단위로 읽고 page마다 단계 영수증을 붙임
 */
@Service
@RequiredArgsConstructor
public class StatusService {

    private final StatusMapper statusMapper;

    /** [asOf - days, asOf) 창의 보고 */
    public StatusReport status(
            Instant asOf,
            int days,
            int pageSize
    ) {

        Instant from = asOf
                .minus(Duration
                        .ofDays(days));
        Map<String, Long> byStatus = new LinkedHashMap<>();
        statusMapper
                .countBuildsByStatus(
                        from,
                        asOf
                )
                .forEach(count -> byStatus
                        .put(
                                count
                                        .status(),
                                count
                                        .builds()
                        ));
        List<StatusReport.BuildItem> builds = new ArrayList<>();
        List<BuildRow> page;

        do {
            page = statusMapper
                    .findBuilds(
                            from,
                            asOf,
                            pageSize,
                            builds
                                    .size()
                    );
            Map<String, List<StatusReport.StageItem>> stages = stages(page);
            page
                    .forEach(build -> builds
                            .add(new StatusReport.BuildItem(
                                    build
                                            .buildId(),
                                    build
                                            .packId(),
                                    build
                                            .status(),
                                    text(build
                                            .createdAt()),
                                    build
                                            .publicationSequence(),
                                    text(build
                                            .publishedAt()),
                                    stages
                                            .getOrDefault(
                                                    build
                                                            .buildId(),
                                                    List
                                                            .of()
                                            )
                            )));
        } while (page
                .size() == pageSize);

        List<StatusReport.RunItem> runs = new ArrayList<>();
        List<RunRow> runPage;

        do {
            runPage = statusMapper
                    .findRuns(
                            from,
                            asOf,
                            pageSize,
                            runs
                                    .size()
                    );
            runPage
                    .forEach(run -> runs
                            .add(new StatusReport.RunItem(
                                    run
                                            .runId(),
                                    run
                                            .jobId(),
                                    run
                                            .jobState(),
                                    run
                                            .discoveryState(),
                                    text(run
                                            .startedAt()),
                                    run
                                            .readinessSequence(),
                                    run
                                            .schedulerState()
                            )));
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
                statusMapper
                        .findPublications(),
                new StatusReport.Runs(
                        statusMapper
                                .countRuns(
                                        from,
                                        asOf
                                ),
                        runs
                )
        );
    }

    // page Build들의 단계 영수증, Build ID별
    private Map<String, List<StatusReport.StageItem>> stages(List<BuildRow> page) {

        Map<String, List<StatusReport.StageItem>> stages = new LinkedHashMap<>();

        if (page
                .isEmpty()) {
            return stages;
        }

        for (StageRow row : statusMapper
                .findStages(page
                        .stream()
                        .map(BuildRow::buildId)
                        .toList())) {
            stages
                    .computeIfAbsent(
                            row
                                    .buildId(),
                            key -> new ArrayList<>()
                    )
                    .add(new StatusReport.StageItem(
                            row
                                    .stage(),
                            row
                                    .itemCount()
                    ));
        }

        return stages;
    }

    // ISO-8601 instant 문자열, null 유지
    private static String text(Instant instant) {

        return instant == null ? null : instant
                .toString();
    }
}
