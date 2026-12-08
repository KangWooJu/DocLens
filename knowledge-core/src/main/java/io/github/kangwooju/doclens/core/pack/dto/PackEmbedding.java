package io.github.kangwooju.doclens.core.pack.dto;

/**
 * 검증한 Pack embedding 메타의 요약
 * truncatedChunks는 모델 최대 토큰을 넘어 앞부분만 임베딩한 청크 수
 */
public record PackEmbedding(
        String modelKey,
        int dimension,
        String encoding,
        long truncatedChunks
) {
}
