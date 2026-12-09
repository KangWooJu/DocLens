package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Export 대상 Build와 Pack 메타의 원본 snapshot 목록, CHUNK 영수증
 * 임베딩 Build면 처리 설정의 modelKey와 EMBED 영수증, 아니면 둘 다 null
 * notices는 원본 URL별 알림 줄(URL code point 순), legalTexts는 처리 설정의 법적 고정 문구, 그 값이 없는 예전 처리 설정 Build면 null
 */
public record ExportTarget(
        BuildRow build,
        List<String> sourceSnapshotIds,
        StageDigest chunkReceipt,
        String embeddingModelKey,
        StageDigest embedReceipt,
        Map<String, List<String>> notices,
        LegalTexts legalTexts
) {

    /** 목록 불변 사본, notices 순서 유지 */
    public ExportTarget {
        sourceSnapshotIds = List
                .copyOf(sourceSnapshotIds);
        notices = Collections
                .unmodifiableMap(new LinkedHashMap<>(notices));
    }
}
