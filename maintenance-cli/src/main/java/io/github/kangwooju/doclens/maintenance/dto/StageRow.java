package io.github.kangwooju.doclens.maintenance.dto;

/**
 * 단계 영수증 한 행
 */
public record StageRow(
        String buildId,
        String stage,
        int itemCount
) {
}
