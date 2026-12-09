package io.github.kangwooju.doclens.maintenance.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.maintenance.dto.StatusRow;
import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;
import lombok.RequiredArgsConstructor;

/** status 파일 모드 keyset page 질의, (build_id, stage) 순서로 1,000행씩 */
@Repository
@RequiredArgsConstructor
public class StatusFileRepository {

    private static final String FIRST = SqlFiles
            .read("status-file-first");

    private static final String NEXT = SqlFiles
            .read("status-file-next");

    private static final StatusRowMapper MAPPER = new StatusRowMapper();

    private final JdbcClient jdbcClient;

    /** 창 안 첫 page */
    public List<StatusRow> firstPage(
            Instant from,
            Instant to
    ) {

        return jdbcClient
                .sql(FIRST)
                .param(
                        "windowFrom",
                        time(from)
                )
                .param(
                        "windowTo",
                        time(to)
                )
                .query(MAPPER)
                .list();
    }

    /** 앞 page 마지막 키 다음 page */
    public List<StatusRow> nextPage(
            Instant from,
            Instant to,
            UUID lastBuildId,
            String lastStage
    ) {

        return jdbcClient
                .sql(NEXT)
                .param(
                        "windowFrom",
                        time(from)
                )
                .param(
                        "windowTo",
                        time(to)
                )
                .param(
                        "_build_id",
                        lastBuildId
                )
                .param(
                        "_stage",
                        lastStage
                )
                .query(MAPPER)
                .list();
    }

    // timestamptz 매개변수 값
    private static OffsetDateTime time(Instant instant) {

        return instant
                .atOffset(ZoneOffset.UTC);
    }
}
