package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

/** 절 트리 SQL 결과 절 하나와 그 청크(청크 ordinal 순), 청크 없는 절은 빈 목록 */
public record SectionHit(
        String sectionId,
        String parentSectionId,
        String documentId,
        int ordinal,
        String url,
        String applicability,
        String exactVersion,
        String anchor,
        List<String> headingPath,
        CitationSource source,
        List<SectionChunk> chunks
) {

    /** 목록 불변 사본 */
    public SectionHit {

        headingPath = List
                .copyOf(headingPath);
        chunks = List
                .copyOf(chunks);
    }
}
