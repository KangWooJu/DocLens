package io.github.kangwooju.doclens.maintenance.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import io.github.kangwooju.doclens.maintenance.dto.AclReport;
import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;

/** 기대 권한 행렬과 실제 권한을 한 질의로 나란히 읽음 */
public final class AclRepository {

    private static final String CHECK = SqlFiles
            .read("acl-check");

    private final Connection connection;

    /** 명령 연결 */
    public AclRepository(Connection connection) {

        this.connection = connection;
    }

    /** 역할, 객체 종류, 객체, 권한 순서의 모든 칸 */
    public List<AclReport.Entry> findPrivileges() throws SQLException {

        List<AclReport.Entry> entries = new ArrayList<>();

        try (PreparedStatement statement = connection
                .prepareStatement(CHECK);
                ResultSet rows = statement
                        .executeQuery()) {
            while (rows
                    .next()) {
                entries
                        .add(new AclReport.Entry(
                                rows
                                        .getString("role"),
                                rows
                                        .getString("object_type"),
                                rows
                                        .getString("object"),
                                rows
                                        .getString("privilege"),
                                rows
                                        .getBoolean("expected"),
                                rows
                                        .getBoolean("actual")
                        ));
            }
        }

        return entries;
    }
}
