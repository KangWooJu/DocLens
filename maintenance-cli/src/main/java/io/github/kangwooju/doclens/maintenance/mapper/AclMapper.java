package io.github.kangwooju.doclens.maintenance.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;

import io.github.kangwooju.doclens.maintenance.dto.AclReport;

/**
 * 기대 권한 행렬과 실제 권한, SQL은 AclMapper.xml
 */
@Mapper
public interface AclMapper {

    /** 역할, 객체 종류, 객체, 권한 순서의 모든 칸 */
    List<AclReport.Entry> findPrivileges();
}
