package io.github.kangwooju.doclens.maintenance.dto;

import java.time.Instant;

/**
 * status Build 한 행
 */
public record BuildRow(
        String buildId,
        String packId,
        String status,
        Instant createdAt,
        Long publicationSequence,
        Instant publishedAt
) {
}
