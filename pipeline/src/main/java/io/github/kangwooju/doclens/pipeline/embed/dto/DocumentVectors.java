package io.github.kangwooju.doclens.pipeline.embed.dto;

import java.util.List;

/** 문서 하나의 청크 벡터와 추론 묶음 수, 최대 토큰 수를 넘어 잘린 청크 수 */
public record DocumentVectors(
        List<ChunkVector> vectors,
        int batches,
        int truncated
) {

    /** 목록 불변 사본 */
    public DocumentVectors {
        vectors = List
                .copyOf(vectors);
    }
}
