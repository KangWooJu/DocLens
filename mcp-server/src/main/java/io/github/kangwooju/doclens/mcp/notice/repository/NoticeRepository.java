package io.github.kangwooju.doclens.mcp.notice.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.core.pack.type.PackMetaKey;

/** Pack 하나의 출처 기록 pack_meta 행 SQL */
@Repository
public class NoticeRepository {

    /** 읽는 pack_meta 키, 출처 기록 다섯과 예전 Pack에도 있는 sourceAttribution */
    public static final List<PackMetaKey> KEYS = List
            .of(
                    PackMetaKey.SOURCE_ATTRIBUTION,
                    PackMetaKey.SOURCES,
                    PackMetaKey.LICENSES,
                    PackMetaKey.LEGAL_DIGEST,
                    PackMetaKey.MODIFICATIONS,
                    PackMetaKey.DISCLAIMER
            );

    private static final String SQL = "SELECT key, value FROM pack_meta WHERE key IN (?, ?, ?, ?, ?, ?)";

    /** 키별 canonical JSON 원문, 없는 키는 빠짐 */
    public Map<String, String> find(Connection connection) throws SQLException {

        try (PreparedStatement statement = connection
                .prepareStatement(SQL)) {
            int size = KEYS
                    .size();

            for (int index = 0; index < size; index++) {
                statement
                        .setString(
                                index + 1,
                                KEYS
                                        .get(index)
                                        .key()
                        );
            }

            Map<String, String> values = new HashMap<>();

            try (ResultSet rows = statement
                    .executeQuery()) {
                while (rows
                        .next()) {
                    values
                            .put(
                                    rows
                                            .getString("key"),
                                    rows
                                            .getString("value")
                            );
                }
            }

            return values;
        }
    }
}
