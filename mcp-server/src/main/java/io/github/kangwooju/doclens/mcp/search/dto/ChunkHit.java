package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

/**
 * 검색 결과 한 행, 뿌리 절의 parentSectionId는 null, lexicalScore는 bm25 값(식별자나 벡터로만 찾은 행과 부모 도입부는 null)
 * vectorScore는 질의와의 코사인, rrfScore는 hybrid 융합 점수(쓰지 않으면 null), retrievalMode는 결과를 낸 검색 방식(부모 도입부는 PARENT_INTRO)
 */
public record ChunkHit(
        String chunkId,
        String documentId,
        String sectionId,
        String parentSectionId,
        String content,
        String url,
        String applicability,
        String exactVersion,
        String anchor,
        List<String> headingPath,
        CitationSource source,
        Double lexicalScore,
        boolean exactIdentifierMatch,
        Double vectorScore,
        Double rrfScore,
        String retrievalMode
) {

    /** headingPath 불변 사본 */
    public ChunkHit {

        headingPath = List
                .copyOf(headingPath);
    }

    /** 벡터 점수, 융합 점수, 검색 방식만 바꾼 사본 */
    public ChunkHit ranked(
            Double newVectorScore,
            Double newRrfScore,
            String newRetrievalMode
    ) {

        return new ChunkHit(
                chunkId,
                documentId,
                sectionId,
                parentSectionId,
                content,
                url,
                applicability,
                exactVersion,
                anchor,
                headingPath,
                source,
                lexicalScore,
                exactIdentifierMatch,
                newVectorScore,
                newRrfScore,
                newRetrievalMode
        );
    }
}
