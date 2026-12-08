package io.github.kangwooju.doclens.core.embedding.type;

/** 임베딩 실패 종류, 호출한 쪽이 검색 상태 사유로 옮김 */
public enum EmbeddingFailure {
    MODEL_NOT_INSTALLED,
    MODEL_MISMATCH,
    MODEL_UNAVAILABLE,
    INVALID_OUTPUT
}
