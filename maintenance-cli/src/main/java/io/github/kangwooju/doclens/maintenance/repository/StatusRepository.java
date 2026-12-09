package io.github.kangwooju.doclens.maintenance.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.maintenance.dto.StatusReport;
import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;
import lombok.RequiredArgsConstructor;

/** status 질의, 창은 [from, to), 목록은 LIMIT과 OFFSET page */
@Repository
@RequiredArgsConstructor
public class StatusRepository {

    private static final String BUILD_COUNTS = SqlFiles
            .read("status-build-counts");

    private static final String BUILDS = SqlFiles
            .read("status-builds");

    private static final String STAGES = SqlFiles
            .read("status-stages");

    private static final String PUBLICATIONS = SqlFiles
            .read("publications");

    private static final String RUN_COUNT = SqlFiles
            .read("status-run-count");

    private static final String RUNS = SqlFiles
            .read("status-runs");

    private final JdbcClient jdbcClient;

    /** 창 안 상태별 Build 수, 상태 이름 순서 */
    public Map<String, Long> countBuildsByStatus(
            Instant from,
            Instant to
    ) {

        Map<String, Long> counts = new TreeMap<>();
        jdbcClient
                .sql(BUILD_COUNTS)
                .param(
                        "from",
                        time(from)
                )
                .param(
                        "to",
                        time(to)
                )
                .query((rows, number) -> counts
                        .put(
                                rows
                                        .getString("status"),
                                rows
                                        .getLong("builds")
                        ))
                .list();

        return counts;
    }

    /** 창 안 Build 한 page, 단계 영수증은 빈 목록 */
    public List<StatusReport.BuildItem> findBuilds(
            Instant from,
            Instant to,
            int limit,
            int offset
    ) {

        return jdbcClient
                .sql(BUILDS)
                .param(
                        "from",
                        time(from)
                )
                .param(
                        "to",
                        time(to)
                )
                .param(
                        "limit",
                        limit
                )
                .param(
                        "offset",
                        offset
                )
                .query((rows, number) -> new StatusReport.BuildItem(
                        rows
                                .getString("build_id"),
                        rows
                                .getString("pack_id"),
                        rows
                                .getString("status"),
                        instant(
                                rows,
                                "created_at"
                        ),
                        rows
                                .getObject(
                                        "publication_sequence",
                                        Long.class
                                ),
                        instant(
                                rows,
                                "published_at"
                        ),
                        List
                                .of()
                ))
                .list();
    }

    /** Build ID별 단계 영수증, 단계 이름 순서 */
    public Map<String, List<StatusReport.StageItem>> findStages(List<String> buildIds) {

        Map<String, List<StatusReport.StageItem>> stages = new LinkedHashMap<>();

        if (buildIds
                .isEmpty()) {
            return stages;
        }

        jdbcClient
                .sql(STAGES)
                .param(
                        "buildIds",
                        buildIds
                                .stream()
                                .map(UUID::fromString)
                                .toList()
                )
                .query((rows, number) -> stages
                        .computeIfAbsent(
                                rows
                                        .getString("build_id"),
                                key -> new ArrayList<>()
                        )
                        .add(new StatusReport.StageItem(
                                rows
                                        .getString("stage"),
                                rows
                                        .getInt("item_count")
                        )))
                .list();

        return stages;
    }

    /** Pack별 최고 발행 번호와 발행 Build 수, 전체 Build 기준 */
    public List<StatusReport.Publication> findPublications() {

        return jdbcClient
                .sql(PUBLICATIONS)
                .query((rows, number) -> new StatusReport.Publication(
                        rows
                                .getString("pack_id"),
                        rows
                                .getObject(
                                        "latest_sequence",
                                        Long.class
                                ),
                        rows
                                .getLong("published_count")
                ))
                .list();
    }

    /** 창 안 collector run 수 */
    public long countRuns(
            Instant from,
            Instant to
    ) {

        return jdbcClient
                .sql(RUN_COUNT)
                .param(
                        "from",
                        time(from)
                )
                .param(
                        "to",
                        time(to)
                )
                .query(Long.class)
                .single();
    }

    /** 창 안 collector run 한 page */
    public List<StatusReport.RunItem> findRuns(
            Instant from,
            Instant to,
            int limit,
            int offset
    ) {

        return jdbcClient
                .sql(RUNS)
                .param(
                        "from",
                        time(from)
                )
                .param(
                        "to",
                        time(to)
                )
                .param(
                        "limit",
                        limit
                )
                .param(
                        "offset",
                        offset
                )
                .query((rows, number) -> new StatusReport.RunItem(
                        rows
                                .getString("run_id"),
                        rows
                                .getString("job_id"),
                        rows
                                .getString("job_state"),
                        rows
                                .getString("discovery_state"),
                        instant(
                                rows,
                                "started_at"
                        ),
                        rows
                                .getObject(
                                        "readiness_sequence",
                                        Long.class
                                ),
                        rows
                                .getString("scheduler_state")
                ))
                .list();
    }

    // timestamptz 매개변수 값
    private static OffsetDateTime time(Instant instant) {

        return instant
                .atOffset(ZoneOffset.UTC);
    }

    // timestamptz 열의 ISO-8601 instant 문자열, null 유지
    private static String instant(
            ResultSet rows,
            String column
    ) throws SQLException {

        OffsetDateTime value = rows
                .getObject(
                        column,
                        OffsetDateTime.class
                );

        return value == null ? null : value
                .toInstant()
                .toString();
    }
}
