package io.github.kangwooju.doclens.pipeline.embed.dto;

/** 청크 하나의 벡터, 접두어와 special token을 포함한 잘리기 전 토큰 수와 L2 정규화 float32 */
public record ChunkVector(
        String chunkId,
        String documentId,
        int tokenCount,
        float[] vector
) {
}
