package io.github.kangwooju.doclens.maintenance.dto;

/**
 * 표 하나의 행 수
 */
public record TableRows(
        String tableName,
        long rowCount
) {
}
