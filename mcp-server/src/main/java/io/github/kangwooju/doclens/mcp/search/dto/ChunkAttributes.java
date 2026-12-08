package io.github.kangwooju.doclens.mcp.search.dto;

/** CHUNK 결과 속성, 뿌리 절의 parentSectionId는 null, vectorScore와 rrfScore는 그 점수를 쓰지 않은 검색이면 null */
public record ChunkAttributes(
        String documentId,
        String sectionId,
        String parentSectionId,
        String chunkId,
        int rank,
        Double lexicalScore,
        Double vectorScore,
        Double rrfScore,
        boolean exactIdentifierMatch,
        String retrievalMode
) {

    /** 점수, 검색 방식, chunkId를 뺀 속성 */
    public CompactChunkAttributes withoutProvenance() {

        return new CompactChunkAttributes(
                documentId,
                sectionId,
                parentSectionId,
                rank,
                exactIdentifierMatch
        );
    }
}
