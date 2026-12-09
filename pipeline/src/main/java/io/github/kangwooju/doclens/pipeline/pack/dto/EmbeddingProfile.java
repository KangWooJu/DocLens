package io.github.kangwooju.doclens.pipeline.pack.dto;

import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;

/** 처리 설정 hash에 들어가는 임베딩 계약과 문서 안 묶음 크기, 임베딩이 꺼져 있으면 쓰지 않음 */
public record EmbeddingProfile(
        EmbeddingContract contract,
        int batchSize
) {
}
