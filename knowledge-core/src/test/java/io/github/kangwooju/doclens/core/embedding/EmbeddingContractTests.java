package io.github.kangwooju.doclens.core.embedding;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;

@DisplayName("임베딩 계약과 modelKey")
class EmbeddingContractTests {

    private static final String MODEL_SHA = "sha256:" + "a"
            .repeat(64);

    private static final String TOKENIZER_SHA = "sha256:" + "b"
            .repeat(64);

    @Test
    @DisplayName("계약 preimage canonical JSON과 modelKey 고정")
    void pinsPreimageAndModelKey() {

        EmbeddingContract contract = contract(
                "intfloat/multilingual-e5-small",
                512,
                new float[384]
        );

        assertEquals(
                "{\"dimension\":384,\"files\":{\"model.onnx\":\"" + MODEL_SHA
                        + "\",\"tokenizer.json\":\"" + TOKENIZER_SHA
                        + "\"},\"inputFormatVersion\":1,\"maxTokens\":512,\"model\":\"intfloat/multilingual-e5-small\""
                        + ",\"normalization\":\"l2\",\"pooling\":\"mean\",\"prefixes\":{\"passage\":\"passage: \""
                        + ",\"query\":\"query: \"},\"revision\":\"rev-1\",\"truncation\":\"head-512\"}",
                contract
                        .canonicalPreimage()
        );
        assertEquals(
                "sha256:184dcfb51473527fa4bec0389472ebe14777e3553f0b9d04f9b9626d97bde91f",
                contract
                        .modelKey()
        );
    }

    @Test
    @DisplayName("modelKey 대상 칸이 바뀌면 modelKey도 바뀜")
    void modelKeyFollowsContractFields() {

        EmbeddingContract base = contract(
                "intfloat/multilingual-e5-small",
                512,
                new float[384]
        );

        assertNotEquals(
                base
                        .modelKey(),
                contract(
                        "other/model",
                        512,
                        new float[384]
                )
                        .modelKey()
        );
        assertNotEquals(
                base
                        .modelKey(),
                contract(
                        "intfloat/multilingual-e5-small",
                        256,
                        new float[384]
                )
                        .modelKey()
        );
    }

    @Test
    @DisplayName("selftest 기대 벡터는 modelKey에 들어가지 않음")
    void selftestVectorIsNotInModelKey() {

        float[] other = new float[384];
        other[0] = 1f;

        assertEquals(
                contract(
                        "intfloat/multilingual-e5-small",
                        512,
                        new float[384]
                )
                        .modelKey(),
                contract(
                        "intfloat/multilingual-e5-small",
                        512,
                        other
                )
                        .modelKey()
        );
    }

    @Test
    @DisplayName("selftest 기대 벡터는 방어 사본")
    void copiesSelftestVector() {

        float[] vector = new float[384];
        EmbeddingContract contract = contract(
                "intfloat/multilingual-e5-small",
                512,
                vector
        );
        vector[0] = 1f;
        contract
                .selftestVector()[1] = 1f;

        assertArrayEquals(
                new float[384],
                contract
                        .selftestVector()
        );
    }

    @Test
    @DisplayName("역할별 접두어")
    void prefixByRole() {

        EmbeddingContract contract = contract(
                "intfloat/multilingual-e5-small",
                512,
                new float[384]
        );

        assertEquals(
                List
                        .of(
                                "query: ",
                                "passage: "
                        ),
                List
                        .of(
                                contract
                                        .prefix(EmbeddingRole.QUERY),
                                contract
                                        .prefix(EmbeddingRole.PASSAGE)
                        )
        );
    }

    @Test
    @DisplayName("차원과 다른 길이의 selftest 벡터, 형식이 틀린 파일 hash 거절")
    void rejectsInvalidContract() {

        assertThrows(
                IllegalArgumentException.class,
                () -> contract(
                        "intfloat/multilingual-e5-small",
                        512,
                        new float[383]
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new EmbeddingContract(
                        "m",
                        "r",
                        Map
                                .of(
                                        "model.onnx",
                                        "abc"
                                ),
                        384,
                        "query: ",
                        "passage: ",
                        "mean",
                        "l2",
                        512,
                        "head-512",
                        1,
                        new float[384]
                )
        );
    }

    // 칸 일부만 바꾼 시험용 계약
    private static EmbeddingContract contract(
            String model,
            int maxTokens,
            float[] selftestVector
    ) {

        return new EmbeddingContract(
                model,
                "rev-1",
                Map
                        .of(
                                "model.onnx",
                                MODEL_SHA,
                                "tokenizer.json",
                                TOKENIZER_SHA
                        ),
                384,
                "query: ",
                "passage: ",
                "mean",
                "l2",
                maxTokens,
                "head-512",
                1,
                selftestVector
        );
    }
}
