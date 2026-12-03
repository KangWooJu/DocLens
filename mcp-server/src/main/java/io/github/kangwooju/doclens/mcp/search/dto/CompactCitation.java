package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

/** 출처 상세를 뺀 인용, 원본 주소와 Pack 식별 값, blockIds는 includeProvenance가 true일 때만 */
public record CompactCitation(
        String url,
        List<String> headingPath,
        String anchor,
        String exactVersion,
        String applicability,
        List<SourcePointer> sourcePointer
) {

    /** 목록 불변 사본 */
    public CompactCitation {

        headingPath = List
                .copyOf(headingPath);
        sourcePointer = List
                .copyOf(sourcePointer);
    }
}
