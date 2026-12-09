package io.github.kangwooju.doclens.maintenance.dto;

/**
 * Pack 하나의 최고 발행 번호, 발행이 없으면 null
 */
public record PackSequence(
        String packId,
        Long latestSequence
) {
}
