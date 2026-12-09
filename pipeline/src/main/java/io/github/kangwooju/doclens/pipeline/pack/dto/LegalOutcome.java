package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.List;

/**
 * 발행 관문 C1 판정 결과, 위반, 다시 만든 retainedNotices 묶음, 찾은 include 원본(canonical URL code point 순)
 * 보고 JSON 게시 전 값이라 Build 시점 검사와 발행 스크립트 재검사가 함께 씀
 */
public record LegalOutcome(
        List<String> violations,
        List<?> retainedNotices,
        List<SourceEntry> includes
) {

    /** 목록 불변 사본 */
    public LegalOutcome {
        violations = List
                .copyOf(violations);
        retainedNotices = List
                .copyOf(retainedNotices);
        includes = List
                .copyOf(includes);
    }
}
