package io.github.kangwooju.doclens.maintenance.dto;

/**
 * 상태 하나의 Build 수
 */
public record StatusCount(
        String status,
        long builds
) {
}
