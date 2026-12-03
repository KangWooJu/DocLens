package io.github.kangwooju.doclens.mcp.search.dto;

/** 출처 상세를 뺀 search_docs 결과 하나 */
public record CompactChunkResult(
        String kind,
        String id,
        String text,
        CompactCitation citation,
        CompactChunkAttributes attributes
) {
}
