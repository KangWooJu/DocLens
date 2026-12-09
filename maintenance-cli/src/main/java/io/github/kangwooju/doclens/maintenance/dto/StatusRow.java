package io.github.kangwooju.doclens.maintenance.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * 보고 파일 한 줄이 되는 단계 영수증과 그 Build 값, 발행 열은 null 가능
 */
public record StatusRow(
        UUID buildId,
        String stage,
        int itemCount,
        long byteCount,
        String outputDigest,
        Instant receiptAt,
        String packId,
        String status,
        Long publicationSequence,
        Instant publishedAt
) {
}
