package io.github.kangwooju.doclens.core.embedding.exception;

/** 모델 적재, selftest, 임베딩 계산 실패 */
public class EmbeddingException extends RuntimeException {

    /** 원인 예외가 없는 실패 */
    public EmbeddingException(String message) {

        super(message);
    }

    /** 원인 예외가 있는 실패 */
    public EmbeddingException(
            String message,
            Throwable cause
    ) {

        super(
                message,
                cause
        );
    }
}
