package io.github.kangwooju.doclens.maintenance.dto;

/**
 * Pack의 최고 발행 번호와 그 Build
 */
public record LatestPublication(
        String packId,
        long sequence,
        String buildId
) {
}
