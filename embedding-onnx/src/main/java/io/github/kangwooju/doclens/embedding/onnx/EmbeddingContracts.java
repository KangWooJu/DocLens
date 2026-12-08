package io.github.kangwooju.doclens.embedding.onnx;

import java.io.IOException;
import java.io.InputStream;

import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import tools.jackson.databind.json.JsonMapper;

/** JSON으로 적은 임베딩 계약 값 읽기 */
public final class EmbeddingContracts {

    private static final JsonMapper JSON_MAPPER = JsonMapper
            .builder()
            .build();

    // 정적 메서드 전용
    private EmbeddingContracts() {
    }

    /** 계약 JSON 하나 */
    public static EmbeddingContract read(InputStream input) {

        return JSON_MAPPER
                .readValue(
                        input,
                        EmbeddingContract.class
                );
    }

    /** 배포 모델 multilingual-e5-small 계약, parity 시험으로 만든 selftest 기대 벡터 포함 */
    public static EmbeddingContract multilingualE5Small() {

        try (InputStream input = EmbeddingContracts.class
                .getResourceAsStream("multilingual-e5-small.json")) {
            return read(input);
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
