package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.List;

/**
 * Export 대상 Build와 Pack 메타의 원본 snapshot 목록, CHUNK 영수증
 * 임베딩 Build면 처리 설정의 modelKey와 EMBED 영수증, 아니면 둘 다 null
 */
public record ExportTarget(
        BuildRow build,
        List<String> sourceSnapshotIds,
        StageDigest chunkReceipt,
        String embeddingModelKey,
        StageDigest embedReceipt
) {

    /** 목록 불변 사본 */
    public ExportTarget {
        sourceSnapshotIds = List
                .copyOf(sourceSnapshotIds);
    }
}
