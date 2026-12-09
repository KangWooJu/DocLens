package io.github.kangwooju.doclens.maintenance.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;

import io.github.kangwooju.doclens.maintenance.dto.StatusRow;

/**
 * status 파일 질의 한 행을 StatusRow로 변환, 두 실험 arm 공용
 */
public class StatusRowMapper implements RowMapper<StatusRow> {

    /** 현재 행의 StatusRow */
    @Override
    public StatusRow mapRow(
            ResultSet rows,
            int number
    ) throws SQLException {

        return new StatusRow(
                rows
                        .getObject(
                                "build_id",
                                UUID.class
                        ),
                rows
                        .getString("stage"),
                rows
                        .getInt("item_count"),
                rows
                        .getLong("byte_count"),
                rows
                        .getString("output_digest"),
                instant(
                        rows,
                        "receipt_at"
                ),
                rows
                        .getString("pack_id"),
                rows
                        .getString("status"),
                rows
                        .getObject(
                                "publication_sequence",
                                Long.class
                        ),
                instant(
                        rows,
                        "published_at"
                )
        );
    }

    // timestamptz 열의 instant, null 유지
    private static Instant instant(
            ResultSet rows,
            String column
    ) throws SQLException {

        OffsetDateTime value = rows
                .getObject(
                        column,
                        OffsetDateTime.class
                );

        return value == null ? null : value
                .toInstant();
    }
}
