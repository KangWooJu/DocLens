package io.github.kangwooju.doclens.maintenance.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.maintenance.dto.StatusReport;
import io.github.kangwooju.doclens.maintenance.entity.Build;
import io.github.kangwooju.doclens.maintenance.entity.StageResult;
import io.github.kangwooju.doclens.maintenance.repository.BuildRepository;
import io.github.kangwooju.doclens.maintenance.repository.CollectionRunRepository;
import io.github.kangwooju.doclens.maintenance.repository.StageResultRepository;
import lombok.RequiredArgsConstructor;

/**
 * 운영 보고, 창 안 Build를 page 단위로 읽고 page마다 단계 영수증을 붙임
 */
@Service
@RequiredArgsConstructor
public class StatusService {

    private static final Sort NEWEST_FIRST = Sort
            .by(
                    Sort.Order
                            .desc("createdAt"),
                    Sort.Order
                            .asc("buildId")
            );

    private final BuildRepository buildRepository;

    private final StageResultRepository stageResultRepository;

    private final CollectionRunRepository collectionRunRepository;

    /** [asOf - days, asOf) 창의 보고 */
    public StatusReport status(
            Instant asOf,
            int days,
            int pageSize
    ) {

        Instant from = asOf
                .minus(Duration
                        .ofDays(days));
        Map<String, Long> byStatus = new TreeMap<>();
        buildRepository
                .findStatusCounts(
                        from,
                        asOf
                )
                .forEach(count -> byStatus
                        .put(
                                count
                                        .getStatus(),
                                count
                                        .getBuilds()
                        ));
        List<StatusReport.BuildItem> builds = new ArrayList<>();
        List<Build> page;

        do {
            page = buildRepository
                    .findByCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                            from,
                            asOf,
                            PageRequest
                                    .of(
                                            builds
                                                    .size() / pageSize,
                                            pageSize,
                                            NEWEST_FIRST
                                    )
                    );
            Map<UUID, List<StatusReport.StageItem>> stages = stages(page);
            page
                    .forEach(build -> builds
                            .add(new StatusReport.BuildItem(
                                    build
                                            .getBuildId()
                                            .toString(),
                                    build
                                            .getPackId(),
                                    build
                                            .getStatus(),
                                    text(build
                                            .getCreatedAt()),
                                    build
                                            .getPublicationSequence(),
                                    text(build
                                            .getPublishedAt()),
                                    stages
                                            .getOrDefault(
                                                    build
                                                            .getBuildId(),
                                                    List
                                                            .of()
                                            )
                            )));
        } while (page
                .size() == pageSize);

        List<StatusReport.RunItem> runs = new ArrayList<>();
        List<CollectionRunRepository.RunView> runPage;

        do {
            runPage = collectionRunRepository
                    .findRuns(
                            from,
                            asOf,
                            PageRequest
                                    .of(
                                            runs
                                                    .size() / pageSize,
                                            pageSize
                                    )
                    );
            runPage
                    .forEach(run -> runs
                            .add(new StatusReport.RunItem(
                                    run
                                            .getRunId()
                                            .toString(),
                                    run
                                            .getJobId()
                                            .toString(),
                                    run
                                            .getJobState(),
                                    run
                                            .getDiscoveryState(),
                                    text(run
                                            .getStartedAt()),
                                    run
                                            .getReadinessSequence(),
                                    run
                                            .getSchedulerState()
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
                buildRepository
                        .findPublications()
                        .stream()
                        .sorted(Comparator
                                .comparing(BuildRepository.PackPublications::getPackId))
                        .map(pack -> new StatusReport.Publication(
                                pack
                                        .getPackId(),
                                pack
                                        .getLatestSequence(),
                                pack
                                        .getPublishedCount()
                        ))
                        .toList(),
                new StatusReport.Runs(
                        collectionRunRepository
                                .countByStartedAtGreaterThanEqualAndStartedAtLessThan(
                                        from,
                                        asOf
                                ),
                        runs
                )
        );
    }

    // page Build들의 단계 영수증, Build ID별 단계 이름 순서
    private Map<UUID, List<StatusReport.StageItem>> stages(List<Build> page) {

        Map<UUID, List<StatusReport.StageItem>> stages = new LinkedHashMap<>();

        if (page
                .isEmpty()) {
            return stages;
        }

        stageResultRepository
                .findByBuildIdIn(page
                        .stream()
                        .map(Build::getBuildId)
                        .toList())
                .stream()
                .sorted(Comparator
                        .comparing(StageResult::getStage))
                .forEach(result -> stages
                        .computeIfAbsent(
                                result
                                        .getBuildId(),
                                key -> new ArrayList<>()
                        )
                        .add(new StatusReport.StageItem(
                                result
                                        .getStage(),
                                result
                                        .getItemCount()
                        )));

        return stages;
    }

    // ISO-8601 instant 문자열, null 유지
    private static String text(Instant instant) {

        return instant == null ? null : instant
                .toString();
    }
}
