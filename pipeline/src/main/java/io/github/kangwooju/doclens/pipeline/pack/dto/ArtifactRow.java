package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.List;

import io.github.kangwooju.doclens.pipeline.pack.type.ArtifactOutcome;
import io.github.kangwooju.doclens.pipeline.parse.type.HoldReason;

/** 문서 하나의 산출물 행, DONE은 JSON 두 개와 hash와 원본 알림 줄, HELD는 이유만 */
public record ArtifactRow(
        ArtifactOutcome outcome,
        HoldReason holdReason,
        String structuredJson,
        String structuredSha256,
        String packDocumentJson,
        String packDocumentSha256,
        List<SourceNotice> notices
) {

    /** 알림 줄 목록 불변 사본 */
    public ArtifactRow {
        notices = List
                .copyOf(notices);
    }
}
