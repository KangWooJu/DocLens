package io.github.kangwooju.doclens.mcp.search.dto;

/** 점수와 검색 방식, 결과 id와 같은 chunkId를 뺀 CHUNK 결과 속성 */
public record CompactChunkAttributes(
        String documentId,
        String sectionId,
        String parentSectionId,
        int rank,
        boolean exactIdentifierMatch
) {
}
