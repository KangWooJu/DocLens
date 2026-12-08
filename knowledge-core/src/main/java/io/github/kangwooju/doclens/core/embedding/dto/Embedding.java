package io.github.kangwooju.doclens.core.embedding.dto;

/**
 * 입력 하나의 임베딩 결과
 * vector는 L2 정규화한 float32, tokenCount는 접두어와 special token을 포함한 잘리기 전 토큰 수
 */
public record Embedding(
        float[] vector,
        int tokenCount
) {
}
