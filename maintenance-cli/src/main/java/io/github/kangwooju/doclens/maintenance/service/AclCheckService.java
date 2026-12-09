package io.github.kangwooju.doclens.maintenance.service;

import java.sql.SQLException;
import java.util.List;

import io.github.kangwooju.doclens.maintenance.dto.AclReport;
import io.github.kangwooju.doclens.maintenance.repository.AclRepository;

/**
 * 다섯 역할의 권한을 배포 스크립트가 만드는 기대 행렬과 비교
 */
public final class AclCheckService {

    private final AclRepository aclRepository;

    /** 명령 연결 위 저장소 */
    public AclCheckService(AclRepository aclRepository) {

        this.aclRepository = aclRepository;
    }

    /** 기대와 다른 칸 목록, 없으면 일치 */
    public AclReport check() throws SQLException {

        List<AclReport.Entry> entries = aclRepository
                .findPrivileges();
        List<AclReport.Entry> mismatches = entries
                .stream()
                .filter(entry -> entry
                        .expected() != entry
                                .actual())
                .toList();

        return new AclReport(
                "check acl",
                mismatches
                        .isEmpty(),
                entries
                        .size(),
                mismatches
        );
    }
}
