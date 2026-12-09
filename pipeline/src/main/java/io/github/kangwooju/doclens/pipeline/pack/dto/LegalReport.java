package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.List;

/** 발행 관문 C1 결과, 보고 JSON object key와 위반, retainedNotices 묶음 수, 경로 수, canonical JSON 바이트 수 */
public record LegalReport(
        String objectKey,
        List<String> violations,
        int retainedNoticeGroups,
        int retainedNoticePaths,
        int retainedNoticesBytes
) {

    /** 위반 목록 불변 사본 */
    public LegalReport {
        violations = List
                .copyOf(violations);
    }
}
