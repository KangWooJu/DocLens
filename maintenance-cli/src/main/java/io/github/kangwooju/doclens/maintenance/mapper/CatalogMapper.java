package io.github.kangwooju.doclens.maintenance.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;

import io.github.kangwooju.doclens.maintenance.dto.LatestPublication;
import io.github.kangwooju.doclens.maintenance.dto.PackSequence;
import io.github.kangwooju.doclens.maintenance.dto.TableRows;

/**
 * drill compare 질의, 운영 DB는 Spring 세션, drill DB는 따로 연 세션에서 씀
 */
@Mapper
public interface CatalogMapper {

    /** 스키마 표별 행 수, 표 이름 순서 */
    List<TableRows> countRows(String schema);

    /** 스키마의 성공한 최고 Flyway 버전, 이력 행이 없으면 null */
    Long flywayVersion(String schema);

    /** Pack별 최고 발행 번호 */
    List<PackSequence> latestSequences();

    /** 발행이 있는 Pack별 최고 발행 Build */
    List<LatestPublication> findLatestPublications();
}
