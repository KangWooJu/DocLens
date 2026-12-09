package io.github.kangwooju.doclens.maintenance.dto;

import java.util.List;

/**
 * drill 모드 결과, 운영 DB와 drill DB의 스키마별 표 행 수, Flyway 버전, Pack별 발행 번호
 */
public record DrillReport(
        String command,
        String mode,
        String runDir,
        boolean match,
        List<SchemaCompare> schemas,
        List<PublicationCompare> publications,
        List<Mismatch> mismatches
) {

    /** 스키마 하나의 비교 */
    public record SchemaCompare(
            String schema,
            Pair flywayVersion,
            List<TableCompare> tables
    ) {
    }

    /** 양쪽 값, 없으면 null */
    public record Pair(
            Long production,
            Long drill
    ) {
    }

    /** 표 하나의 양쪽 행 수 */
    public record TableCompare(
            String table,
            Long production,
            Long drill
    ) {
    }

    /** Pack 하나의 양쪽 최고 발행 번호 */
    public record PublicationCompare(
            String packId,
            Long production,
            Long drill
    ) {
    }

    /** 불일치 하나, kind는 flyway, rows, publication */
    public record Mismatch(
            String kind,
            String object,
            Long production,
            Long drill
    ) {
    }
}
