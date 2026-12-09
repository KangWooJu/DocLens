package io.github.kangwooju.doclens.maintenance.mapper;

import org.apache.ibatis.annotations.Mapper;

/**
 * Flyway 이력 표 권한 회수, 스키마 이름은 식별자라 문자열 치환
 */
@Mapper
public interface HistoryMapper {

    /** 고정 목록의 스키마 이력 표 쓰기 권한을 그 app 역할에서 회수 */
    void revoke(String schema);
}
