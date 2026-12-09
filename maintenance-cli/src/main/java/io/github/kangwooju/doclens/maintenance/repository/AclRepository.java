package io.github.kangwooju.doclens.maintenance.repository;

import java.util.List;

import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.maintenance.dto.AclReport;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * 기대 권한 행렬과 실제 권한, 카탈로그 함수 질의라 이름 붙은 native 질의 Acl.findPrivileges
 */
@Repository
public class AclRepository {

    @PersistenceContext
    private EntityManager entityManager;

    /** 역할, 객체 종류, 객체, 권한 순서의 모든 칸 */
    public List<AclReport.Entry> findPrivileges() {

        List<Object[]> rows = entityManager
                .createNamedQuery(
                        "Acl.findPrivileges",
                        Object[].class
                )
                .getResultList();

        return rows
                .stream()
                .map(row -> new AclReport.Entry(
                        (String) row[0],
                        (String) row[1],
                        (String) row[2],
                        (String) row[3],
                        (Boolean) row[4],
                        (Boolean) row[5]
                ))
                .toList();
    }
}
