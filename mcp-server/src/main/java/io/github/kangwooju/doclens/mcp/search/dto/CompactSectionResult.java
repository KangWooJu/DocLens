package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

/** 출처 상세를 뺀 get_document_section 결과 절 하나 */
public record CompactSectionResult(
        String kind,
        String id,
        CompactCitation citation,
        SectionAttributes attributes,
        List<CompactSectionChunk> chunks
) {

    /** 청크 목록 불변 사본 */
    public CompactSectionResult {

        chunks = List
                .copyOf(chunks);
    }
}
