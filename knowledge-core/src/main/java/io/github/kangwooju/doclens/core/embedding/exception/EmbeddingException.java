package io.github.kangwooju.doclens.core.embedding.exception;

import io.github.kangwooju.doclens.core.embedding.type.EmbeddingFailure;

/** 모델 적재, selftest, 임베딩 계산 실패 */
public class EmbeddingException extends RuntimeException {

    private final EmbeddingFailure failure;

    /** 원인 예외가 없는 실패 */
    public EmbeddingException(
            EmbeddingFailure failure,
            String message
    ) {

        super(message);
        this.failure = failure;
    }

    /** 원인 예외가 있는 실패 */
    public EmbeddingException(
            EmbeddingFailure failure,
            String message,
            Throwable cause
    ) {

        super(
                message,
                cause
        );
        this.failure = failure;
    }

    /** 실패 종류 */
    public EmbeddingFailure failure() {

        return failure;
    }
}
