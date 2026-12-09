package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 발행 관문 C1 판정 재료, Service가 Pack, 고정본, 원본 객체에서 모음
 * expected와 stored는 같은 키의 canonical JSON, 원본과 고정본에서 다시 만든 값과 Pack 메타 값
 * urls는 문서 원본 URL과 문서가 푼 include URL, unreadable은 읽지 못한 원본, unpreserved는 원본에 같은 줄이 없는 청크 알림 줄
 */
public record LegalEvidence(
        String project,
        String exactVersion,
        LegalCopy copy,
        Map<String, String> expected,
        Map<String, String> stored,
        List<String> urls,
        List<String> unreadable,
        List<String> unpreserved
) {

    /** 목록 불변 사본, 키 순서는 expected 그대로 */
    public LegalEvidence {
        expected = Collections
                .unmodifiableMap(new LinkedHashMap<>(expected));
        stored = Collections
                .unmodifiableMap(new LinkedHashMap<>(stored));
        urls = List
                .copyOf(urls);
        unreadable = List
                .copyOf(unreadable);
        unpreserved = List
                .copyOf(unpreserved);
    }
}
