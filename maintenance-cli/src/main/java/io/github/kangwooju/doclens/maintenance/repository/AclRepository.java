package io.github.kangwooju.doclens.maintenance.repository;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.maintenance.dto.AclReport;
import io.github.kangwooju.doclens.maintenance.helper.SqlFiles;
import lombok.RequiredArgsConstructor;

/** 기대 권한 행렬과 실제 권한을 한 질의로 나란히 읽음 */
@Repository
@RequiredArgsConstructor
public class AclRepository {

    private static final String CHECK = SqlFiles
            .read("acl-check");

    private final JdbcClient jdbcClient;

    /** 역할, 객체 종류, 객체, 권한 순서의 모든 칸 */
    public List<AclReport.Entry> findPrivileges() {

        return jdbcClient
                .sql(CHECK)
                .query((rows, number) -> new AclReport.Entry(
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
                ))
                .list();
    }
}
