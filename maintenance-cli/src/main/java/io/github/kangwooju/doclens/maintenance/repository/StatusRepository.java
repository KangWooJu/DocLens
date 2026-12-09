package io.github.kangwooju.doclens.maintenance.repository;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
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

import io.github.kangwooju.doclens.maintenance.dto.StatusReport;
import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;

/** status 질의, 창은 [from, to), 목록은 LIMIT과 OFFSET page, 명령 하나가 연결 하나를 씀 */
public final class StatusRepository {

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

    private final Connection connection;

    /** 명령 연결 */
    public StatusRepository(Connection connection) {

        this.connection = connection;
    }

    /** 창 안 상태별 Build 수, 상태 이름 순서 */
    public Map<String, Long> countBuildsByStatus(
            Instant from,
            Instant to
    ) throws SQLException {

        Map<String, Long> counts = new TreeMap<>();

        try (PreparedStatement statement = window(
                BUILD_COUNTS,
                from,
                to
        );
                ResultSet rows = statement
                        .executeQuery()) {
            while (rows
                    .next()) {
                counts
                        .put(
                                rows
                                        .getString("status"),
                                rows
                                        .getLong("builds")
                        );
            }
        }

        return counts;
    }

    /** 창 안 Build 한 page, 단계 영수증은 빈 목록 */
    public List<StatusReport.BuildItem> findBuilds(
            Instant from,
            Instant to,
            int limit,
            int offset
    ) throws SQLException {

        List<StatusReport.BuildItem> builds = new ArrayList<>();

        try (PreparedStatement statement = window(
                BUILDS,
                from,
                to
        )) {
            statement
                    .setInt(
                            3,
                            limit
                    );
            statement
                    .setInt(
                            4,
                            offset
                    );

            try (ResultSet rows = statement
                    .executeQuery()) {
                while (rows
                        .next()) {
                    builds
                            .add(new StatusReport.BuildItem(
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
                            ));
                }
            }
        }

        return builds;
    }

    /** Build ID별 단계 영수증, 단계 이름 순서 */
    public Map<String, List<StatusReport.StageItem>> findStages(List<String> buildIds) throws SQLException {

        Map<String, List<StatusReport.StageItem>> stages = new LinkedHashMap<>();
        Array ids = connection
                .createArrayOf(
                        "uuid",
                        buildIds
                                .toArray()
                );

        try (PreparedStatement statement = connection
                .prepareStatement(STAGES)) {
            statement
                    .setArray(
                            1,
                            ids
                    );

            try (ResultSet rows = statement
                    .executeQuery()) {
                while (rows
                        .next()) {
                    stages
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
                            ));
                }
            }
        } finally {
            ids
                    .free();
        }

        return stages;
    }

    /** Pack별 최고 발행 번호와 발행 Build 수, 전체 Build 기준 */
    public List<StatusReport.Publication> findPublications() throws SQLException {

        List<StatusReport.Publication> publications = new ArrayList<>();

        try (PreparedStatement statement = connection
                .prepareStatement(PUBLICATIONS);
                ResultSet rows = statement
                        .executeQuery()) {
            while (rows
                    .next()) {
                publications
                        .add(new StatusReport.Publication(
                                rows
                                        .getString("pack_id"),
                                rows
                                        .getObject(
                                                "latest_sequence",
                                                Long.class
                                        ),
                                rows
                                        .getLong("published_count")
                        ));
            }
        }

        return publications;
    }

    /** 창 안 collector run 수 */
    public long countRuns(
            Instant from,
            Instant to
    ) throws SQLException {

        try (PreparedStatement statement = window(
                RUN_COUNT,
                from,
                to
        );
                ResultSet rows = statement
                        .executeQuery()) {
            rows
                    .next();

            return rows
                    .getLong(1);
        }
    }

    /** 창 안 collector run 한 page */
    public List<StatusReport.RunItem> findRuns(
            Instant from,
            Instant to,
            int limit,
            int offset
    ) throws SQLException {

        List<StatusReport.RunItem> runs = new ArrayList<>();

        try (PreparedStatement statement = window(
                RUNS,
                from,
                to
        )) {
            statement
                    .setInt(
                            3,
                            limit
                    );
            statement
                    .setInt(
                            4,
                            offset
                    );

            try (ResultSet rows = statement
                    .executeQuery()) {
                while (rows
                        .next()) {
                    runs
                            .add(new StatusReport.RunItem(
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
                            ));
                }
            }
        }

        return runs;
    }

    // 창 두 경계를 1, 2번 매개변수로 넣은 문장
    private PreparedStatement window(
            String sql,
            Instant from,
            Instant to
    ) throws SQLException {

        PreparedStatement statement = connection
                .prepareStatement(sql);
        statement
                .setObject(
                        1,
                        from
                                .atOffset(ZoneOffset.UTC)
                );
        statement
                .setObject(
                        2,
                        to
                                .atOffset(ZoneOffset.UTC)
                );

        return statement;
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
