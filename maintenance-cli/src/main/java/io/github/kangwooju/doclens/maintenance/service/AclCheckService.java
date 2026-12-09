package io.github.kangwooju.doclens.maintenance.service;

import java.util.List;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.maintenance.dto.AclReport;
import io.github.kangwooju.doclens.maintenance.repository.AclRepository;
import lombok.RequiredArgsConstructor;

/**
 * 다섯 역할의 권한을 배포 스크립트가 만드는 기대 행렬과 비교
 */
@Service
@RequiredArgsConstructor
public class AclCheckService {

    private final AclRepository aclRepository;

    /** 기대와 다른 칸 목록, 없으면 일치 */
    public AclReport check() {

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
