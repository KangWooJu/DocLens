package io.github.kangwooju.doclens.maintenance.dto;

import java.util.List;

/**
 * migrate 결과, 고정 순서 스키마별 적용 수와 버전
 */
public record MigrateReport(
        String command,
        List<SchemaResult> schemas
) {

    /** 스키마 하나의 이번 적용 수와 최고 적용 버전 */
    public record SchemaResult(
            String schema,
            int applied,
            int version
    ) {
    }
}
