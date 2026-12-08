package io.github.kangwooju.doclens.mcp.search.dto;

import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;

/** search_docs 결과 하나 */
public record ChunkResult(
        String kind,
        String id,
        String text,
        Citation citation,
        ChunkAttributes attributes
) {

    /** 검색 행과 순위로 만든 결과 */
    public static ChunkResult from(
            ChunkHit hit,
            int rank,
            InstalledPack pack
    ) {

        return new ChunkResult(
                "CHUNK",
                hit
                        .chunkId(),
                hit
                        .content(),
                Citation
                        .of(
                                hit
                                        .source(),
                                hit
                                        .url(),
                                hit
                                        .headingPath(),
                                hit
                                        .anchor(),
                                hit
                                        .exactVersion(),
                                hit
                                        .applicability(),
                                pack
                        ),
                new ChunkAttributes(
                        hit
                                .documentId(),
                        hit
                                .sectionId(),
                        hit
                                .parentSectionId(),
                        hit
                                .chunkId(),
                        rank,
                        hit
                                .lexicalScore(),
                        hit
                                .vectorScore(),
                        hit
                                .rrfScore(),
                        hit
                                .exactIdentifierMatch(),
                        hit
                                .retrievalMode()
                )
        );
    }

    /** 인용의 sourcePointer만 비운 결과 */
    public ChunkResult withoutSourcePointer() {

        return new ChunkResult(
                kind,
                id,
                text,
                citation
                        .withoutSourcePointer(),
                attributes
        );
    }

    /** 인용과 속성의 출처 상세를 뺀 결과 */
    public CompactChunkResult withoutProvenance() {

        return new CompactChunkResult(
                kind,
                id,
                text,
                citation
                        .withoutProvenance(),
                attributes
                        .withoutProvenance()
        );
    }
}
